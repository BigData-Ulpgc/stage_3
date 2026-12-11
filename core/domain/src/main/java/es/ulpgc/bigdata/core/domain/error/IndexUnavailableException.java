package es.ulpgc.bigdata.core.domain.error;

/** The index cannot answer now: no version loaded yet, the snapshot was dropped, or the distributed index lost partitions. The worker must leave the routing pool (readiness false). */
public final class IndexUnavailableException extends DomainException {

    public IndexUnavailableException(String reason) {
        super("index unavailable: " + reason);
    }

    public IndexUnavailableException(String reason, Throwable cause) {
        super("index unavailable: " + reason, cause);
    }
}
