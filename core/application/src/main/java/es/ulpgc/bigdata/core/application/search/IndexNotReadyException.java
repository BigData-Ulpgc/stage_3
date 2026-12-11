package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.domain.error.DomainException;

/**
 * This worker has not loaded any index version yet (HTTP 503 INDEX_NOT_READY). A ready worker
 * never throws it: readiness needs a loaded version, so only a direct call can get it.
 */
public final class IndexNotReadyException extends DomainException {

    public IndexNotReadyException() {
        super("no index version loaded yet");
    }
}
