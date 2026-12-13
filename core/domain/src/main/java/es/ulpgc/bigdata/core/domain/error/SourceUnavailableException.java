package es.ulpgc.bigdata.core.domain.error;

import es.ulpgc.bigdata.core.domain.book.BookId;

/** The source could not be read now (timeout, network, HTTP 5xx, I/O): a TRANSIENT error, DOWNLOAD_FAILED; the book is retried. */
public final class SourceUnavailableException extends DomainException {

    private final BookId book;

    public SourceUnavailableException(BookId book, String reason) {
        super("source unavailable for book " + book + ": " + reason);
        this.book = book;
    }

    public SourceUnavailableException(BookId book, String reason, Throwable cause) {
        super("source unavailable for book " + book + ": " + reason, cause);
        this.book = book;
    }

    public BookId book() {
        return book;
    }
}
