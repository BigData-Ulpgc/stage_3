package es.ulpgc.bigdata.core.domain.index;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IndexBatchTest {

    private static IndexedBook book(int id, String... terms) {
        return new IndexedBook(new BookMetadata(new BookId(id), null, null, null, null, null, null), Set.of(terms));
    }

    @Test
    void aBookAppearsOnceInABatch() {
        assertThrows(IllegalArgumentException.class, () -> IndexBatch.of(book(1, "a"), book(1, "b")));
    }

    @Test
    void termsAreSortedAndCannotBeEmpty() {
        assertEquals("[a, b, c]", book(1, "c", "a", "b").terms().toString());
        assertThrows(IllegalArgumentException.class, () -> book(1, ""));
    }

    @Test
    void theIdsOfTheBatch() {
        assertEquals(Set.of(new BookId(1), new BookId(2)), IndexBatch.of(book(1, "a"), book(2, "a")).ids());
    }
}
