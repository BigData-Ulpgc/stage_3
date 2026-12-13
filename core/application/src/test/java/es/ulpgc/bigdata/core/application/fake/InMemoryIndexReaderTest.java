package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** What the fake adds to the contract: a query that started before a swap can still finish. */
class InMemoryIndexReaderTest {

    private static Manifest manifest(long version, int... ids) {
        return Manifest.published(version, java.util.Arrays.stream(ids).mapToObj(BookId::new).toList(), 1,
                new NodeId("node-1"), Instant.EPOCH, Optional.empty());
    }

    private static IndexedBook book(int id) {
        return new IndexedBook(new BookMetadata(new BookId(id), null, null, null, null, null, null), Set.of("t"));
    }

    @Test
    void thePreviousSnapshotStaysReadableUntilTheNextSwap() {
        InMemoryIndexReader reader = new InMemoryIndexReader();
        List<IndexedBook> written = List.of(book(1), book(2));
        reader.serve(manifest(1, 1), written);
        IndexSnapshot v1 = reader.current().orElseThrow();

        reader.serve(manifest(2, 1, 2), written);
        assertEquals(List.of(new BookId(1)), reader.postings(v1, Set.of("t")).get("t"));

        reader.serve(manifest(3, 1, 2), written);
        assertThrows(IndexUnavailableException.class, () -> reader.postings(v1, Set.of("t")));
    }

    @Test
    void aManifestNamingUnwrittenBooksIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new InMemoryIndexReader().serve(manifest(1, 1, 9), List.of(book(1))));
    }
}
