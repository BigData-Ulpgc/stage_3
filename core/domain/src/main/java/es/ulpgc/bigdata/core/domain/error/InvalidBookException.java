package es.ulpgc.bigdata.core.domain.error;

import es.ulpgc.bigdata.core.domain.book.BookId;

/**
 * The source served the book, but its text has no Gutenberg START/END markers, so it cannot be
 * split into header and body. PERMANENT, INVALID_BOOK: downloading it again gives the same text.
 */
public final class InvalidBookException extends DomainException {

    private final BookId book;

    public InvalidBookException(BookId book) {
        super("book " + book + " has no Project Gutenberg START/END markers");
        this.book = book;
    }

    public BookId book() {
        return book;
    }
}
