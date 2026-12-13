package es.ulpgc.bigdata.core.domain.error;

/**
 * Base of the errors the ports throw (plan §10): every adapter translates the exceptions of its
 * technology (MongoException, HazelcastException, IOException...) into one of these, so the core
 * never sees an infrastructure exception. Unchecked, like the rest of the domain rules.
 */
public abstract class DomainException extends RuntimeException {

    protected DomainException(String message) {
        super(message);
    }

    protected DomainException(String message, Throwable cause) {
        super(message, cause);
    }
}
