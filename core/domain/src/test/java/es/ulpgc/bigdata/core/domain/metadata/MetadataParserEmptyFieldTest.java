package es.ulpgc.bigdata.core.domain.metadata;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Regression of FB-1 (DR-03): "empty header fields can absorb the next line".
 *
 * <p>In Stage 2 ({@code stage2-final}) the patterns were {@code ^Field:\s*(.+)$}; {@code \s*}
 * crosses the line break, so an empty field took the next line as its value. Every case here
 * failed with the Stage 2 parser (see the PR of DR-03 for the run) and passes now.
 */
class MetadataParserEmptyFieldTest {

    private static final BookId ID = new BookId(1342);
    private final MetadataParser parser = new MetadataParser();

    /** What the next line is: always another real header field. */
    private static final String NEXT = "Release date: June 1, 1998 [eBook #1342]";

    /** The six fields, and how each one shows up in the metadata. */
    static Stream<Arguments> fields() {
        Function<BookMetadata, Object> title = BookMetadata::title;
        Function<BookMetadata, Object> author = BookMetadata::author;
        Function<BookMetadata, Object> language = BookMetadata::language;
        Function<BookMetadata, Object> releaseDate = BookMetadata::releaseDate;
        Function<BookMetadata, Object> yearSource = BookMetadata::yearSource;
        return Stream.of(
                Arguments.of("Title:", title, "Language: English"),
                Arguments.of("Author:", author, NEXT),
                Arguments.of("Creator:", author, NEXT),
                Arguments.of("Language:", language, "English"),         // a value that WOULD parse
                Arguments.of("Release date:", releaseDate, "Language: English"),
                Arguments.of("Original publication:", yearSource, "1926 [the year must not be taken]"));
    }

    /** The separators that an "empty" field may have before its line break. */
    static Stream<Arguments> emptyFieldCases() {
        return fields().flatMap(f -> Stream.of("", " ", "   ", "\t", " \t ").map(space -> {
            Object[] a = f.get();
            return Arguments.of(a[0], space, a[1], a[2]);
        }));
    }

    @ParameterizedTest(name = "[{index}] \"{0}{1}\" followed by \"{3}\"")
    @MethodSource("emptyFieldCases")
    void anEmptyFieldIsNullAndDoesNotTakeTheNextLine(String field, String space,
                                                     Function<BookMetadata, Object> value, String next) {
        BookMetadata m = parser.parse(ID, field + space + "\n" + next + "\n");

        if (field.equals("Original publication:")) {
            // the year must not come from the next line: there is no Release date either
            assertNull(m.year());
        }
        assertNull(value.apply(m), field + " took the next line");
    }

    @ParameterizedTest(name = "[{index}] {0} with CRLF")
    @MethodSource("fields")
    void anEmptyFieldWithCrlfIsNullToo(String field, Function<BookMetadata, Object> value, String next) {
        assertNull(value.apply(parser.parse(ID, field + "\r\n" + next + "\r\n")));
    }

    @Test
    void anEmptyAuthorFallsBackToCreator() {
        // An empty "Author:" is a missing author, so the Creator rule applies.
        assertEquals("James Grant", parser.parse(ID, "Author:\nCreator: James Grant\n").author());
    }

    @Test
    void anEmptyFieldDoesNotDisturbTheOthers() {
        BookMetadata m = parser.parse(ID, String.join("\n",
                "Title: Pride and Prejudice",
                "Author:",
                "Release date: June 1, 1998 [eBook #1342]",
                "Language:",
                "Credits: Chuck Greif", ""));

        assertEquals("Pride and Prejudice", m.title());
        assertNull(m.author());
        assertEquals("June 1, 1998", m.releaseDate());
        assertEquals(1998, m.year());
        assertNull(m.language());
    }

    @Test
    void anEmptyFieldAtTheEndOfTheHeaderIsNull() {
        assertNull(parser.parse(ID, "Title: Emma\nAuthor:").author());
        assertNull(parser.parse(ID, "Title: Emma\nAuthor:   ").author());
    }

    @Test
    void anEmptyFieldBeforeABlankLineIsNull() {
        // Stage 2's \s* skipped the blank line too and took "Release date: ..." two lines below.
        assertNull(parser.parse(ID, "Author:\n\n" + NEXT + "\n").author());
    }

    @Test
    void aReleaseDateWithOnlyTheEbookNumberIsNull() {
        // Stage 2 returned "[eBook #84]" as the date.
        BookMetadata m = parser.parse(ID, "Release date: [eBook #84]\n");

        assertNull(m.releaseDate());
        assertNull(m.year());
    }

    @Test
    void aLoneCarriageReturnEndsTheLineToo() {
        assertNull(parser.parse(ID, "Author:\r" + NEXT + "\r").author());
        assertEquals("June 1, 1998", parser.parse(ID, "Author:\r" + NEXT + "\r").releaseDate());
    }
}
