package es.ulpgc.bigdata.core.application.ingest;

import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.BookNotFoundException;
import es.ulpgc.bigdata.core.domain.error.DocumentNotReadyException;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import es.ulpgc.bigdata.core.domain.error.LeaseLostException;
import es.ulpgc.bigdata.core.domain.error.SourceUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.FailOutcome;
import es.ulpgc.bigdata.core.domain.task.Stage;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * One turn of an ingest worker: claim the next book of the ingestion queue, ingest it, and tell
 * the coordinator how it went. Any worker with the role {@code ingest} runs it in a loop; the
 * threads, the pauses and the log live in the adapter that drives it (in-queue).
 *
 * <p>The book moves to DOWNLOADED (and to the indexing queue) only after {@link IngestBook}
 * returned, so the state is written after its evidence (the ready document). A failure becomes
 * the {@link ErrorCode} that decides whether the book is retried; a lease that expired meanwhile
 * makes the work not count ({@link Turn.Status#LEASE_LOST}).
 *
 * <p>If the coordination itself is down, {@code StorageUnavailableException} reaches the caller:
 * the book stays claimed until its lease expires and the coordinator requeues it.
 */
public final class IngestFromQueue {

    /** What one turn did, for the worker's log and counters (node-by-task matrix, CF-06). */
    public record Turn(Status status, Optional<Claim> claim, Optional<ErrorCode> error) {

        public enum Status {
            /** No book arrived while waiting. */
            IDLE,
            /** The book is DOWNLOADED and queued for indexing. */
            COMPLETED,
            /** It failed and is back in the queue. */
            REQUEUED,
            /** It failed for good. */
            FAILED,
            /** The lease expired before the end: another worker owns the book now. */
            LEASE_LOST
        }

        public Turn {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(claim, "claim");
            Objects.requireNonNull(error, "error");
        }

        static Turn idle() {
            return new Turn(Status.IDLE, Optional.empty(), Optional.empty());
        }

        static Turn completed(Claim claim) {
            return new Turn(Status.COMPLETED, Optional.of(claim), Optional.empty());
        }

        static Turn leaseLost(Claim claim) {
            return new Turn(Status.LEASE_LOST, Optional.of(claim), Optional.empty());
        }

        static Turn failed(Claim claim, ErrorCode error, FailOutcome outcome) {
            Status status = switch (outcome) {
                case REQUEUED -> Status.REQUEUED;
                case FAILED -> Status.FAILED;
                case LEASE_LOST -> Status.LEASE_LOST;
            };
            return new Turn(status, Optional.of(claim), Optional.of(error));
        }
    }

    private final WorkCoordinator coordinator;
    private final IngestBook ingest;
    private final NodeId node;
    private final Duration claimWait;

    /** @param claimWait how long one turn waits for a book before returning {@link Turn.Status#IDLE} */
    public IngestFromQueue(WorkCoordinator coordinator, IngestBook ingest, NodeId node, Duration claimWait) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.ingest = Objects.requireNonNull(ingest, "ingest");
        this.node = Objects.requireNonNull(node, "node");
        this.claimWait = Objects.requireNonNull(claimWait, "claimWait");
    }

    public Turn runOnce() throws InterruptedException {
        Optional<Claim> claim = coordinator.claim(Stage.INGESTION, node, claimWait);
        return claim.isEmpty() ? Turn.idle() : process(claim.get());
    }

    private Turn process(Claim claim) {
        try {
            ingest.ingest(claim.bookId());
        } catch (RuntimeException failure) {
            ErrorCode code = errorCodeOf(failure);
            return Turn.failed(claim, code, coordinator.fail(claim, code, describe(failure)));
        }
        return complete(claim);
    }

    private Turn complete(Claim claim) {
        try {
            coordinator.complete(claim);
            return Turn.completed(claim);
        } catch (LeaseLostException e) {
            return Turn.leaseLost(claim);
        }
    }

    /** The error code of the coordination contract for a failure of {@link IngestBook}. */
    static ErrorCode errorCodeOf(RuntimeException failure) {
        if (failure instanceof BookNotFoundException) {
            return ErrorCode.NOT_FOUND;
        }
        if (failure instanceof InvalidBookException) {
            return ErrorCode.INVALID_BOOK;
        }
        if (failure instanceof SourceUnavailableException) {
            return ErrorCode.DOWNLOAD_FAILED;
        }
        if (failure instanceof StorageUnavailableException) {
            return ErrorCode.STORAGE_UNAVAILABLE;
        }
        if (failure instanceof DocumentNotReadyException) {
            return ErrorCode.NOT_READY;
        }
        return ErrorCode.INTERNAL_ERROR;
    }

    private static String describe(RuntimeException failure) {
        return Objects.requireNonNullElse(failure.getMessage(), failure.toString());
    }
}
