package es.ulpgc.bigdata.core.domain.task;

/**
 * Why a task failed, and so what happens to the book (Stage 2, unchanged): a PERMANENT error
 * fails it at once, a TRANSIENT one is retried up to MAX_ATTEMPTS, an OUTAGE (the storage is down)
 * is retried without counting an attempt, because the book did nothing wrong.
 */
public enum ErrorCode {
    NOT_FOUND(Kind.PERMANENT),
    INVALID_BOOK(Kind.PERMANENT),
    EMPTY_BOOK(Kind.PERMANENT),
    DOWNLOAD_FAILED(Kind.TRANSIENT),
    NOT_READY(Kind.TRANSIENT),
    LEASE_EXPIRED(Kind.TRANSIENT),
    INTERNAL_ERROR(Kind.TRANSIENT),
    STORAGE_UNAVAILABLE(Kind.OUTAGE);

    public enum Kind { PERMANENT, TRANSIENT, OUTAGE }

    private final Kind kind;

    ErrorCode(Kind kind) {
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
