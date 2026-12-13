package es.ulpgc.bigdata.core.application.contract;

import es.ulpgc.bigdata.core.application.port.IndexWriter;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract of {@link IndexWriter}. A writer cannot be read through its own port, so the adapter's
 * test says how to read back what it stored ({@link #storedPostings}).
 */
public abstract class IndexWriterContract<W extends IndexWriter> {

    protected W writer;

    /** An empty index. */
    protected abstract W newWriter();

    /** The ids of the books stored with {@code term}, sorted, whether published or not. */
    protected abstract List<BookId> storedPostings(W writer, String term);

    protected static IndexedBook book(int id, String... terms) {
        BookMetadata metadata = new BookMetadata(new BookId(id), "Book " + id, "Author " + id, "en", 1900,
                YearSource.ORIGINAL_PUBLICATION, "January 1, 2000");
        return new IndexedBook(metadata, Set.of(terms));
    }

    private static List<BookId> ids(int... ids) {
        return java.util.Arrays.stream(ids).mapToObj(BookId::new).toList();
    }

    @BeforeEach
    void createWriter() {
        writer = newWriter();
    }

    @Test
    void writtenBooksAreInThePostingsOfTheirTerms() {
        writer.add(IndexBatch.of(book(2, "whale", "sea"), book(1, "whale", "captain")));

        assertEquals(ids(1, 2), storedPostings(writer, "whale"));
        assertEquals(ids(2), storedPostings(writer, "sea"));
        assertEquals(ids(1), storedPostings(writer, "captain"));
        assertEquals(List.of(), storedPostings(writer, "unknown"));
    }

    @Test
    void writingTheSameBatchTwiceDuplicatesNothing() {
        IndexBatch batch = IndexBatch.of(book(1, "whale"), book(2, "whale"));
        writer.add(batch);
        writer.add(batch);

        assertEquals(ids(1, 2), storedPostings(writer, "whale"));
    }

    @Test
    void batchesFromDifferentIndexersAddUp() {
        writer.add(IndexBatch.of(book(3, "whale")));
        writer.add(IndexBatch.of(book(1, "whale"), book(2, "sea")));

        assertEquals(ids(1, 3), storedPostings(writer, "whale"));
        assertEquals(ids(2), storedPostings(writer, "sea"));
    }

    @Test
    void anEmptyBatchChangesNothing() {
        writer.add(IndexBatch.of(book(1, "whale")));
        writer.add(new IndexBatch(List.of()));

        assertEquals(ids(1), storedPostings(writer, "whale"));
    }
}
