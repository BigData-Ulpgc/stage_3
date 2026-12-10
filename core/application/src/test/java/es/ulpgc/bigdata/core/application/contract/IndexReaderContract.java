package es.ulpgc.bigdata.core.application.contract;

import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Contract of {@link IndexReader}. The test does not know how each design loads a version, so the
 * adapter's test builds a reader serving a given manifest ({@link #readerServing}).
 */
public abstract class IndexReaderContract {

    protected static final NodeId PUBLISHER = new NodeId("node-1");

    /** A reader that has not loaded any version. */
    protected abstract IndexReader emptyReader();

    /**
     * A reader serving {@code manifest}, after these books were written. Books written but not
     * in the manifest must stay invisible.
     */
    protected abstract IndexReader readerServing(Manifest manifest, List<IndexedBook> written);

    protected static IndexedBook book(int id, String language, String... terms) {
        BookMetadata metadata = new BookMetadata(new BookId(id), "Book " + id, "Author " + id, language,
                1800 + id, YearSource.ORIGINAL_PUBLICATION, null);
        return new IndexedBook(metadata, Set.of(terms));
    }

    protected static Manifest manifest(long version, int... ids) {
        return Manifest.published(version, ids(ids), 1, PUBLISHER, Instant.parse("2026-12-10T10:00:00Z"),
                Optional.empty());
    }

    private static List<BookId> ids(int... ids) {
        return Arrays.stream(ids).mapToObj(BookId::new).toList();
    }

    private static final List<IndexedBook> WRITTEN = List.of(
            book(3, "en", "whale", "sea"),
            book(1, "en", "whale", "captain"),
            book(2, "es", "ballena", "mar"),
            book(4, "en", "whale"));      // written, not yet published

    @Test
    void beforeLoadingAnythingThereIsNoSnapshot() {
        assertEquals(Optional.empty(), emptyReader().current());
    }

    @Test
    void theSnapshotIsTheManifestsVersionAndDigest() {
        Manifest manifest = manifest(7, 1, 2, 3);

        IndexSnapshot snapshot = readerServing(manifest, WRITTEN).current().orElseThrow();

        assertEquals(new IndexSnapshot(7, manifest.booksDigest(), 3), snapshot);
    }

    @Test
    void postingsAreSortedAndOnlyFromTheManifest() {
        IndexReader reader = readerServing(manifest(7, 1, 2, 3), WRITTEN);
        IndexSnapshot snapshot = reader.current().orElseThrow();

        Map<String, List<BookId>> postings = reader.postings(snapshot, Set.of("whale", "mar", "nothing"));

        assertEquals(Map.of("whale", ids(1, 3), "mar", ids(2), "nothing", List.of()), postings);
    }

    @Test
    void theBooksAreThoseOfTheManifestWithTheirMetadata() {
        IndexReader reader = readerServing(manifest(7, 1, 2, 3), WRITTEN);

        Map<BookId, BookMetadata> books = reader.books(reader.current().orElseThrow());

        assertEquals(Set.copyOf(ids(1, 2, 3)), books.keySet());
        assertEquals("es", books.get(new BookId(2)).language());
        assertEquals(WRITTEN.stream().filter(b -> b.id().value() <= 3)
                .collect(Collectors.toMap(IndexedBook::id, IndexedBook::metadata)), books);
    }

    @Test
    void theEmptyVersionHasNoBooks() {
        IndexReader reader = readerServing(Manifest.EMPTY, WRITTEN);
        IndexSnapshot snapshot = reader.current().orElseThrow();

        assertEquals(0, snapshot.version());
        assertEquals(Map.of("whale", List.of()), reader.postings(snapshot, Set.of("whale")));
        assertEquals(Map.of(), reader.books(snapshot));
    }

    @Test
    void aVersionThatIsNotLoadedIsUnavailable() {
        IndexReader reader = readerServing(manifest(7, 1, 2, 3), WRITTEN);
        IndexSnapshot other = new IndexSnapshot(99, Manifest.digestOf(ids(1)), 1);

        assertThrows(IndexUnavailableException.class, () -> reader.postings(other, Set.of("whale")));
        assertThrows(IndexUnavailableException.class, () -> reader.books(other));
    }
}
