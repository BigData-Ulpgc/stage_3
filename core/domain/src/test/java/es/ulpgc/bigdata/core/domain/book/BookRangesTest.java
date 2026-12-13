package es.ulpgc.bigdata.core.domain.book;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookRangesTest {

    @Test
    void idsAndRangesInTheOrderWrittenWithoutRepetitions() {
        assertEquals(List.of(new BookId(3), new BookId(1), new BookId(2), new BookId(7)),
                BookRanges.parse(" 3, 1-3 ,7,2"));
    }

    @Test
    void aBlankTextIsNoBooks() {
        assertEquals(List.of(), BookRanges.parse(" , "));
    }

    @Test
    void aWrongItemIsNamedInTheMessage() {
        for (String wrong : List.of("abc", "5-2", "1-2-3", "0", "1-", "1-2000000")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> BookRanges.parse("1," + wrong));
            assertTrue(e.getMessage().startsWith("'" + wrong + "'"), e.getMessage());
        }
    }
}
