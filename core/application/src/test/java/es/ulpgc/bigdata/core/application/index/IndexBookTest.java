package es.ulpgc.bigdata.core.application.index;

import es.ulpgc.bigdata.core.application.fake.InMemoryDocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.RawBook;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.DocumentNotReadyException;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.text.Tokenizer;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndexBookTest {

    static final NodeId NODE = new NodeId("node-1");
    static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
    static final BookId BOOK = new BookId(1342);
    static final String HEADER = "Title: Pride and Prejudice\nAuthor: Jane Austen\nLanguage: English\n"
            + "Release date: June 1, 1998 [eBook #1342]\n";
    static final String BODY = "It is a truth universally acknowledged, that a single man in possession "
            + "of a good fortune, must be in want of a wife.";

    private final InMemoryDocumentStore store = new InMemoryDocumentStore();
    private final IndexBook index = new IndexBook(store, Tokenizer.standard());

    /** A book as ingestion leaves it: saved, then marked ready. */
    static void ready(InMemoryDocumentStore store, BookId id, String header, String body) {
        store.save(StoredBook.of(new RawBook(id, header, body), NODE, NOW));
        store.markReady(id);
    }

    @Test
    void theMetadataComeFromTheHeaderAndTheTermsFromTheBody() {
        ready(store, BOOK, HEADER, BODY);

        IndexedBook book = index.prepare(BOOK);

        assertEquals(BOOK, book.id());
        assertEquals("Pride and Prejudice", book.metadata().title());
        assertEquals("Jane Austen", book.metadata().author());
        assertEquals("en", book.metadata().language());
        assertEquals(1998, book.metadata().year());
        assertEquals(YearSource.RELEASE_DATE, book.metadata().yearSource());
        assertEquals(new TreeSet<>(Tokenizer.standard().uniqueTerms(BODY)), book.terms());
        assertTrue(book.terms().containsAll(Set.of("truth", "universally", "fortune", "wife")));
    }

    @Test
    void theHeaderIsNotSearchableAsInStage2() {
        ready(store, BOOK, HEADER, BODY);

        IndexedBook book = index.prepare(BOOK);

        assertFalse(book.terms().contains("pride"), "the title is metadata, not text of the book");
        assertFalse(book.terms().contains("austen"));
    }

    @Test
    void aBookThatIsNotReadyCannotBeIndexed() {
        store.save(StoredBook.of(new RawBook(BOOK, HEADER, BODY), NODE, NOW));       // never marked ready

        assertThrows(DocumentNotReadyException.class, () -> index.prepare(BOOK));
        assertThrows(DocumentNotReadyException.class, () -> index.prepare(new BookId(9)));
    }

    @Test
    void aStoredBookWhoseContentDoesNotMatchItsChecksumIsInvalid() {
        StoredBook honest = StoredBook.of(new RawBook(BOOK, HEADER, BODY), NODE, NOW);
        store.save(new StoredBook(BOOK, HEADER, BODY + " tampered", honest.sha256(), NODE, NOW));
        store.markReady(BOOK);

        InvalidBookException e = assertThrows(InvalidBookException.class, () -> index.prepare(BOOK));
        assertEquals(BOOK, e.book());
    }

    @Test
    void aBookWithoutIndexableTermsIsEmpty() {
        ready(store, BOOK, HEADER, "the a of and to in 1 2 x");

        EmptyBookException e = assertThrows(EmptyBookException.class, () -> index.prepare(BOOK));
        assertEquals(BOOK, e.book());
    }
}
