package es.ulpgc.bigdata.core.domain.error;

import es.ulpgc.bigdata.core.domain.lease.FencingToken;

/**
 * A write carried a fencing token older than one the store has already seen (FB-2): its holder
 * lost the lease, maybe without noticing. The write was rejected and nothing changed.
 */
public final class StaleTokenException extends DomainException {

    private final transient FencingToken token;
    private final long newest;

    public StaleTokenException(FencingToken token, long newest) {
        super("stale token " + token + ": the store has already seen " + token.role() + "#" + newest);
        this.token = token;
        this.newest = newest;
    }

    public FencingToken token() {
        return token;
    }

    /** The highest token value the store had seen for that role. */
    public long newest() {
        return newest;
    }
}
