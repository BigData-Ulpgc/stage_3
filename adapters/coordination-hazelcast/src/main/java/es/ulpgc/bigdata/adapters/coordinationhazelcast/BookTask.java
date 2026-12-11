package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.Stage;
import es.ulpgc.bigdata.core.domain.task.TaskId;

import java.time.Instant;
import java.util.Objects;

/**
 * The value of {@code book-state} for one book (coordination contract v2, plan §7.2).
 *
 * <p>Stored with Compact serialization, field by field: the members (the official image, without
 * our classes) can compare it in {@code replace(id, expected, next)} and query {@code state} and
 * {@code leaseUntil}. Adding, removing or renaming a field changes the format: empty the cluster
 * after such a change. Its type name is this class name: never copy it to another package.
 *
 * <p>Immutable: each transition builds a new value, and the coordinator writes it only if the
 * entry is still the one it read.
 *
 * @param bookId     the key, repeated so that a value is self-describing
 * @param state      a {@link BookState} name
 * @param owner      the node of the last claim, kept after it for diagnosis; null before any
 * @param taskId     the task id of the last claim, kept like owner; null before any
 * @param leaseUntil epoch ms until which the owner may work on the book; 0 outside a working state
 * @param attempts   failed attempts in the current stage; back to 0 when a stage completes
 * @param lastError  {@code CODE: message} of the last failure, kept for diagnosis
 * @param enqueuedAt epoch ms when the id entered its current queue
 * @param startedAt  epoch ms of the last claim
 * @param finishedAt epoch ms when the last stage completed
 */
record BookTask(int bookId, String state, String owner, String taskId, long leaseUntil, int attempts,
                String lastError, long enqueuedAt, long startedAt, long finishedAt) {

    /** Longest lastError kept: it travels with every read of the entry. */
    static final int MAX_ERROR_LENGTH = 300;

    BookTask {
        BookState.valueOf(Objects.requireNonNull(state, "state"));   // fails on a name that is not a state
    }

    /** A seeded book, waiting for ingestion. */
    static BookTask pending(BookId id, long now) {
        return new BookTask(id.value(), BookState.PENDING.name(), null, null, 0, 0, null, now, 0, 0);
    }

    BookState bookState() {
        return BookState.valueOf(state);
    }

    /** True while {@code claim} is the claim in force: same task, still in the working state of its stage. */
    boolean isHeldBy(Claim claim) {
        return bookState() == claim.stage().working() && claim.taskId().value().equals(taskId);
    }

    Claim toClaim(Stage stage) {
        return new Claim(new BookId(bookId), stage, new TaskId(taskId), new NodeId(owner),
                Instant.ofEpochMilli(leaseUntil), attempts + 1);
    }

    BookTask claimed(Stage stage, NodeId node, TaskId task, long until, long now) {
        return new BookTask(bookId, stage.working().name(), node.value(), task.value(), until, attempts,
                lastError, enqueuedAt, now, finishedAt);
    }

    BookTask renewed(long until) {
        return new BookTask(bookId, state, owner, taskId, until, attempts, lastError, enqueuedAt, startedAt,
                finishedAt);
    }

    /** Done; after ingestion it waits for indexing, so it enters that queue now. */
    BookTask completed(Stage stage, long now) {
        return new BookTask(bookId, stage.done().name(), owner, taskId, 0, 0, lastError, now, startedAt, now);
    }

    /**
     * After a failed attempt: a PERMANENT error, or the last attempt, fails the book; otherwise it
     * goes back to the queue of the stage. An OUTAGE does not count the attempt (contract §4.3).
     */
    BookTask failedAttempt(Stage stage, ErrorCode code, String message, int maxAttempts, long now) {
        int failures = code.kind() == ErrorCode.Kind.OUTAGE ? attempts : attempts + 1;
        String error = describe(code, message);
        if (code.kind() == ErrorCode.Kind.PERMANENT || failures >= maxAttempts) {
            return new BookTask(bookId, BookState.FAILED.name(), owner, taskId, 0, failures, error, enqueuedAt,
                    startedAt, finishedAt);
        }
        return new BookTask(bookId, stage.waiting().name(), owner, taskId, 0, failures, error, now, startedAt,
                finishedAt);
    }

    BookTask published() {
        return new BookTask(bookId, BookState.PUBLISHED.name(), owner, taskId, 0, 0, lastError, enqueuedAt,
                startedAt, finishedAt);
    }

    /** {@code CODE: message}, cut to {@link #MAX_ERROR_LENGTH} characters. */
    static String describe(ErrorCode code, String message) {
        String text = message == null || message.isBlank() ? code.name() : code.name() + ": " + message.strip();
        return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
    }
}
