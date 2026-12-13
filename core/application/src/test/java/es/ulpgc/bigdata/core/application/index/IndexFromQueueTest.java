package es.ulpgc.bigdata.core.application.index;

import es.ulpgc.bigdata.core.application.fake.InMemoryDocumentStore;
import es.ulpgc.bigdata.core.application.fake.InMemoryIndexWriter;
import es.ulpgc.bigdata.core.application.fake.InMemoryWorkCoordinator;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.index.IndexFromQueue.Turn;
import es.ulpgc.bigdata.core.application.index.IndexFromQueue.Turn.Status;
import es.ulpgc.bigdata.core.application.port.IndexWriter;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.Stage;
import es.ulpgc.bigdata.core.domain.text.Tokenizer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static es.ulpgc.bigdata.core.application.index.IndexBookTest.BODY;
import static es.ulpgc.bigdata.core.application.index.IndexBookTest.HEADER;
import static es.ulpgc.bigdata.core.application.index.IndexBookTest.NODE;
import static es.ulpgc.bigdata.core.application.index.IndexBookTest.NOW;
import static es.ulpgc.bigdata.core.application.index.IndexBookTest.ready;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndexFromQueueTest {

    private static final Duration LEASE = Duration.ofSeconds(120);
    private static final int MAX_ATTEMPTS = 3;

    private final MutableClock clock = new MutableClock(NOW);
    private final InMemoryWorkCoordinator coordinator = new InMemoryWorkCoordinator(clock, LEASE, MAX_ATTEMPTS);
    private final InMemoryDocumentStore store = new InMemoryDocumentStore();
    private final InMemoryIndexWriter index = new InMemoryIndexWriter();
    private final RecordingWriter writer = new RecordingWriter(index);

    private IndexFromQueue worker(int batchSize) {
        return new IndexFromQueue(coordinator, new IndexBook(store, Tokenizer.standard()), writer, NODE,
                Duration.ZERO, batchSize);
    }

    /** Books as ingestion leaves them: ready in the store and DOWNLOADED, waiting for indexing. */
    private void downloaded(int... ids) throws InterruptedException {
        for (BookId id : ids(ids)) {
            if (store.findReady(id).isEmpty()) {
                ready(store, id, HEADER.replace("Pride and Prejudice", "Book " + id.value()), BODY + " book" + id.value());
            }
        }
        coordinator.seed(ids(ids));
        for (int i = 0; i < ids.length; i++) {
            coordinator.complete(coordinator.claim(Stage.INGESTION, NODE, Duration.ZERO).orElseThrow());
        }
    }

    private static List<BookId> ids(int... ids) {
        return Arrays.stream(ids).mapToObj(BookId::new).toList();
    }

    private static Set<BookId> idsOf(Turn turn, Status status) {
        return turn.books().stream().filter(b -> b.status() == status).map(b -> b.claim().bookId())
                .collect(Collectors.toSet());
    }

    @Test
    void anEmptyQueueIsAnIdleTurn() throws InterruptedException {
        Turn turn = worker(8).runOnce();

        assertTrue(turn.idle());
        assertEquals(List.of(), writer.batches);
    }

    @Test
    void theBooksAreWrittenInOneBatchAndThenAreIndexed() throws InterruptedException {
        downloaded(1, 2, 3);

        Turn turn = worker(8).runOnce();

        assertEquals(3, turn.count(Status.COMPLETED));
        assertEquals(List.of(Set.copyOf(ids(1, 2, 3))), writer.batches, "one write for the three books");
        assertEquals(Set.copyOf(ids(1, 2, 3)), coordinator.idsIn(BookState.INDEXED));
        assertEquals(ids(2), index.postings("book2"));
        assertEquals(ids(1, 2, 3), index.postings("truth"));
    }

    @Test
    void aTurnTakesAtMostTheBatchSize() throws InterruptedException {
        downloaded(1, 2, 3, 4, 5);
        IndexFromQueue worker = worker(2);

        List<Integer> sizes = new ArrayList<>();
        for (Turn turn = worker.runOnce(); !turn.idle(); turn = worker.runOnce()) {
            sizes.add(turn.books().size());
        }

        assertEquals(List.of(2, 2, 1), sizes);
        assertEquals(5, coordinator.idsIn(BookState.INDEXED).size());
    }

    @Test
    void anEmptyBookFailsForGoodAndTheRestOfTheBatchIsWritten() throws InterruptedException {
        ready(store, new BookId(2), HEADER, "the and of");
        downloaded(1, 2, 3);

        Turn turn = worker(8).runOnce();

        assertEquals(Set.copyOf(ids(1, 3)), idsOf(turn, Status.COMPLETED));
        assertEquals(Set.copyOf(ids(2)), idsOf(turn, Status.FAILED));
        assertEquals(Optional.of(ErrorCode.EMPTY_BOOK), turn.books().stream()
                .filter(b -> b.status() == Status.FAILED).findFirst().orElseThrow().error());
        assertEquals(List.of(Set.copyOf(ids(1, 3))), writer.batches, "the empty book is never written");
        assertEquals(Optional.of(BookState.FAILED), coordinator.state(new BookId(2)));
    }

    @Test
    void aBookThatIsNotReadyIsRetriedUntilItsAttemptsRunOut() throws InterruptedException {
        coordinator.seed(ids(7));
        coordinator.complete(coordinator.claim(Stage.INGESTION, NODE, Duration.ZERO).orElseThrow());
        IndexFromQueue worker = worker(8);

        for (int attempt = 1; attempt < MAX_ATTEMPTS; attempt++) {
            Turn turn = worker.runOnce();
            assertEquals(1, turn.count(Status.REQUEUED));
            assertEquals(Optional.of(ErrorCode.NOT_READY), turn.books().get(0).error());
            assertEquals(Optional.of(BookState.DOWNLOADED), coordinator.state(new BookId(7)));
        }
        assertEquals(1, worker.runOnce().count(Status.FAILED));
        assertEquals(List.of(), writer.batches);
    }

    /** Principle 2 and §5: an outage of the store writes no state and does not count an attempt. */
    @Test
    void whenTheIndexStoreIsDownNothingIsIndexedAndNoAttemptIsLost() throws InterruptedException {
        downloaded(1, 2);
        writer.down = true;
        IndexFromQueue worker = worker(8);

        for (int turn = 0; turn < MAX_ATTEMPTS + 2; turn++) {
            Turn down = worker.runOnce();
            assertEquals(2, down.count(Status.REQUEUED));
            assertEquals(Optional.of(ErrorCode.STORAGE_UNAVAILABLE), down.books().get(0).error());
        }
        assertEquals(Set.of(), coordinator.idsIn(BookState.INDEXED));
        assertEquals(Set.copyOf(ids(1, 2)), coordinator.idsIn(BookState.DOWNLOADED));

        writer.down = false;
        assertEquals(2, worker.runOnce().count(Status.COMPLETED));
        assertEquals(Set.copyOf(ids(1, 2)), coordinator.idsIn(BookState.INDEXED));
    }

    /**
     * The worker stalls while writing, its lease expires and the coordinator requeues the book:
     * the late completion does not count, and another worker indexes it again (idempotently).
     */
    @Test
    void aLateWorkerLosesTheBookAndAnotherIndexesItAgain() throws InterruptedException {
        downloaded(1);
        writer.meanwhile = () -> {
            clock.advance(LEASE.plusSeconds(1));
            coordinator.requeueExpired();
        };

        Turn late = worker(8).runOnce();

        assertEquals(1, late.count(Status.LEASE_LOST));
        assertEquals(Optional.of(BookState.DOWNLOADED), coordinator.state(new BookId(1)));
        writer.meanwhile = null;
        assertEquals(1, worker(8).runOnce().count(Status.COMPLETED));
        assertEquals(ids(1), index.postings("book1"), "written twice, indexed once");
    }

    @Test
    void theErrorCodesAreThoseOfTheContract() {
        assertEquals(ErrorCode.EMPTY_BOOK, IndexFromQueue.errorCodeOf(new EmptyBookException(new BookId(1))));
        assertEquals(ErrorCode.STORAGE_UNAVAILABLE,
                IndexFromQueue.errorCodeOf(new StorageUnavailableException("MongoDB")));
        assertEquals(ErrorCode.INTERNAL_ERROR, IndexFromQueue.errorCodeOf(new IllegalStateException("bug")));
    }

    /** The fake writer, recording each batch; it can be down, or run something while it writes. */
    private static final class RecordingWriter implements IndexWriter {

        private final IndexWriter delegate;
        final List<Set<BookId>> batches = new ArrayList<>();
        boolean down;
        Runnable meanwhile;

        RecordingWriter(IndexWriter delegate) {
            this.delegate = delegate;
        }

        @Override
        public void add(IndexBatch batch) {
            if (down) {
                throw new StorageUnavailableException("index store");
            }
            if (meanwhile != null) {
                meanwhile.run();
            }
            delegate.add(batch);
            batches.add(batch.ids());
        }
    }
}
