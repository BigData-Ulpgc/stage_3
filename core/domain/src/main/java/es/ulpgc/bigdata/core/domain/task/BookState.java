package es.ulpgc.bigdata.core.domain.task;

/**
 * State of a book in the pipeline (coordination contract v2, plan §7.2):
 * PENDING → INGESTING → DOWNLOADED → INDEXING → INDEXED → PUBLISHED, or FAILED.
 * A state is written only after its evidence is persistent (Stage 2 contract, principle 2).
 */
public enum BookState {
    PENDING,
    INGESTING,
    DOWNLOADED,
    INDEXING,
    INDEXED,
    PUBLISHED,
    FAILED
}
