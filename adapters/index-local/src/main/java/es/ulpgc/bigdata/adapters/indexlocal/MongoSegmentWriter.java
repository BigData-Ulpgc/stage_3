package es.ulpgc.bigdata.adapters.indexlocal;

import com.mongodb.MongoException;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOneModel;
import com.mongodb.client.model.ReplaceOptions;
import es.ulpgc.bigdata.core.application.port.IndexWriter;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.bson.Document;

import java.util.List;
import java.util.Objects;

/**
 * Design A's {@link IndexWriter} (DR-08): the segment of each written book, one document per book
 * in {@value #SEGMENTS}, from which the publisher builds the next version
 * ({@link GridFsVersionArtifacts}).
 *
 * <p>The segments are in MongoDB, not on the indexer's disk, because the indexer and the holder of
 * the PUBLISHER lease are usually different workers, and a book marked INDEXED must survive its
 * indexer: once {@link #add} returns, a majority of the replica set has the segment.
 *
 * <p>A segment is {@code {_id: book id, title, author, language, year, year_source, release_date,
 * terms: [sorted]}}: the book line of the artifact plus its terms. Writing replaces the whole
 * document, so writing a batch again leaves the same documents (idempotent).
 */
public final class MongoSegmentWriter implements IndexWriter {

    public static final String SEGMENTS = "index_segments";

    private static final ReplaceOptions UPSERT = new ReplaceOptions().upsert(true);

    private final MongoCollection<Document> segments;

    public MongoSegmentWriter(MongoDatabase database) {
        Objects.requireNonNull(database, "database");
        this.segments = database.getCollection(SEGMENTS).withWriteConcern(WriteConcern.MAJORITY);
    }

    @Override
    public void add(IndexBatch batch) {
        if (batch.isEmpty()) {
            return;
        }
        List<ReplaceOneModel<Document>> writes = batch.books().stream()
                .map(book -> new ReplaceOneModel<>(Filters.eq("_id", book.id().value()), toDocument(book), UPSERT))
                .toList();
        try {
            segments.bulkWrite(writes, new BulkWriteOptions().ordered(false));
        } catch (MongoException e) {
            // Some segments may be written: the batch is retried whole, and rewriting one is harmless.
            throw new StorageUnavailableException("MongoDB", e);
        }
    }

    static Document toDocument(IndexedBook book) {
        BookMetadata m = book.metadata();
        return new Document("_id", m.id().value())
                .append("title", m.title())
                .append("author", m.author())
                .append("language", m.language())
                .append("year", m.year())
                .append("year_source", m.yearSource() == null ? null : m.yearSource().key())
                .append("release_date", m.releaseDate())
                .append("terms", List.copyOf(book.terms()));
    }

    static IndexedBook fromDocument(Document segment) {
        String yearSource = segment.getString("year_source");
        BookMetadata metadata = new BookMetadata(new BookId(segment.getInteger("_id")), segment.getString("title"),
                segment.getString("author"), segment.getString("language"), segment.getInteger("year"),
                yearSource == null ? null : YearSource.fromKey(yearSource), segment.getString("release_date"));
        return new IndexedBook(metadata, new java.util.HashSet<>(segment.getList("terms", String.class)));
    }
}
