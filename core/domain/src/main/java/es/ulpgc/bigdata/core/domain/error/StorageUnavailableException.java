package es.ulpgc.bigdata.core.domain.error;

/** The store behind a port cannot be reached (MongoDB without a primary, Hazelcast without quorum...): an OUTAGE, retried without counting an attempt. */
public final class StorageUnavailableException extends DomainException {

    public StorageUnavailableException(String what) {
        super(what + " unavailable");
    }

    public StorageUnavailableException(String what, Throwable cause) {
        super(what + " unavailable", cause);
    }
}
