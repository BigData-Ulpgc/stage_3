package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.DomainException;

/**
 * The book is not in the manifest of the served version (HTTP 404 NOT_FOUND, field book_id),
 * even if it was ingested or indexed: only a publication makes it visible.
 */
public final class BookNotPublishedException extends DomainException {

    private final BookId book;

    public BookNotPublishedException(BookId book, long version) {
        super("book " + book + " is not in index version " + version);
        this.book = book;
    }

    public BookId book() {
        return book;
    }
}
