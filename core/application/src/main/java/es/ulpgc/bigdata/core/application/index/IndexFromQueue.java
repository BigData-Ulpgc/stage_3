package es.ulpgc.bigdata.core.application.index;

import es.ulpgc.bigdata.core.application.port.IndexWriter;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.DocumentNotReadyException;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import es.ulpgc.bigdata.core.domain.error.LeaseLostException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.FailOutcome;
import es.ulpgc.bigdata.core.domain.task.Stage;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One turn of an index worker (DR-06): claim up to {@code batchSize} books of the indexing queue,
 * prepare each one ({@link IndexBook}), write the prepared ones in ONE batch, and only then complete
 * their tasks. Any worker with the role {@code index} runs it in a loop; threads, pauses and logs
 * live in whatever drives it.
 *
 * <ul>
 *   <li><b>The state follows its evidence</b> (coordination contract, principle 2): a book becomes
 *       INDEXED only after {@link IndexWriter#add} returned, which means the batch is durable.</li>
 *   <li><b>One bad book does not sink the batch:</b> a book that cannot be prepared fails on its
 *       own (EMPTY_BOOK, INVALID_BOOK, NOT_READY...) and the others are written.</li>
 *   <li><b>A failed write fails the whole batch</b> with the code of the failure: an outage of the
 *       store is {@code STORAGE_UNAVAILABLE}, which does not count an attempt. Writing is
 *       idempotent, so writing the batch again on the retry is harmless.</li>
 *   <li>A claim that expired meanwhile ends as {@link Turn.Status#LEASE_LOST}: another worker owns
 *       the book now, and what this one wrote is the same it will write.</li>
 * </ul>
 *
 * <p>If the coordination itself is down, {@code StorageUnavailableException} from the
 * coordinator reaches the caller: the books stay claimed until their lease expires and the
 * coordinator requeues them.
 */
public final class IndexFromQueue {

    /** What one turn did, one entry per claimed book, for the worker's log and counters (CF-06). */
    public record Turn(List<Book> books) {

        public enum Status {
            /** The book is INDEXED: written, waiting for the next publication. */
            COMPLETED,
            /** It failed and is back in the queue. */
            REQUEUED,
            /** It failed for good. */
            FAILED,
            /** The lease expired before the end: another worker owns the book now. */
            LEASE_LOST
        }

        /** What happened to one claimed book. */
        public record Book(Claim claim, Status status, Optional<ErrorCode> error) {
            public Book {
                Objects.requireNonNull(claim, "claim");
                Objects.requireNonNull(status, "status");
                Objects.requireNonNull(error, "error");
            }
        }

        public Turn {
            books = List.copyOf(books);
        }

        /** No book arrived while waiting. */
        public boolean idle() {
            return books.isEmpty();
        }

        public long count(Status status) {
            return books.stream().filter(book -> book.status() == status).count();
        }
    }

    private final WorkCoordinator coordinator;
    private final IndexBook index;
    private final IndexWriter writer;
    private final NodeId node;
    private final Duration claimWait;
    private final int batchSize;

    /**
     * @param claimWait how long one turn waits for the FIRST book before it is idle; the rest of
     *                  the batch is only what is already in the queue
     * @param batchSize the most books written in one batch (INDEX_BATCH_SIZE)
     */
    public IndexFromQueue(WorkCoordinator coordinator, IndexBook index, IndexWriter writer, NodeId node,
                          Duration claimWait, int batchSize) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.index = Objects.requireNonNull(index, "index");
        this.writer = Objects.requireNonNull(writer, "writer");
        this.node = Objects.requireNonNull(node, "node");
        this.claimWait = Objects.requireNonNull(claimWait, "claimWait");
        if (batchSize < 1) {
            throw new IllegalArgumentException("the batch size must be at least 1: " + batchSize);
        }
        this.batchSize = batchSize;
    }

    public Turn runOnce() throws InterruptedException {
        Optional<Claim> first = coordinator.claim(Stage.INDEXING, node, claimWait);
        if (first.isEmpty()) {
            return new Turn(List.of());
        }
        List<Claim> claims = new ArrayList<>(List.of(first.get()));
        boolean interrupted = false;
        try {
            while (claims.size() < batchSize) {
                Optional<Claim> next = coordinator.claim(Stage.INDEXING, node, Duration.ZERO);
                if (next.isEmpty()) {
                    break;
                }
                claims.add(next.get());
            }
        } catch (InterruptedException e) {
            interrupted = true;                 // finish the books already claimed, then say so
        }
        try {
            return new Turn(process(claims));
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private List<Turn.Book> process(List<Claim> claims) {
        List<Turn.Book> done = new ArrayList<>();
        Map<Claim, IndexedBook> prepared = new LinkedHashMap<>();
        for (Claim claim : claims) {
            try {
                prepared.put(claim, index.prepare(claim.bookId()));
            } catch (RuntimeException failure) {
                done.add(failed(claim, failure));
            }
        }
        if (prepared.isEmpty()) {
            return done;
        }
        try {
            writer.add(new IndexBatch(List.copyOf(prepared.values())));
        } catch (RuntimeException failure) {
            prepared.keySet().forEach(claim -> done.add(failed(claim, failure)));
            return done;
        }
        prepared.keySet().forEach(claim -> done.add(complete(claim)));
        return done;
    }

    private Turn.Book complete(Claim claim) {
        try {
            coordinator.complete(claim);
            return new Turn.Book(claim, Turn.Status.COMPLETED, Optional.empty());
        } catch (LeaseLostException e) {
            return new Turn.Book(claim, Turn.Status.LEASE_LOST, Optional.empty());
        }
    }

    private Turn.Book failed(Claim claim, RuntimeException failure) {
        ErrorCode code = errorCodeOf(failure);
        FailOutcome outcome = coordinator.fail(claim, code, describe(failure));
        Turn.Status status = switch (outcome) {
            case REQUEUED -> Turn.Status.REQUEUED;
            case FAILED -> Turn.Status.FAILED;
            case LEASE_LOST -> Turn.Status.LEASE_LOST;
        };
        return new Turn.Book(claim, status, Optional.of(code));
    }

    /** The error code of the coordination contract (§5) for a failure while indexing. */
    static ErrorCode errorCodeOf(RuntimeException failure) {
        if (failure instanceof EmptyBookException) {
            return ErrorCode.EMPTY_BOOK;
        }
        if (failure instanceof InvalidBookException) {
            return ErrorCode.INVALID_BOOK;
        }
        if (failure instanceof DocumentNotReadyException) {
            return ErrorCode.NOT_READY;
        }
        if (failure instanceof StorageUnavailableException) {
            return ErrorCode.STORAGE_UNAVAILABLE;
        }
        return ErrorCode.INTERNAL_ERROR;
    }

    private static String describe(RuntimeException failure) {
        return Objects.requireNonNullElse(failure.getMessage(), failure.toString());
    }
}
