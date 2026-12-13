package es.ulpgc.bigdata.core.application.contract;

import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.BookNotFoundException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Contract of {@link BookSource}. */
public abstract class BookSourceContract {

    protected static final BookId BOOK = new BookId(1342);
    protected static final BookId MISSING = new BookId(999_999_998);
    protected static final String TEXT = "Title: Pride and Prejudice\nAuthor: Jane Austen\n\n"
            + "*** START OF THE PROJECT GUTENBERG EBOOK 1342 ***\nIt is a truth universally acknowledged...\n";

    /** A source that has exactly these books. */
    protected abstract BookSource sourceWith(Map<BookId, String> texts);

    @Test
    void returnsTheTextUntouched() {
        assertEquals(TEXT, sourceWith(Map.of(BOOK, TEXT)).fetch(BOOK));
    }

    @Test
    void aBookTheSourceDoesNotHaveIsNotFound() {
        BookNotFoundException e = assertThrows(BookNotFoundException.class,
                () -> sourceWith(Map.of(BOOK, TEXT)).fetch(MISSING));
        assertEquals(MISSING, e.book());
    }
}
