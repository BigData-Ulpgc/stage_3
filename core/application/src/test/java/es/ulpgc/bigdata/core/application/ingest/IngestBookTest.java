package es.ulpgc.bigdata.core.application.ingest;

import es.ulpgc.bigdata.core.application.fake.InMemoryBookSource;
import es.ulpgc.bigdata.core.application.fake.InMemoryDocumentStore;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.ingest.IngestBook.Outcome;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.BookNotFoundException;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import es.ulpgc.bigdata.core.domain.error.SourceUnavailableException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IngestBookTest {

    static final BookId BOOK = new BookId(1342);
    static final BookId NO_MARKERS = new BookId(7);
    static final NodeId NODE = new NodeId("node-1");
    static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
    static final String TEXT = "Title: Pride and Prejudice\nAuthor: Jane Austen\n\n"
            + "*** START OF THE PROJECT GUTENBERG EBOOK 1342 ***\n"
            + "It is a truth universally acknowledged...\n"
            + "*** END OF THE PROJECT GUTENBERG EBOOK 1342 ***\nfooter\n";

    private final InMemoryBookSource source =
            new InMemoryBookSource(Map.of(BOOK, TEXT, NO_MARKERS, "a text without markers"));
    private final InMemoryDocumentStore store = new InMemoryDocumentStore();
    private final IngestBook ingest = new IngestBook(source, store, NODE, new MutableClock(NOW));

    @Test
    void storesTheSplitBookWithItsChecksumAndProvenanceAndMarksItReady() {
        assertEquals(Outcome.DOWNLOADED, ingest.ingest(BOOK));

        StoredBook stored = store.findReady(BOOK).orElseThrow();
        assertEquals("Title: Pride and Prejudice\nAuthor: Jane Austen", stored.header());
        assertEquals("It is a truth universally acknowledged...", stored.body());
        assertTrue(stored.matchesContent());
        assertEquals(NODE, stored.storedBy());
        assertEquals(NOW, stored.storedAt());
    }

    @Test
    void aReadyBookIsNotFetchedAgain() {
        ingest.ingest(BOOK);
        source.breakFor(BOOK);

        assertEquals(Outcome.ALREADY_STORED, ingest.ingest(BOOK));
    }

    @Test
    void aBookWithoutMarkersIsInvalidAndNothingIsStored() {
        InvalidBookException e = assertThrows(InvalidBookException.class, () -> ingest.ingest(NO_MARKERS));

        assertEquals(NO_MARKERS, e.book());
        assertEquals(Optional.empty(), store.findReady(NO_MARKERS));
    }

    @Test
    void theErrorsOfTheSourceReachTheCallerAndNothingIsStored() {
        BookId missing = new BookId(999);
        assertThrows(BookNotFoundException.class, () -> ingest.ingest(missing));

        source.breakFor(BOOK);
        assertThrows(SourceUnavailableException.class, () -> ingest.ingest(BOOK));
        assertEquals(Optional.empty(), store.findReady(BOOK));
    }
}
