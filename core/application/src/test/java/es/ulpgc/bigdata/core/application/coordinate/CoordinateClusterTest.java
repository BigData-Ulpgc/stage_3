package es.ulpgc.bigdata.core.application.coordinate;

import es.ulpgc.bigdata.core.application.coordinate.CoordinateCluster.Turn;
import es.ulpgc.bigdata.core.application.coordinate.CoordinateCluster.Turn.Status;
import es.ulpgc.bigdata.core.application.fake.InMemoryLeaderLease;
import es.ulpgc.bigdata.core.application.fake.InMemoryWorkCoordinator;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Stage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoordinateClusterTest {

    private static final Duration LEADER_LEASE = Duration.ofSeconds(15);
    private static final Duration CLAIM_LEASE = Duration.ofSeconds(120);
    private static final Duration CHECK_EVERY = Duration.ofSeconds(10);
    private static final NodeId NODE_1 = new NodeId("node-1");
    private static final NodeId NODE_2 = new NodeId("node-2");
    private static final List<BookId> BOOKS = List.of(new BookId(1342), new BookId(84), new BookId(11));

    private final MutableClock clock = new MutableClock();
    private final InMemoryLeaderLease leases = new InMemoryLeaderLease(clock, LEADER_LEASE);
    private final InMemoryWorkCoordinator coordinator = new InMemoryWorkCoordinator(clock, CLAIM_LEASE, 3);

    private CoordinateCluster on(NodeId node) {
        return new CoordinateCluster(leases, coordinator, () -> BOOKS, node, clock, CHECK_EVERY);
    }

    @Test
    void theFirstNodeIsElectedAndSeedsOnce() {
        CoordinateCluster first = on(NODE_1);

        Turn elected = first.runOnce();
        Turn again = first.runOnce();

        assertEquals(Status.ELECTED, elected.status());
        assertEquals(3, elected.seeded());
        assertEquals(Status.LEADER, again.status());
        assertEquals(0, again.seeded());
        assertEquals(3, coordinator.idsIn(BookState.PENDING).size());
    }

    @Test
    void aFollowerDoesNothing() {
        on(NODE_1).runOnce();

        Turn turn = on(NODE_2).runOnce();

        assertEquals(new Turn(Status.FOLLOWER, Optional.empty(), 0, 0), turn);
    }

    @Test
    void theLeaderRequeuesExpiredClaimsEveryCheck() throws InterruptedException {
        CoordinateCluster leader = on(NODE_1);
        leader.runOnce();
        coordinator.claim(Stage.INGESTION, NODE_2, Duration.ZERO).orElseThrow();   // and NODE_2 dies

        clock.advance(CLAIM_LEASE.plusSeconds(1));
        Turn turn = leader.runOnce();

        assertEquals(1, turn.requeued());
        clock.advance(Duration.ofSeconds(5));
        assertEquals(0, leader.runOnce().requeued(), "not due yet: checked 5 s ago");
    }

    @Test
    void aLeaderThatWasNotRenewedLosesTheRoleAndStops() {
        CoordinateCluster first = on(NODE_1);
        first.runOnce();
        clock.advance(LEADER_LEASE.plusSeconds(1));                   // a long pause of node-1

        assertEquals(Status.ELECTED, on(NODE_2).runOnce().status());
        assertEquals(Status.DEPOSED, first.runOnce().status());
        assertEquals(Status.FOLLOWER, first.runOnce().status());
    }

    @Test
    void aSeedThatFailsIsRetriedOnTheNextTurn() {
        AtomicBoolean clusterDown = new AtomicBoolean(true);
        CoordinateCluster leader = new CoordinateCluster(leases, coordinator, () -> {
            if (clusterDown.get()) {
                throw new StorageUnavailableException("coordination");
            }
            return BOOKS;
        }, NODE_1, clock, CHECK_EVERY);
        assertThrows(StorageUnavailableException.class, leader::runOnce);

        clusterDown.set(false);
        Turn turn = leader.runOnce();

        assertEquals(Status.LEADER, turn.status());
        assertEquals(3, turn.seeded());
    }

    /** CF-10: a cluster that lost its state gets back, at the next check, the books it forgot. */
    @Test
    void booksTheClusterDoesNotKnowAreSeededAtEveryCheck() {
        List<BookId> books = new ArrayList<>(BOOKS);
        CoordinateCluster leader = new CoordinateCluster(leases, coordinator, () -> books, NODE_1, clock, CHECK_EVERY);
        leader.runOnce();
        books.add(new BookId(7));                                     // unknown to the cluster, like a lost one

        clock.advance(Duration.ofSeconds(5));
        assertEquals(0, leader.runOnce().seeded(), "not due yet");
        clock.advance(CHECK_EVERY);
        assertEquals(1, leader.runOnce().seeded());
        assertEquals(Optional.of(BookState.PENDING), coordinator.state(new BookId(7)));
    }

    @Test
    void steppingDownLetsAnotherNodeInAtOnce() {
        CoordinateCluster first = on(NODE_1);
        first.runOnce();

        first.stepDown();

        assertEquals(Status.ELECTED, on(NODE_2).runOnce().status());
        assertTrue(leases.tryAcquire(LeaseRole.COORDINATOR, NODE_1).isEmpty());
    }
}
