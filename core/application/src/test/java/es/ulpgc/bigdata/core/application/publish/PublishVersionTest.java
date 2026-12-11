package es.ulpgc.bigdata.core.application.publish;

import es.ulpgc.bigdata.core.application.fake.InMemoryIndexPublisher;
import es.ulpgc.bigdata.core.application.fake.InMemoryLeaderLease;
import es.ulpgc.bigdata.core.application.fake.InMemoryWorkCoordinator;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.application.publish.PublishVersion.Turn.Status;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.Stage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublishVersionTest {

    private static final Duration LEASE = Duration.ofSeconds(15);
    private static final NodeId NODE_1 = new NodeId("node-1");
    private static final NodeId NODE_2 = new NodeId("node-2");

    private MutableClock clock;
    private InMemoryLeaderLease lease;
    private InMemoryIndexPublisher store;
    private CountingPublisher publisher;
    private InMemoryWorkCoordinator coordinator;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        lease = new InMemoryLeaderLease(clock, LEASE);
        store = new InMemoryIndexPublisher(clock);
        publisher = new CountingPublisher(store);
        coordinator = new InMemoryWorkCoordinator(clock, Duration.ofMinutes(1), 3);
    }

    private PublishVersion publisherOn(NodeId node, LeaderLease leaseOfNode) {
        return new PublishVersion(leaseOfNode, publisher, coordinator, node);
    }

    @Test
    void anotherNodeHoldingTheLeaseMeansNothingToDo() {
        lease.tryAcquire(LeaseRole.PUBLISHER, NODE_2);
        indexed(1);

        PublishVersion.Turn turn = publisherOn(NODE_1, lease).runOnce();

        assertEquals(Status.NOT_LEADER, turn.status());
        assertEquals(Manifest.EMPTY, store.current());
        assertEquals(Optional.of(BookState.INDEXED), coordinator.state(new BookId(1)));
    }

    @Test
    void withNoIndexedBooksNothingIsPublishedButTheStoreIsFenced() {
        PublishVersion.Turn turn = publisherOn(NODE_1, lease).runOnce();

        assertEquals(Status.NOTHING_TO_PUBLISH, turn.status());
        assertEquals(Manifest.EMPTY, store.current());
        assertEquals(1, publisher.fences.size());
    }

    @Test
    void theIndexedBooksBecomeANewVersionAndThenArePublished() {
        indexed(3, 1, 2);

        PublishVersion.Turn turn = publisherOn(NODE_1, lease).runOnce();

        assertEquals(Status.PUBLISHED, turn.status());
        Manifest v1 = turn.manifest().orElseThrow();
        assertEquals(1, v1.version());
        assertEquals(ids(1, 2, 3), v1.books());
        assertEquals(Manifest.digestOf(ids(1, 2, 3)), v1.booksDigest());
        assertEquals(NODE_1, v1.publishedBy());
        assertEquals(3, turn.marked());
        assertEquals(ids(1, 2, 3), coordinator.idsIn(BookState.PUBLISHED));
        assertEquals(v1, store.current());
    }

    @Test
    void eachTurnPublishesOnlyWhatWasIndexedSinceAndKeepsTheRest() {
        PublishVersion turns = publisherOn(NODE_1, lease);
        indexed(1, 2);
        turns.runOnce();
        indexed(5);

        Manifest v2 = turns.runOnce().manifest().orElseThrow();

        assertEquals(2, v2.version());
        assertEquals(ids(1, 2, 5), v2.books());
        assertEquals(ids(1, 2), store.manifest(1).orElseThrow().books(), "version 1 must not change");
    }

    @Test
    void aCrashBetweenPublishingAndMarkingIsRepairedByTheNextTurn() {
        indexed(1, 2);
        FencingToken token = lease.tryAcquire(LeaseRole.PUBLISHER, NODE_1).orElseThrow();
        store.fence(token);
        store.publish(ids(1, 2), token);              // published, then the worker died: still INDEXED

        PublishVersion.Turn turn = publisherOn(NODE_1, lease).runOnce();

        assertEquals(Status.PUBLISHED, turn.status());
        assertEquals(1, turn.manifest().orElseThrow().version(), "no new version for books already in it");
        assertEquals(2, turn.marked());
        assertEquals(ids(1, 2), coordinator.idsIn(BookState.PUBLISHED));
    }

    @Test
    void theStoreIsFencedOncePerTokenAndAgainAfterANewAcquisition() {
        PublishVersion turns = publisherOn(NODE_1, lease);
        indexed(1);
        turns.runOnce();
        indexed(2);
        turns.runOnce();
        assertEquals(1, publisher.fences.size(), "the same token is fenced once");

        clock.advance(LEASE.plusSeconds(1));         // lease expired: the next acquisition is a new token
        indexed(3);
        turns.runOnce();

        assertEquals(2, publisher.fences.size());
        assertTrue(publisher.fences.get(1).isNewerThan(publisher.fences.get(0)));
    }

    /**
     * FB-2, the regression of plan §7.3: node 1 takes the lease and then stalls (a GC pause, a
     * partition). Its lease expires, node 2 takes it, fences and publishes. When node 1 resumes
     * with its old token, it publishes nothing: one version only, node 2's.
     */
    @Test
    void aHolderThatStalledPastItsLeasePublishesNothing() {
        indexed(1, 2);
        PublishVersion second = publisherOn(NODE_2, lease);
        PublishVersion first = publisherOn(NODE_1, new StallAfterAcquiring(lease, () -> {
            clock.advance(LEASE.plusSeconds(1));
            assertEquals(Status.PUBLISHED, second.runOnce().status());
        }));

        PublishVersion.Turn stale = first.runOnce();

        assertEquals(Status.FENCED_OUT, stale.status());
        assertEquals(1, store.current().version(), "only node 2's version exists");
        assertEquals(Optional.empty(), store.manifest(2));
        assertEquals(NODE_2, store.current().publishedBy());
        assertEquals(Manifest.digestOf(ids(1, 2)), store.current().booksDigest());
    }

    /**
     * FB-2: the new holder has NOTHING to publish yet, and its fence alone already stops the old
     * holder (without fence, the old holder would publish until the new one did).
     */
    @Test
    void theNewHoldersFenceStopsTheOldOneBeforeTheNewOnePublishes() {
        PublishVersion second = publisherOn(NODE_2, lease);
        PublishVersion first = publisherOn(NODE_1, new StallAfterAcquiring(lease, () -> {
            clock.advance(LEASE.plusSeconds(1));
            assertEquals(Status.NOTHING_TO_PUBLISH, second.runOnce().status());
            indexed(7);                               // indexed while node 1 was stalled
        }));

        assertEquals(Status.FENCED_OUT, first.runOnce().status());
        assertEquals(Manifest.EMPTY, store.current());
        assertEquals(Optional.of(BookState.INDEXED), coordinator.state(new BookId(7)), "not marked");

        assertEquals(Status.PUBLISHED, second.runOnce().status());
        assertEquals(ids(7), store.current().books());
    }

    /**
     * FB-2: node 1 fenced in an earlier turn, so this turn it does not fence again. It stalls
     * right before publishing, node 2 takes over and publishes, and node 1's publication is
     * rejected by the compare-and-set of CURRENT itself.
     */
    @Test
    void aHolderThatFencedInAnEarlierTurnIsStoppedByTheCompareAndSet() {
        PublishVersion first = publisherOn(NODE_1, lease);
        PublishVersion second = publisherOn(NODE_2, lease);
        indexed(1);
        assertEquals(Status.PUBLISHED, first.runOnce().status());

        indexed(2);
        publisher.stallBeforeNextPublish(() -> {
            clock.advance(LEASE.plusSeconds(1));
            indexed(3);
            assertEquals(Status.PUBLISHED, second.runOnce().status());
        });

        PublishVersion.Turn stale = first.runOnce();

        assertEquals(Status.FENCED_OUT, stale.status());
        assertEquals(1, publisher.fences.stream().filter(t -> t.holder().equals(NODE_1)).count(),
                "node 1 did not fence again: the compare-and-set stopped it");
        assertEquals(2, store.current().version());
        assertEquals(NODE_2, store.current().publishedBy());
        assertEquals(ids(1, 2, 3), store.current().books());
        assertEquals(Optional.empty(), store.manifest(3));
    }

    @Test
    void afterBeingFencedOutTheNodeIsNotTheLeaderAnyMore() {
        indexed(1);
        PublishVersion second = publisherOn(NODE_2, lease);
        PublishVersion first = publisherOn(NODE_1, new StallAfterAcquiring(lease, () -> {
            clock.advance(LEASE.plusSeconds(1));
            second.runOnce();
        }));
        first.runOnce();

        assertEquals(Status.NOT_LEADER, publisherOn(NODE_1, lease).runOnce().status());
    }

    // --- helpers ---------------------------------------------------------------------------

    /** Takes the books through ingestion and indexing in the coordinator. */
    private void indexed(int... ids) {
        try {
            coordinator.seed(Arrays.stream(ids).mapToObj(BookId::new).toList());
            for (Stage stage : Stage.values()) {
                for (int i = 0; i < ids.length; i++) {
                    Claim claim = coordinator.claim(stage, NODE_1, Duration.ofSeconds(1)).orElseThrow();
                    coordinator.complete(claim);
                }
            }
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static TreeSet<BookId> ids(int... ids) {
        return Arrays.stream(ids).mapToObj(BookId::new).collect(Collectors.toCollection(TreeSet::new));
    }

    /** Records the fences; everything else goes to the in-memory store. */
    private static final class CountingPublisher implements IndexPublisher {
        private final IndexPublisher delegate;
        final List<FencingToken> fences = new ArrayList<>();

        CountingPublisher(IndexPublisher delegate) {
            this.delegate = delegate;
        }

        private Runnable beforeNextPublish;

        /** The next publish stalls: {@code meanwhile} runs once before it reaches the store. */
        void stallBeforeNextPublish(Runnable meanwhile) {
            beforeNextPublish = meanwhile;
        }

        @Override
        public Manifest publish(Set<BookId> newBooks, FencingToken token) {
            if (beforeNextPublish != null) {
                Runnable once = beforeNextPublish;
                beforeNextPublish = null;
                once.run();
            }
            return delegate.publish(newBooks, token);
        }

        @Override
        public void fence(FencingToken token) {
            fences.add(token);
            delegate.fence(token);
        }

        @Override
        public Manifest current() {
            return delegate.current();
        }

        @Override
        public Optional<Manifest> manifest(long version) {
            return delegate.manifest(version);
        }
    }

    /** A holder that stalls right after acquiring: while it is stalled, {@code meanwhile} runs once. */
    private static final class StallAfterAcquiring implements LeaderLease {
        private final LeaderLease delegate;
        private Runnable meanwhile;

        StallAfterAcquiring(LeaderLease delegate, Runnable meanwhile) {
            this.delegate = delegate;
            this.meanwhile = meanwhile;
        }

        @Override
        public Optional<FencingToken> tryAcquire(LeaseRole role, NodeId node) {
            Optional<FencingToken> token = delegate.tryAcquire(role, node);
            if (meanwhile != null) {
                Runnable once = meanwhile;
                meanwhile = null;
                once.run();
            }
            return token;
        }

        @Override
        public boolean renew(FencingToken token) {
            return delegate.renew(token);
        }

        @Override
        public void release(FencingToken token) {
            delegate.release(token);
        }
    }
}
