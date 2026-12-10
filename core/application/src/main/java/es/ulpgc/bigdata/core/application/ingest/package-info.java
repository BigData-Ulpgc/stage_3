/**
 * The ingestion use case (CF-05): the same for every worker with the role {@code ingest}.
 *
 * <p>{@link es.ulpgc.bigdata.core.application.ingest.IngestBook} fetches one book from the
 * {@link es.ulpgc.bigdata.core.application.port.BookSource}, splits it and stores it, ready last,
 * in the {@link es.ulpgc.bigdata.core.application.port.DocumentStore}.
 * {@link es.ulpgc.bigdata.core.application.ingest.IngestFromQueue} is one turn of a worker: claim a
 * book from the {@link es.ulpgc.bigdata.core.application.port.WorkCoordinator}, ingest it, then
 * complete or fail the claim.
 */
package es.ulpgc.bigdata.core.application.ingest;
