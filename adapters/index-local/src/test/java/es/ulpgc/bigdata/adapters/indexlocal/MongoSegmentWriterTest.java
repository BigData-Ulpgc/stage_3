package es.ulpgc.bigdata.adapters.indexlocal;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Sorts;
import es.ulpgc.bigdata.core.application.contract.IndexWriterContract;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** {@link IndexWriterContract} against a real MongoDB replica set, plus the segment documents. */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class MongoSegmentWriterTest extends IndexWriterContract<MongoSegmentWriter> {

    private MongoClient client;
    private MongoDatabase database;

    @Override
    protected MongoSegmentWriter newWriter() {
        client = MongoClients.create(System.getenv("MONGO_URI"));
        database = client.getDatabase("segments_test_" + UUID.randomUUID().toString().substring(0, 8));
        return new MongoSegmentWriter(database);
    }

    @Override
    protected List<BookId> storedPostings(MongoSegmentWriter writer, String term) {
        List<BookId> ids = new ArrayList<>();
        segments().find(Filters.eq("terms", term)).sort(Sorts.ascending("_id"))
                .forEach(segment -> ids.add(new BookId(segment.getInteger("_id"))));
        return ids;
    }

    private MongoCollection<Document> segments() {
        return database.getCollection(MongoSegmentWriter.SEGMENTS);
    }

    @AfterEach
    void dropDatabase() {
        database.drop();
        client.close();
    }

    @Test
    void aSegmentIsTheBookLineOfTheArtifactPlusItsSortedTerms() {
        writer.add(IndexBatch.of(ArtifactFormatTest.MOBY_DICK));

        Document segment = segments().find().first();
        assertEquals(Document.parse("""
                {"_id": 2701, "title": "Moby Dick", "author": null, "language": "en", "year": null,
                 "year_source": null, "release_date": null, "terms": ["monster", "sea", "whale"]}"""), segment);
        assertEquals(ArtifactFormatTest.MOBY_DICK, MongoSegmentWriter.fromDocument(segment));
    }

    @Test
    void writingABookAgainReplacesItsSegment() {
        writer.add(IndexBatch.of(book(1, "whale", "sea")));
        writer.add(IndexBatch.of(book(1, "whale", "captain")));

        assertEquals(1, segments().countDocuments());
        assertEquals(List.of(), storedPostings(writer, "sea"));
        assertEquals(List.of(new BookId(1)), storedPostings(writer, "captain"));
    }

    @Test
    void segmentsKeepEveryFieldOfTheBook() {
        IndexedBook frankenstein = ArtifactFormatTest.FRANKENSTEIN;
        writer.add(IndexBatch.of(frankenstein));

        assertEquals(frankenstein, MongoSegmentWriter.fromDocument(segments().find().first()));
    }

    @Test
    void withoutMongoDBTheBatchIsToBeRetried() {
        try (MongoClient down = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://localhost:1/?serverSelectionTimeoutMS=300"))
                .build())) {
            MongoSegmentWriter unreachable = new MongoSegmentWriter(down.getDatabase("x"));

            assertThrows(StorageUnavailableException.class, () -> unreachable.add(IndexBatch.of(book(1, "whale"))));
        }
    }
}
