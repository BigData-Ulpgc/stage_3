package es.ulpgc.bigdata.core.domain.error;

import es.ulpgc.bigdata.core.domain.book.BookId;

/**
 * The book can never be stored as it is: its text has no Gutenberg START/END markers, or it is
 * larger than the store accepts. PERMANENT, INVALID_BOOK: downloading it again gives the same text.
 */
public final class InvalidBookException extends DomainException {

    private final BookId book;

    /** The text has no START/END markers, so it cannot be split into header and body. */
    public InvalidBookException(BookId book) {
        this(book, "it has no Project Gutenberg START/END markers");
    }

    /** @param reason why the book cannot be stored, e.g. "larger than 16 MB" */
    public InvalidBookException(BookId book, String reason) {
        super("book " + book + " is invalid: " + reason);
        this.book = book;
    }

    public BookId book() {
        return book;
    }
}
