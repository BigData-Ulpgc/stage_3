package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import es.ulpgc.bigdata.core.domain.task.Stage;

/**
 * Names of the Hazelcast structures of the coordination contract (api/contracts/coordination.md).
 * They are written ONLY here and in hazelcast/hazelcast.yaml, which configures the same names.
 */
final class CoordinationNames {

    /** IMap&lt;Integer, BookTask&gt;: the state of each book, the truth. */
    static final String BOOK_STATE = "book-state";
    /** IQueue&lt;Integer&gt;: ids waiting to be downloaded. */
    static final String INGEST_QUEUE = "ingest-queue";
    /** IQueue&lt;Integer&gt;: ids waiting to be indexed. */
    static final String INDEX_QUEUE = "index-queue";

    private CoordinationNames() {
    }

    /** The queue where the books waiting for {@code stage} are. */
    static String queueOf(Stage stage) {
        return switch (stage) {
            case INGESTION -> INGEST_QUEUE;
            case INDEXING -> INDEX_QUEUE;
        };
    }
}
