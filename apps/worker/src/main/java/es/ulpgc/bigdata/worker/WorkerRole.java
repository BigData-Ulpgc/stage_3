package es.ulpgc.bigdata.worker;

/**
 * What a worker does (plan §4.5, statement §2.2). Any combination is valid, and every worker can
 * take any of them: changing roles is changing WORKER_ROLES and restarting, never the code.
 */
public enum WorkerRole {
    /** Claims books from the ingestion queue, downloads them and stores them as ready. */
    INGEST,
    /** Claims ready books from the indexing queue and writes them with the IndexWriter. */
    INDEX,
    /** Serves the search API from the published index version. */
    SEARCH,
    /** Competes for the coordinator lease: seeds work, re-queues expired leases, publishes. */
    COORDINATOR;

    /** The value as it is written in WORKER_ROLES. */
    public String configName() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
