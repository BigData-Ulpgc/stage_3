package es.ulpgc.bigdata.core.domain.index;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ManifestTest {

    private static final NodeId NODE = new NodeId("node-1");

    private static List<BookId> ids(int... ids) {
        return java.util.Arrays.stream(ids).mapToObj(BookId::new).toList();
    }

    @Test
    void theDigestDependsOnTheSetNotTheOrder() {
        assertEquals(Manifest.digestOf(ids(3, 1, 2)), Manifest.digestOf(ids(1, 2, 3, 3)));
        assertNotEquals(Manifest.digestOf(ids(1, 2)), Manifest.digestOf(ids(1, 2, 3)));
        assertNotEquals(Manifest.digestOf(ids(1, 23)), Manifest.digestOf(ids(12, 3)));
    }

    @Test
    void aPublishedManifestCarriesItsDigest() {
        Manifest m = Manifest.published(4, ids(2, 1), 7, NODE, Instant.EPOCH, Optional.empty());

        assertEquals(new TreeSet<>(ids(1, 2)), m.books());
        assertEquals(Manifest.digestOf(ids(1, 2)), m.booksDigest());
        assertEquals(IndexSnapshot.of(m), new IndexSnapshot(4, m.booksDigest(), 2));
    }

    @Test
    void aWrongDigestIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Manifest(1, new TreeSet<>(ids(1)),
                Manifest.digestOf(ids(2)), 1, NODE, Instant.EPOCH, Optional.empty()));
    }

    @Test
    void aPublishedVersionNeedsItsPublisherAndToken() {
        assertThrows(IllegalArgumentException.class,
                () -> Manifest.published(1, ids(1), 0, NODE, Instant.EPOCH, Optional.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> Manifest.published(1, ids(1), 1, null, Instant.EPOCH, Optional.empty()));
    }

    @Test
    void theBooksCannotBeChanged() {
        Manifest m = Manifest.published(1, ids(1), 1, NODE, Instant.EPOCH, Optional.empty());

        assertThrows(UnsupportedOperationException.class, () -> m.books().add(new BookId(2)));
    }

    @Test
    void theEmptyVersionIsZeroWithNoBooks() {
        assertEquals(0, Manifest.EMPTY.version());
        assertEquals(Manifest.digestOf(List.of()), Manifest.EMPTY.booksDigest());
        assertEquals(0, Manifest.EMPTY.books().size());
    }
}
