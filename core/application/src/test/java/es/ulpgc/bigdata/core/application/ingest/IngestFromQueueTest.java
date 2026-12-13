package es.ulpgc.bigdata.core.application.ingest;

import es.ulpgc.bigdata.core.application.fake.InMemoryBookSource;
import es.ulpgc.bigdata.core.application.fake.InMemoryDocumentStore;
import es.ulpgc.bigdata.core.application.fake.InMemoryWorkCoordinator;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.ingest.IngestFromQueue.Turn;
import es.ulpgc.bigdata.core.application.ingest.IngestFromQueue.Turn.Status;
import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.Stage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static es.ulpgc.bigdata.core.application.ingest.IngestBookTest.BOOK;
import static es.ulpgc.bigdata.core.application.ingest.IngestBookTest.NODE;
import static es.ulpgc.bigdata.core.application.ingest.IngestBookTest.NOW;
import static es.ulpgc.bigdata.core.application.ingest.IngestBookTest.NO_MARKERS;
import static es.ulpgc.bigdata.core.application.ingest.IngestBookTest.TEXT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IngestFromQueueTest {

    private static final Duration LEASE = Duration.ofSeconds(120);
    private static final Duration NO_WAIT = Duration.ZERO;

    private final MutableClock clock = new MutableClock(NOW);
    private final InMemoryWorkCoordinator coordinator = new InMemoryWorkCoordinator(clock, LEASE, 3);
    private final InMemoryBookSource source = new InMemoryBookSource(Map.of(BOOK, TEXT, NO_MARKERS, "no markers"));

    private IngestFromQueue worker(BookSource source, DocumentStore store) {
        return new IngestFromQueue(coordinator, new IngestBook(source, store, NODE, clock), NODE, NO_WAIT);
    }

    private Turn turnOn(BookId book) throws InterruptedException {
        return turnOn(book, source, new InMemoryDocumentStore());
    }

    private Turn turnOn(BookId book, BookSource source, DocumentStore store) throws InterruptedException {
        coordinator.seed(List.of(book));
        return worker(source, store).runOnce();
    }

    @Test
    void anEmptyQueueIsAnIdleTurn() throws InterruptedException {
        Turn turn = worker(source, new InMemoryDocumentStore()).runOnce();

        assertEquals(Status.IDLE, turn.status());
        assertEquals(Optional.empty(), turn.claim());
    }

    @Test
    void anIngestedBookIsDownloadedAndQueuedForIndexing() throws InterruptedException {
        Turn turn = turnOn(BOOK);

        assertEquals(Status.COMPLETED, turn.status());
        assertEquals(BOOK, turn.claim().orElseThrow().bookId());
        assertEquals(NODE, turn.claim().orElseThrow().owner());
        assertEquals(Optional.of(BookState.DOWNLOADED), coordinator.state(BOOK));
        assertTrue(coordinator.claim(Stage.INDEXING, NODE, NO_WAIT).isPresent());
    }

    @Test
    void aBookTheSourceDoesNotHaveFailsForGood() throws InterruptedException {
        BookId missing = new BookId(999);
        Turn turn = turnOn(missing);

        assertEquals(Status.FAILED, turn.status());
        assertEquals(Optional.of(ErrorCode.NOT_FOUND), turn.error());
        assertEquals(Optional.of(BookState.FAILED), coordinator.state(missing));
    }

    @Test
    void aBookWithoutMarkersFailsForGood() throws InterruptedException {
        Turn turn = turnOn(NO_MARKERS);

        assertEquals(Status.FAILED, turn.status());
        assertEquals(Optional.of(ErrorCode.INVALID_BOOK), turn.error());
    }

    @Test
    void aSourceThatIsDownRequeuesTheBookForAnotherTry() throws InterruptedException {
        source.breakFor(BOOK);
        Turn turn = turnOn(BOOK);

        assertEquals(Status.REQUEUED, turn.status());
        assertEquals(Optional.of(ErrorCode.DOWNLOAD_FAILED), turn.error());
        assertEquals(Optional.of(BookState.PENDING), coordinator.state(BOOK));

        source.repair(BOOK);
        assertEquals(Status.COMPLETED, worker(source, new InMemoryDocumentStore()).runOnce().status());
    }

    @Test
    void aStorageOutageRequeuesTheBookWithoutCountingTheAttempt() throws InterruptedException {
        InMemoryWorkCoordinator oneAttempt = new InMemoryWorkCoordinator(clock, LEASE, 1);
        oneAttempt.seed(List.of(BOOK));
        IngestBook ingest = new IngestBook(source, new RefusingStore(new StorageUnavailableException("document store")),
                NODE, clock);

        Turn turn = new IngestFromQueue(oneAttempt, ingest, NODE, NO_WAIT).runOnce();

        assertEquals(Status.REQUEUED, turn.status());
        assertEquals(Optional.of(ErrorCode.STORAGE_UNAVAILABLE), turn.error());
        assertEquals(Optional.of(BookState.PENDING), oneAttempt.state(BOOK));
    }

    /** Review of #17: a book over the 16 MB of a MongoDB document fails for good, it is not retried. */
    @Test
    void aBookTooLargeForTheStoreFailsForGood() throws InterruptedException {
        DocumentStore tooSmall = new RefusingStore(new InvalidBookException(BOOK, "larger than 16 MB"));

        Turn turn = turnOn(BOOK, source, tooSmall);

        assertEquals(Status.FAILED, turn.status());
        assertEquals(Optional.of(ErrorCode.INVALID_BOOK), turn.error());
    }

    @Test
    void workFinishedAfterTheLeaseExpiredDoesNotCount() throws InterruptedException {
        BookSource slowSource = id -> {
            clock.advance(LEASE.plusSeconds(1));
            coordinator.requeueExpired();                   // what the coordinator does meanwhile
            return TEXT;
        };

        Turn turn = turnOn(BOOK, slowSource, new InMemoryDocumentStore());

        assertEquals(Status.LEASE_LOST, turn.status());
        assertEquals(Optional.of(BookState.PENDING), coordinator.state(BOOK));
    }

    @Test
    void anUnexpectedErrorIsAnInternalErrorAndTheBookIsRetried() throws InterruptedException {
        BookSource buggySource = id -> {
            throw new IllegalStateException("a bug in an adapter");
        };

        Turn turn = turnOn(BOOK, buggySource, new InMemoryDocumentStore());

        assertEquals(Status.REQUEUED, turn.status());
        assertEquals(Optional.of(ErrorCode.INTERNAL_ERROR), turn.error());
    }

    /** A document store that has no book and refuses every write with the same error. */
    private record RefusingStore(RuntimeException refusal) implements DocumentStore {

        @Override
        public void save(StoredBook book) {
            throw refusal;
        }

        @Override
        public void markReady(BookId id) {
            throw refusal;
        }

        @Override
        public Optional<StoredBook> findReady(BookId id) {
            return Optional.empty();
        }

        @Override
        public Set<BookId> readyIds() {
            return Set.of();
        }
    }
}
