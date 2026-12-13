package es.ulpgc.bigdata.core.domain.book;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Stage 2's BookSplitterTest, migrated with the splitter. */
class BookSplitterTest {

    /** The Stage 1 repository next to stage_3, as in Stage 2. */
    private static final Path SAMPLE = Path.of("../../../stage_1/sample_dataset");
    private static final BookId ID = new BookId(10);

    @Test
    void splitsHeaderAndBodyAndDropsTheFooter() {
        String raw = """
                Title: Red Boat
                Author: Jane Doe

                *** START OF THE PROJECT GUTENBERG EBOOK RED BOAT ***

                red boat sails

                *** END OF THE PROJECT GUTENBERG EBOOK RED BOAT ***

                This is the footer, licensing info, etc.
                """;
        RawBook book = BookSplitter.split(ID, raw).orElseThrow();
        assertEquals(ID, book.id());
        assertEquals("Title: Red Boat\nAuthor: Jane Doe", book.header());
        assertEquals("red boat sails", book.body());
    }

    @Test
    void acceptsThisAsWellAsThe() {
        String raw = "Header\n*** START OF THIS PROJECT GUTENBERG EBOOK X ***\nbody\n"
                + "*** END OF THIS PROJECT GUTENBERG EBOOK X ***\n";
        assertEquals("body", BookSplitter.split(ID, raw).orElseThrow().body());
    }

    @Test
    void withoutAStartOrAnEndMarkerItIsEmpty() {
        assertTrue(BookSplitter.split(ID, "Header\nbody\n*** END OF THE PROJECT GUTENBERG EBOOK X ***\n").isEmpty());
        assertTrue(BookSplitter.split(ID, "Header\n*** START OF THE PROJECT GUTENBERG EBOOK X ***\nbody\n").isEmpty());
        assertTrue(BookSplitter.split(ID, "").isEmpty());
    }

    @Test
    void anEndMarkerBeforeTheStartDoesNotCount() {
        String raw = "*** END OF THE PROJECT GUTENBERG EBOOK X ***\n*** START OF THE PROJECT GUTENBERG EBOOK X ***\nbody\n";
        assertTrue(BookSplitter.split(ID, raw).isEmpty());
    }

    @Test
    void anEndMarkerOnTheStartLineIsEmptyNotAnException() {
        String raw = "H\n*** START OF THE PROJECT GUTENBERG EBOOK X *** *** END OF THE PROJECT GUTENBERG EBOOK X ***\n";
        assertTrue(BookSplitter.split(ID, raw).isEmpty());
    }

    @Test
    void normalizesCrlf() {
        String raw = "Header\r\n\r\n*** START OF THE PROJECT GUTENBERG EBOOK X ***\r\n\r\n"
                + "red\r\nboat\r\n\r\n*** END OF THE PROJECT GUTENBERG EBOOK X ***\r\n";
        RawBook book = BookSplitter.split(ID, raw).orElseThrow();
        assertEquals("red\nboat", book.body());
        assertFalse(book.header().contains("\r"));
    }

    /**
     * The 15 real books of stage_1/sample_dataset: raw/pg&lt;id&gt;.txt split here gives exactly
     * book/&lt;id&gt;/header.txt and body.txt. Skipped if stage_1 is not next to stage_3.
     */
    @Test
    void theRealSampleBooksSplitExactlyAsInStage1() throws IOException {
        assumeTrue(Files.isDirectory(SAMPLE.resolve("raw")), "stage_1/sample_dataset not found next to stage_3");
        List<Path> raws;
        try (Stream<Path> files = Files.list(SAMPLE.resolve("raw"))) {
            raws = files.filter(p -> p.getFileName().toString().matches("pg\\d+\\.txt")).sorted().toList();
        }
        assertEquals(15, raws.size());
        for (Path raw : raws) {
            BookId id = new BookId(Integer.parseInt(raw.getFileName().toString().replaceAll("\\D", "")));
            RawBook book = BookSplitter.split(id, Files.readString(raw, StandardCharsets.UTF_8)).orElseThrow();
            Path expected = SAMPLE.resolve("book").resolve(id.toString());
            assertEquals(Files.readString(expected.resolve("header.txt"), StandardCharsets.UTF_8), book.header(),
                    "header of " + id);
            assertEquals(Files.readString(expected.resolve("body.txt"), StandardCharsets.UTF_8), book.body(),
                    "body of " + id);
        }
    }
}
