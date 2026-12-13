package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.domain.error.DomainException;

import java.util.Objects;

/**
 * A request the client must fix (HTTP 400): a required parameter missing, or a value out of the
 * contract. {@link #field()} names the parameter, as the {@code field} of the error body.
 */
public final class InvalidQueryException extends DomainException {

    /** The two 400 codes of the contract. */
    public enum Reason {
        /** MISSING_PARAMETER: a required parameter is missing or blank. */
        MISSING,
        /** INVALID_PARAMETER: present but not valid. */
        INVALID
    }

    private final Reason reason;
    private final String field;

    private InvalidQueryException(Reason reason, String field, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
        this.field = Objects.requireNonNull(field, "field");
    }

    public static InvalidQueryException missing(String field) {
        return new InvalidQueryException(Reason.MISSING, field, field + " is required");
    }

    public static InvalidQueryException invalid(String field, String message) {
        return new InvalidQueryException(Reason.INVALID, field, message);
    }

    public Reason reason() {
        return reason;
    }

    public String field() {
        return field;
    }
}
