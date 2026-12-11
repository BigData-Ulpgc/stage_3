package es.ulpgc.bigdata.core.application.index;

import es.ulpgc.bigdata.core.domain.book.BookId;

import java.util.Objects;

/**
 * The book has no indexable term: it could never be found, so it is not written (Stage 2's rule).
 * PERMANENT, {@code EMPTY_BOOK} (coordination contract §5).
 */
public final class EmptyBookException extends RuntimeException {

    private final BookId book;

    public EmptyBookException(BookId book) {
        super("book " + Objects.requireNonNull(book, "book") + " has no indexable term");
        this.book = book;
    }

    public BookId book() {
        return book;
    }
}
