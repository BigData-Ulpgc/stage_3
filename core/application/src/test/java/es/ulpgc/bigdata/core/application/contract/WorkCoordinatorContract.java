package es.ulpgc.bigdata.core.application.contract;

import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.LeaseLostException;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.FailOutcome;
import es.ulpgc.bigdata.core.domain.task.Stage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Contract of {@link WorkCoordinator} (coordination contract v2). */
public abstract class WorkCoordinatorContract {

    protected static final Duration LEASE = Duration.ofSeconds(120);
    protected static final int MAX_ATTEMPTS = 3;
    protected static final Duration NO_WAIT = Duration.ZERO;
    protected static final NodeId NODE_1 = new NodeId("node-1");
    protected static final NodeId NODE_2 = new NodeId("node-2");
    protected static final BookId BOOK = new BookId(1342);

    protected MutableClock clock;
    protected WorkCoordinator coordinator;

    /** An empty coordinator (no book known) with these settings. */
    protected abstract WorkCoordinator newCoordinator(MutableClock clock, Duration lease, int maxAttempts);

    @BeforeEach
    void createCoordinator() {
        clock = new MutableClock();
        coordinator = newCoordinator(clock, LEASE, MAX_ATTEMPTS);
    }

    private Claim claim(Stage stage, NodeId node) throws InterruptedException {
        return coordinator.claim(stage, node, NO_WAIT).orElseThrow(() -> new AssertionError("nothing to claim"));
    }

    private Claim ingested(BookId book) throws InterruptedException {
        coordinator.seed(List.of(book));
        coordinator.complete(claim(Stage.INGESTION, NODE_1));
        return claim(Stage.INDEXING, NODE_2);
    }

    @Test
    void aSeededBookIsClaimedWithANewTaskIdAndALease() throws InterruptedException {
        assertEquals(1, coordinator.seed(List.of(BOOK)));
        assertEquals(Optional.of(BookState.PENDING), coordinator.state(BOOK));

        Claim claim = claim(Stage.INGESTION, NODE_1);

        assertEquals(BOOK, claim.bookId());
        assertEquals(Stage.INGESTION, claim.stage());
        assertEquals(NODE_1, claim.owner());
        assertEquals(1, claim.attempt());
        assertEquals(clock.instant().plus(LEASE), claim.leaseUntil());
        assertEquals(Optional.of(BookState.INGESTING), coordinator.state(BOOK));
    }

    @Test
    void seedingTwiceDuplicatesNothing() throws InterruptedException {
        coordinator.seed(List.of(BOOK, new BookId(11)));
        assertEquals(1, coordinator.seed(List.of(BOOK, new BookId(84))));

        Set<BookId> claimed = new HashSet<>();
        Optional<Claim> next;
        while ((next = coordinator.claim(Stage.INGESTION, NODE_1, NO_WAIT)).isPresent()) {
            assertTrue(claimed.add(next.get().bookId()), "claimed twice: " + next.get().bookId());
        }
        assertEquals(Set.of(BOOK, new BookId(11), new BookId(84)), claimed);
    }

    @Test
    void anEmptyQueueGivesNothing() throws InterruptedException {
        assertEquals(Optional.empty(), coordinator.claim(Stage.INGESTION, NODE_1, Duration.ofMillis(50)));
        assertEquals(Optional.empty(), coordinator.claim(Stage.INDEXING, NODE_1, NO_WAIT));
    }

    @Test
    void anIngestedBookGoesToTheIndexersAndThroughThePipeline() throws InterruptedException {
        Claim indexing = ingested(BOOK);
        assertEquals(Optional.of(BookState.INDEXING), coordinator.state(BOOK));
        assertEquals(NODE_2, indexing.owner());
        assertEquals(1, indexing.attempt());

        coordinator.complete(indexing);
        assertEquals(Set.of(BOOK), coordinator.idsIn(BookState.INDEXED));

        assertEquals(1, coordinator.markPublished(List.of(BOOK)));
        assertEquals(Optional.of(BookState.PUBLISHED), coordinator.state(BOOK));
        assertEquals(0, coordinator.markPublished(List.of(BOOK)), "only INDEXED books are published");
    }

    @Test
    void anExpiredLeaseIsRequeuedWithANewTaskAndTheOldClaimIsLost() throws InterruptedException {
        coordinator.seed(List.of(BOOK));
        Claim first = claim(Stage.INGESTION, NODE_1);

        clock.advance(LEASE.plusSeconds(1));
        assertEquals(1, coordinator.requeueExpired());
        Claim second = claim(Stage.INGESTION, NODE_2);

        assertNotEquals(first.taskId(), second.taskId());
        assertEquals(2, second.attempt());
        assertThrows(LeaseLostException.class, () -> coordinator.complete(first));
        assertEquals(FailOutcome.LEASE_LOST, coordinator.fail(first, ErrorCode.DOWNLOAD_FAILED, "late"));
        coordinator.complete(second);
        assertEquals(Optional.of(BookState.DOWNLOADED), coordinator.state(BOOK));
    }

    @Test
    void aLeaseThatHasNotExpiredIsNotRequeued() throws InterruptedException {
        coordinator.seed(List.of(BOOK));
        claim(Stage.INGESTION, NODE_1);

        clock.advance(LEASE.minusSeconds(1));

        assertEquals(0, coordinator.requeueExpired());
        assertEquals(Optional.of(BookState.INGESTING), coordinator.state(BOOK));
    }

    @Test
    void renewingExtendsTheLease() throws InterruptedException {
        coordinator.seed(List.of(BOOK));
        Claim claim = claim(Stage.INGESTION, NODE_1);

        clock.advance(LEASE.minusSeconds(10));
        Claim renewed = coordinator.renew(claim);
        clock.advance(Duration.ofSeconds(20));

        assertEquals(clock.instant().plus(LEASE).minusSeconds(20), renewed.leaseUntil());
        assertEquals(claim.taskId(), renewed.taskId());
        assertEquals(0, coordinator.requeueExpired());
        coordinator.complete(renewed);
    }

    @Test
    void aLostClaimCannotBeRenewed() throws InterruptedException {
        coordinator.seed(List.of(BOOK));
        Claim claim = claim(Stage.INGESTION, NODE_1);
        clock.advance(LEASE.plusSeconds(1));
        coordinator.requeueExpired();

        assertThrows(LeaseLostException.class, () -> coordinator.renew(claim));
    }

    @Test
    void aTransientErrorIsRetriedUntilMaxAttempts() throws InterruptedException {
        coordinator.seed(List.of(BOOK));
        for (int attempt = 1; attempt < MAX_ATTEMPTS; attempt++) {
            Claim claim = claim(Stage.INGESTION, NODE_1);
            assertEquals(attempt, claim.attempt());
            assertEquals(FailOutcome.REQUEUED, coordinator.fail(claim, ErrorCode.DOWNLOAD_FAILED, "timeout"));
            assertEquals(Optional.of(BookState.PENDING), coordinator.state(BOOK));
        }
        Claim last = claim(Stage.INGESTION, NODE_1);

        assertEquals(FailOutcome.FAILED, coordinator.fail(last, ErrorCode.DOWNLOAD_FAILED, "timeout"));
        assertEquals(Optional.of(BookState.FAILED), coordinator.state(BOOK));
        assertEquals(Optional.empty(), coordinator.claim(Stage.INGESTION, NODE_1, NO_WAIT));
    }

    @Test
    void aPermanentErrorFailsAtOnce() throws InterruptedException {
        coordinator.seed(List.of(BOOK));

        assertEquals(FailOutcome.FAILED,
                coordinator.fail(claim(Stage.INGESTION, NODE_1), ErrorCode.NOT_FOUND, "404"));
        assertEquals(Set.of(BOOK), coordinator.idsIn(BookState.FAILED));
    }

    @Test
    void anOutageDoesNotCountAnAttempt() throws InterruptedException {
        Claim indexing = ingested(BOOK);
        for (int i = 0; i < MAX_ATTEMPTS + 2; i++) {
            assertEquals(FailOutcome.REQUEUED,
                    coordinator.fail(indexing, ErrorCode.STORAGE_UNAVAILABLE, "no primary"));
            indexing = claim(Stage.INDEXING, NODE_2);
            assertEquals(1, indexing.attempt());
        }
    }

    @Test
    void theAttemptsStartAgainInTheNextStage() throws InterruptedException {
        coordinator.seed(List.of(BOOK));
        coordinator.fail(claim(Stage.INGESTION, NODE_1), ErrorCode.DOWNLOAD_FAILED, "timeout");
        coordinator.complete(claim(Stage.INGESTION, NODE_1));

        assertEquals(1, claim(Stage.INDEXING, NODE_2).attempt());
    }

    @Test
    void anExpiredLeaseOnTheLastAttemptFailsTheBook() throws InterruptedException {
        coordinator.seed(List.of(BOOK));
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            claim(Stage.INGESTION, NODE_1);
            clock.advance(LEASE.plusSeconds(1));
            assertEquals(1, coordinator.requeueExpired());
        }
        assertEquals(Optional.of(BookState.FAILED), coordinator.state(BOOK));
    }

    @Test
    void concurrentWorkersNeverClaimTheSameBook() throws Exception {
        List<BookId> books = new ArrayList<>();
        for (int id = 1; id <= 200; id++) {
            books.add(new BookId(id));
        }
        coordinator.seed(books);
        Set<BookId> claimed = ConcurrentHashMap.newKeySet();
        ExecutorService workers = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int w = 0; w < 8; w++) {
                NodeId node = new NodeId("node-" + w);
                results.add(workers.submit(() -> {
                    int mine = 0;
                    Optional<Claim> next;
                    while ((next = coordinator.claim(Stage.INGESTION, node, NO_WAIT)).isPresent()) {
                        assertTrue(claimed.add(next.get().bookId()), "claimed twice: " + next.get().bookId());
                        coordinator.complete(next.get());
                        mine++;
                    }
                    return mine;
                }));
            }
            int total = 0;
            for (Future<Integer> result : results) {
                total += result.get();
            }
            assertEquals(200, total);
            assertEquals(200, coordinator.idsIn(BookState.DOWNLOADED).size());
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void anUnknownBookHasNoState() {
        assertEquals(Optional.empty(), coordinator.state(BOOK));
    }
}
