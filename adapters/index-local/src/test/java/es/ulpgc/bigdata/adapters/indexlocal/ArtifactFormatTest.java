package es.ulpgc.bigdata.adapters.indexlocal;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The artifact is byte for byte the format of docs/index-formats.md. */
class ArtifactFormatTest {

    static final IndexedBook FRANKENSTEIN = new IndexedBook(new BookMetadata(new BookId(84), "Frankenstein",
            "Mary Shelley", "en", 1993, YearSource.RELEASE_DATE, "October 1, 1993"), Set.of("monster"));
    static final IndexedBook MOBY_DICK = new IndexedBook(new BookMetadata(new BookId(2701), "Moby Dick",
            null, "en", null, null, null), Set.of("whale", "sea", "monster"));

    /** The example of docs/index-formats.md, as it is written there. */
    static final String DOCUMENTED_EXAMPLE = """
            {"format": 1, "version": 42, "books": 2, "terms": 3}
            {"id": 84, "title": "Frankenstein", "author": "Mary Shelley", "language": "en", "year": 1993, "year_source": "release_date", "release_date": "October 1, 1993"}
            {"id": 2701, "title": "Moby Dick", "author": null, "language": "en", "year": null, "year_source": null, "release_date": null}
            monster\t84 2701
            sea\t2701
            whale\t2701
            """;

    static String gunzip(byte[] artifact) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(artifact))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void theDocumentedExampleIsWhatItWrites() throws IOException {
        assertEquals(DOCUMENTED_EXAMPLE, gunzip(ArtifactFormat.encode(42, List.of(MOBY_DICK, FRANKENSTEIN))));
    }

    @Test
    void theSameBooksGiveTheSameBytesInAnyOrder() {
        assertArrayEquals(ArtifactFormat.encode(7, List.of(FRANKENSTEIN, MOBY_DICK)),
                ArtifactFormat.encode(7, List.of(MOBY_DICK, FRANKENSTEIN)));
    }

    @Test
    void aVersionWithoutBooksHasOnlyItsHeader() throws IOException {
        assertEquals("{\"format\": 1, \"version\": 3, \"books\": 0, \"terms\": 0}\n",
                gunzip(ArtifactFormat.encode(3, List.of())));
    }

    @Test
    void textThatNeedsEscapingStaysOnOneLine() throws IOException {
        IndexedBook odd = new IndexedBook(new BookMetadata(new BookId(5), "Line one\nline \"two\"\tend",
                "Émile Zola", "fr", null, null, null), Set.of("ñandú"));

        String[] lines = gunzip(ArtifactFormat.encode(1, List.of(odd))).split("\n");

        assertEquals(3, lines.length);
        assertEquals("{\"id\": 5, \"title\": \"Line one\\nline \\\"two\\\"\\tend\", \"author\": \"Émile Zola\", "
                + "\"language\": \"fr\", \"year\": null, \"year_source\": null, \"release_date\": null}", lines[1]);
        assertEquals("ñandú\t5", lines[2]);
    }

    @Test
    void aTermThatWouldBreakTheFileIsRejected() {
        IndexedBook broken = new IndexedBook(FRANKENSTEIN.metadata(), Set.of("bad\tterm"));

        assertThrows(IllegalArgumentException.class, () -> ArtifactFormat.encode(1, List.of(broken)));
    }
}
