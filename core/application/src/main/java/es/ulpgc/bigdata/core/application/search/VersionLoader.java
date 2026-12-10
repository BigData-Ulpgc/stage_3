package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.domain.index.Manifest;

/**
 * Makes an {@code IndexReader} serve a version. Each design's reader implements it: A downloads
 * the version's artifact, B reads the metadata of its books. All or nothing: if it throws, the
 * reader keeps serving the version it had.
 */
@FunctionalInterface
public interface VersionLoader {

    /**
     * @throws es.ulpgc.bigdata.core.domain.error.IndexUnavailableException   the version is
     *         damaged or incomplete
     * @throws es.ulpgc.bigdata.core.domain.error.StorageUnavailableException the store did not
     *         answer: try again
     */
    void load(Manifest manifest);
}
