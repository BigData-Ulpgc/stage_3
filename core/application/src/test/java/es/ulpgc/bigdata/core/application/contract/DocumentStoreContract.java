package es.ulpgc.bigdata.core.application.contract;

import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.RawBook;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.DocumentNotReadyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Contract of {@link DocumentStore}. */
public abstract class DocumentStoreContract {

    protected static final NodeId NODE = new NodeId("node-1");
    /** Millisecond precision: what MongoDB keeps of an Instant. */
    protected static final Instant AT = Instant.parse("2026-12-10T10:00:00.123Z");

    protected static StoredBook book(int id, String body) {
        return StoredBook.of(new RawBook(new BookId(id), "Title: Book " + id + "\n", body), NODE, AT);
    }

    private DocumentStore store;

    /** An empty store. */
    protected abstract DocumentStore newStore();

    @BeforeEach
    void createStore() {
        store = newStore();
    }

    @Test
    void readyIdsListsOnlyTheReadyBooks() {
        assertEquals(Set.of(), store.readyIds());
        store.save(book(21, "ready"));
        store.save(book(22, "saved only"));
        store.markReady(new BookId(21));

        assertEquals(Set.of(new BookId(21)), store.readyIds());
    }

    @Test
    void aSavedBookIsNotVisibleUntilReady() {
        StoredBook book = book(11, "Alice was beginning to get very tired");
        store.save(book);

        assertEquals(Optional.empty(), store.findReady(book.id()));

        store.markReady(book.id());
        assertEquals(Optional.of(book), store.findReady(book.id()));
    }

    @Test
    void theChecksumAndTheProvenanceSurviveTheStore() {
        StoredBook book = book(12, "body ñ ü € 字");
        store.save(book);
        store.markReady(book.id());

        StoredBook read = store.findReady(book.id()).orElseThrow();
        assertTrue(read.matchesContent());
        assertEquals(book.sha256(), read.sha256());
        assertEquals(NODE, read.storedBy());
        assertEquals(AT.truncatedTo(ChronoUnit.MILLIS), read.storedAt());
    }

    @Test
    void savingAndMarkingTwiceIsHarmless() {
        StoredBook book = book(13, "text");
        store.save(book);
        store.save(book);
        store.markReady(book.id());
        store.markReady(book.id());

        assertEquals(Optional.of(book), store.findReady(book.id()));
    }

    @Test
    void aReadyBookIsImmutable() {
        StoredBook first = book(14, "first");
        store.save(first);
        store.markReady(first.id());

        store.save(book(14, "second"));

        assertEquals(Optional.of(first), store.findReady(first.id()));
    }

    @Test
    void aBookSavedAgainBeforeReadyKeepsTheLastContent() {
        store.save(book(15, "interrupted download"));
        StoredBook retry = book(15, "complete download");
        store.save(retry);
        store.markReady(retry.id());

        assertEquals(Optional.of(retry), store.findReady(retry.id()));
    }

    @Test
    void markingAnUnknownBookReadyFails() {
        assertThrows(DocumentNotReadyException.class, () -> store.markReady(new BookId(16)));
    }

    @Test
    void anUnknownBookIsNotFound() {
        assertEquals(Optional.empty(), store.findReady(new BookId(17)));
    }
}
