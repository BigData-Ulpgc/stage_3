package es.ulpgc.bigdata.core.domain.book;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;
import java.util.TreeSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BookIdTest {

    @Test
    void parsesCanonicalIds() {
        assertEquals(Optional.of(new BookId(1342)), BookId.parse("1342"));
        assertEquals(Optional.of(new BookId(BookId.MAX)), BookId.parse("999999999"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "007", "-1", "+5", "1e3", " 12", "1000000000", "abc"})
    void rejectsAnythingElse(String text) {
        assertEquals(Optional.empty(), BookId.parse(text));
    }

    @Test
    void rejectsNullAndOutOfRangeValues() {
        assertEquals(Optional.empty(), BookId.parse(null));
        assertThrows(IllegalArgumentException.class, () -> new BookId(0));
        assertThrows(IllegalArgumentException.class, () -> new BookId(BookId.MAX + 1));
    }

    @Test
    void ordersByValue() {
        TreeSet<BookId> ids = new TreeSet<>(List.of(new BookId(100), new BookId(9), new BookId(20)));
        assertEquals(List.of(new BookId(9), new BookId(20), new BookId(100)), List.copyOf(ids));
    }
}
