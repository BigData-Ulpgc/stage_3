package es.ulpgc.bigdata.core.application.contract;

import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Contract of {@link LeaderLease} (FB-2: one holder per role, tokens always increase). */
public abstract class LeaderLeaseContract {

    protected static final Duration TTL = Duration.ofSeconds(30);
    protected static final NodeId NODE_1 = new NodeId("node-1");
    protected static final NodeId NODE_2 = new NodeId("node-2");
    protected static final LeaseRole ROLE = LeaseRole.PUBLISHER;

    protected MutableClock clock;
    protected LeaderLease lease;

    /** A lease store where nobody holds any role yet. */
    protected abstract LeaderLease newLease(MutableClock clock, Duration ttl);

    @BeforeEach
    void createLease() {
        clock = new MutableClock();
        lease = newLease(clock, TTL);
    }

    private FencingToken acquire(NodeId node) {
        return lease.tryAcquire(ROLE, node).orElseThrow(() -> new AssertionError(node + " did not get the lease"));
    }

    @Test
    void theFirstNodeGetsTheRole() {
        FencingToken token = acquire(NODE_1);

        assertEquals(ROLE, token.role());
        assertEquals(NODE_1, token.holder());
        assertTrue(token.value() >= 1);
    }

    @Test
    void nobodyElseGetsAHeldRole() {
        acquire(NODE_1);
        clock.advance(TTL.minusSeconds(1));

        assertEquals(Optional.empty(), lease.tryAcquire(ROLE, NODE_2));
    }

    @Test
    void theHolderGetsItsSameTokenBack() {
        FencingToken token = acquire(NODE_1);

        assertEquals(token, acquire(NODE_1));
    }

    @Test
    void anExpiredRoleGoesToAnotherNodeWithAHigherToken() {
        FencingToken old = acquire(NODE_1);
        clock.advance(TTL.plusSeconds(1));

        FencingToken taken = acquire(NODE_2);

        assertTrue(taken.isNewerThan(old));
        assertFalse(lease.renew(old), "the old holder must learn it lost the role");
    }

    @Test
    void theSameNodeAfterExpiryGetsAHigherToken() {
        FencingToken old = acquire(NODE_1);
        clock.advance(TTL.plusSeconds(1));

        assertTrue(acquire(NODE_1).isNewerThan(old));
    }

    @Test
    void renewingKeepsTheRole() {
        FencingToken token = acquire(NODE_1);
        for (int i = 0; i < 5; i++) {
            clock.advance(TTL.dividedBy(2));
            assertTrue(lease.renew(token));
        }

        assertEquals(Optional.empty(), lease.tryAcquire(ROLE, NODE_2));
    }

    @Test
    void anExpiredTokenCannotBeRenewed() {
        FencingToken token = acquire(NODE_1);
        clock.advance(TTL.plusSeconds(1));

        assertFalse(lease.renew(token));
    }

    @Test
    void releasingLetsAnotherNodeInAtOnce() {
        FencingToken old = acquire(NODE_1);
        lease.release(old);

        FencingToken taken = acquire(NODE_2);

        assertTrue(taken.isNewerThan(old));
    }

    @Test
    void releasingAStaleTokenDoesNotFreeTheNewHolder() {
        FencingToken old = acquire(NODE_1);
        clock.advance(TTL.plusSeconds(1));
        FencingToken current = acquire(NODE_2);

        lease.release(old);

        assertEquals(Optional.empty(), lease.tryAcquire(ROLE, NODE_1));
        assertTrue(lease.renew(current));
    }

    @Test
    void rolesAreIndependent() {
        acquire(NODE_1);

        Optional<FencingToken> coordinator = lease.tryAcquire(LeaseRole.COORDINATOR, NODE_2);

        assertTrue(coordinator.isPresent());
        assertEquals(LeaseRole.COORDINATOR, coordinator.get().role());
    }

    @Test
    void concurrentNodesGetOneHolder() throws Exception {
        ExecutorService nodes = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Optional<FencingToken>>> attempts = new ArrayList<>();
            for (int n = 0; n < 8; n++) {
                NodeId node = new NodeId("node-" + n);
                attempts.add(() -> lease.tryAcquire(ROLE, node));
            }
            int holders = 0;
            for (Future<Optional<FencingToken>> result : nodes.invokeAll(attempts)) {
                holders += result.get().isPresent() ? 1 : 0;
            }
            assertEquals(1, holders);
        } finally {
            nodes.shutdownNow();
        }
    }
}
