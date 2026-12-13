package es.ulpgc.bigdata.core.domain.error;

import es.ulpgc.bigdata.core.domain.book.BookId;

/** The source does not have this book (HTTP 404, no file): a PERMANENT error, NOT_FOUND. */
public final class BookNotFoundException extends DomainException {

    private final BookId book;

    public BookNotFoundException(BookId book) {
        super("book " + book + " not found in the source");
        this.book = book;
    }

    public BookNotFoundException(BookId book, Throwable cause) {
        super("book " + book + " not found in the source", cause);
        this.book = book;
    }

    public BookId book() {
        return book;
    }
}
