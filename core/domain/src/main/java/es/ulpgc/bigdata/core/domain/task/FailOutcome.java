package es.ulpgc.bigdata.core.domain.task;

/** What {@code WorkCoordinator.fail} did with the book. */
public enum FailOutcome {
    /** Back in its queue, to be retried by any worker. */
    REQUEUED,
    /** FAILED for good: a permanent error, or MAX_ATTEMPTS reached. */
    FAILED,
    /** Nothing: the claim was no longer valid (its lease expired and the book moved on). */
    LEASE_LOST
}
