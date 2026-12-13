package es.ulpgc.bigdata.core.application.port;

import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;

/**
 * Writes indexed books where the next version will take them from (plan §4.4, step 3). Owner:
 * Daniel R. (DR-06, DR-08, DR-09). Adapters: index-local (design A: a segment that the publisher
 * merges into the next immutable version) and index-hazelcast (design B: posting lists in an
 * IMap, partitioned by term, with a backup on another machine).
 *
 * <p>Writing does NOT make the books searchable: only a publication does (IndexPublisher). Any
 * number of indexers may write at the same time, on any node.
 */
public interface IndexWriter {

    /**
     * Writes a batch. Idempotent: writing the same batch again (a retry after a failure half-way)
     * leaves the index exactly as writing it once. When it returns, the batch is durable enough
     * for the publisher to include it; only then may the tasks be completed.
     *
     * @throws StorageUnavailableException nothing or part of the batch was written: retry it whole
     */
    void add(IndexBatch batch);
}
