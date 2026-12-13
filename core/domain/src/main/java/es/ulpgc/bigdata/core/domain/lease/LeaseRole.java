package es.ulpgc.bigdata.core.domain.lease;

/**
 * The jobs that only ONE worker of the cluster may do at a time (plan §4.4). Any worker can
 * compete for them; the LeaderLease decides which one holds each.
 */
public enum LeaseRole {
    /** Seeds work and requeues the tasks whose lease expired (Stage 2's Control module). */
    COORDINATOR,
    /** Publishes new index versions (FB-2: never two publishers at once). */
    PUBLISHER
}
