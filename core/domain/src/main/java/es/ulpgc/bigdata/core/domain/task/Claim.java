package es.ulpgc.bigdata.core.domain.task;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;

import java.time.Instant;
import java.util.Objects;

/**
 * A worker holds a book in one stage until {@code leaseUntil}. Only the holder of the CURRENT
 * claim (same task id) may complete or fail it: once the lease expires the book is requeued and a
 * new claim with a new task id replaces this one.
 *
 * @param attempt 1 on the first claim of this stage, +1 on each retry
 */
public record Claim(BookId bookId, Stage stage, TaskId taskId, NodeId owner, Instant leaseUntil,
                    int attempt) {

    public Claim {
        Objects.requireNonNull(bookId, "bookId");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(leaseUntil, "leaseUntil");
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt starts at 1: " + attempt);
        }
    }
}
