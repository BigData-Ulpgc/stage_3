package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the contract cannot see: the queues, waiting, interruption and the loss of a member. */
class HazelcastWorkCoordinatorTest {

    private static final Duration LEASE = Duration.ofSeconds(120);
    private static final NodeId NODE = new NodeId("node-1");
    private static final BookId BOOK = new BookId(1342);

    private static EmbeddedCluster cluster;
    private HazelcastWorkCoordinator coordinator;

    @BeforeAll
    static void start() {
        cluster = new EmbeddedCluster(2);
    }

    @AfterAll
    static void stop() {
        cluster.close();
    }

    @BeforeEach
    void emptyCluster() {
        cluster.member(0).getMap(CoordinationNames.BOOK_STATE).clear();
        cluster.member(0).getQueue(CoordinationNames.INGEST_QUEUE).clear();
        cluster.member(0).getQueue(CoordinationNames.INDEX_QUEUE).clear();
        coordinator = new HazelcastWorkCoordinator(cluster.member(1), new MutableClock(), LEASE, 3);
    }

    @Test
    void anIdQueuedTwiceIsClaimedOnceAndLeavesTheQueue() throws InterruptedException {
        coordinator.seed(List.of(BOOK));
        cluster.member(0).getQueue(CoordinationNames.INGEST_QUEUE).offer(BOOK.value());

        assertTrue(coordinator.claim(Stage.INGESTION, NODE, Duration.ZERO).isPresent());
        assertEquals(Optional.empty(), coordinator.claim(Stage.INGESTION, NODE, Duration.ZERO));
        assertTrue(cluster.member(0).getQueue(CoordinationNames.INGEST_QUEUE).isEmpty());
    }

    @Test
    @Timeout(10)
    void aClaimWaitsForABookSeededLater() throws Exception {
        CompletableFuture.delayedExecutor(300, java.util.concurrent.TimeUnit.MILLISECONDS)
                .execute(() -> coordinator.seed(List.of(BOOK)));

        Optional<Claim> claim = coordinator.claim(Stage.INGESTION, NODE, Duration.ofSeconds(5));

        assertEquals(Optional.of(BOOK), claim.map(Claim::bookId));
    }

    @Test
    @Timeout(10)
    void anInterruptedClaimStopsWaiting() throws InterruptedException {
        FutureTask<Optional<Claim>> waiting = new FutureTask<>(
                () -> coordinator.claim(Stage.INGESTION, NODE, Duration.ofSeconds(30)));
        Thread worker = new Thread(waiting);
        worker.start();
        Thread.sleep(300);

        worker.interrupt();

        ExecutionException e = assertThrows(ExecutionException.class, () -> get(waiting));
        assertInstanceOf(InterruptedException.class, e.getCause());
    }

    /** CF-10: seeding again writes only the books the cluster forgot, and queues only those. */
    @Test
    void seedingAgainAddsOnlyTheForgottenBooks() {
        List<BookId> books = IntStream.rangeClosed(1, 5).mapToObj(BookId::new).toList();
        coordinator.seed(books);
        cluster.member(0).getMap(CoordinationNames.BOOK_STATE).remove(3);
        cluster.member(0).getQueue(CoordinationNames.INGEST_QUEUE).clear();

        assertEquals(1, coordinator.seed(books));
        assertEquals(List.of(3), List.copyOf(cluster.member(0).getQueue(CoordinationNames.INGEST_QUEUE)));
        assertEquals(Optional.of(BookState.PENDING), coordinator.state(new BookId(3)));
    }

    /** CF-02: with one backup of each entry, losing a member loses no book and no claim. */
    @Test
    void losingAMemberLosesNoBook() throws InterruptedException {
        try (EmbeddedCluster twoMembers = new EmbeddedCluster(2)) {
            HazelcastWorkCoordinator survivor = new HazelcastWorkCoordinator(twoMembers.member(1), new MutableClock(),
                    LEASE, 3);
            List<BookId> books = IntStream.rangeClosed(1, 200).mapToObj(BookId::new).toList();
            survivor.seed(books);
            Claim claim = survivor.claim(Stage.INGESTION, NODE, Duration.ZERO).orElseThrow();

            twoMembers.member(0).getLifecycleService().terminate();

            assertEquals(199, survivor.idsIn(BookState.PENDING).size());
            survivor.complete(claim);
            assertEquals(Optional.of(BookState.DOWNLOADED), survivor.state(claim.bookId()));
        }
    }

    /** Contract §5: a cluster that does not answer is an outage of the port, not a bug. */
    @Test
    void aClusterThatIsGoneIsStorageUnavailable() {
        try (EmbeddedCluster gone = new EmbeddedCluster(1)) {
            HazelcastWorkCoordinator orphan = new HazelcastWorkCoordinator(gone.member(0), new MutableClock(), LEASE, 3);
            gone.member(0).getLifecycleService().terminate();

            assertThrows(StorageUnavailableException.class, () -> orphan.seed(List.of(BOOK)));
            assertThrows(StorageUnavailableException.class, () -> orphan.claim(Stage.INGESTION, NODE, Duration.ZERO));
            assertThrows(StorageUnavailableException.class, () -> orphan.idsIn(BookState.PENDING));
            assertThrows(StorageUnavailableException.class, () -> orphan.state(BOOK));
            assertThrows(StorageUnavailableException.class, orphan::requeueExpired);
        }
    }

    private static <T> T get(Future<T> future) throws ExecutionException, InterruptedException {
        return future.get();
    }
}
