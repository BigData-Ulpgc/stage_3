package es.ulpgc.bigdata.core.application.port;

import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;

import java.util.Optional;

/**
 * Elects one worker per role, with a fencing token (FB-2, ADR R3). Owner: Carlos (CF-04).
 * Adapter: a document per role in MongoDB, updated with a conditional findOneAndUpdate (the
 * FencedLock of Hazelcast's CP Subsystem is not in the free edition of 5.x). The lease length
 * is a setting of the adapter.
 *
 * <p>Holding the lease says who SHOULD act; the token is what makes it SAFE: a holder can lose
 * its lease without noticing (a GC pause), so every write it makes carries the token and the
 * store rejects tokens older than the newest it has seen. Roles are independent.
 */
public interface LeaderLease {

    /**
     * Takes the role if nobody holds it or its lease expired. A new acquisition always gets a
     * token value higher than every previous one of that role. If {@code node} already holds the
     * role, it gets its current token back (and the lease is renewed).
     *
     * @return empty if another node holds the role
     */
    Optional<FencingToken> tryAcquire(LeaseRole role, NodeId node);

    /**
     * Extends the lease. Call it well before it expires (e.g. every third of its length).
     *
     * @return false if this token no longer holds the role: stop acting at once
     */
    boolean renew(FencingToken token);

    /** Gives the role up (orderly stop), so another node takes it without waiting. No-op if stale. */
    void release(FencingToken token);
}
