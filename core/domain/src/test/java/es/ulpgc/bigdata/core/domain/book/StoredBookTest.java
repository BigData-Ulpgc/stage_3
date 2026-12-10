package es.ulpgc.bigdata.core.domain.book;

import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoredBookTest {

    private static final NodeId NODE = new NodeId("node-1");

    @Test
    void theChecksumCoversHeaderAndBody() {
        StoredBook book = StoredBook.of(new RawBook(new BookId(1), "Title: X\n", "text"), NODE, Instant.EPOCH);

        assertTrue(Digests.isSha256(book.sha256()));
        assertTrue(book.matchesContent());
        assertEquals(new RawBook(new BookId(1), "Title: X\n", "text"), book.raw());
    }

    @Test
    void aChangedContentNoLongerMatches() {
        StoredBook book = StoredBook.of(new RawBook(new BookId(1), "h", "body"), NODE, Instant.EPOCH);
        StoredBook corrupted = new StoredBook(book.id(), book.header(), "bodY", book.sha256(), NODE, Instant.EPOCH);

        assertFalse(corrupted.matchesContent());
    }

    @Test
    void movingTextBetweenHeaderAndBodyChangesTheChecksum() {
        assertNotEquals(StoredBook.contentDigest("ab", "c"), StoredBook.contentDigest("a", "bc"));
    }
}
