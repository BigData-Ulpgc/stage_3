package es.ulpgc.bigdata.adapters.indexlocal;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.gridfs.GridFSBucket;
import com.mongodb.client.gridfs.GridFSBuckets;
import com.mongodb.client.gridfs.model.GridFSFile;
import com.mongodb.client.model.Filters;
import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The artifacts design A uploads, against a real MongoDB replica set. */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class GridFsVersionArtifactsTest {

    private MongoClient client;
    private MongoDatabase database;
    private MongoSegmentWriter writer;
    private GridFsVersionArtifacts artifacts;

    @BeforeEach
    void connect() {
        client = MongoClients.create(System.getenv("MONGO_URI"));
        database = client.getDatabase("artifacts_test_" + UUID.randomUUID().toString().substring(0, 8));
        writer = new MongoSegmentWriter(database);
        artifacts = new GridFsVersionArtifacts(database);
    }

    @AfterEach
    void drop() {
        database.drop();
        client.close();
    }

    private GridFSBucket bucket() {
        return GridFSBuckets.create(database, GridFsVersionArtifacts.BUCKET);
    }

    private byte[] download(IndexArtifact artifact) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bucket().downloadToStream(new ObjectId(artifact.location()), out);
        return out.toByteArray();
    }

    private List<Long> storedVersions() {
        List<Long> versions = new ArrayList<>();
        for (GridFSFile file : bucket().find().sort(new org.bson.Document("metadata.version", 1))) {
            versions.add(file.getMetadata().getLong("version"));
        }
        return versions;
    }

    private static SortedSet<BookId> ids(int... ids) {
        return Arrays.stream(ids).mapToObj(BookId::new).collect(Collectors.toCollection(TreeSet::new));
    }

    private static IndexedBook book(int id, String... terms) {
        return new IndexedBook(new BookMetadata(new BookId(id), "Book " + id, null, "en", 1900,
                YearSource.ORIGINAL_PUBLICATION, null), Set.of(terms));
    }

    @Test
    void theArtifactIsTheDocumentedFormatOfTheBooksOfTheVersion() throws Exception {
        writer.add(IndexBatch.of(ArtifactFormatTest.FRANKENSTEIN, ArtifactFormatTest.MOBY_DICK));

        IndexArtifact artifact = artifacts.store(42, ids(84, 2701)).orElseThrow();

        assertEquals(ArtifactFormatTest.DOCUMENTED_EXAMPLE, ArtifactFormatTest.gunzip(download(artifact)));
    }

    @Test
    void itsSha256AndSizeAreThoseOfTheFileAsStored() {
        writer.add(IndexBatch.of(book(1, "whale")));

        IndexArtifact artifact = artifacts.store(1, ids(1)).orElseThrow();
        byte[] stored = download(artifact);

        assertEquals(Digests.sha256(stored), artifact.sha256());
        assertEquals(stored.length, artifact.bytes());
        assertTrue(ObjectId.isValid(artifact.location()), "the location is the GridFS file id");
    }

    @Test
    void booksWrittenButNotInTheVersionAreLeftOut() throws Exception {
        writer.add(IndexBatch.of(book(1, "whale"), book(2, "whale", "sea"), book(3, "sea")));

        String text = ArtifactFormatTest.gunzip(download(artifacts.store(1, ids(1, 3)).orElseThrow()));

        assertEquals("""
                {"format": 1, "version": 1, "books": 2, "terms": 2}
                {"id": 1, "title": "Book 1", "author": null, "language": "en", "year": 1900, "year_source": "original_publication", "release_date": null}
                {"id": 3, "title": "Book 3", "author": null, "language": "en", "year": 1900, "year_source": "original_publication", "release_date": null}
                sea\t3
                whale\t1
                """, text);
    }

    @Test
    void eachVersionHoldsAllItsBooksNotOnlyTheNewOnes() throws Exception {
        writer.add(IndexBatch.of(book(1, "whale")));
        artifacts.store(1, ids(1));
        writer.add(IndexBatch.of(book(2, "whale")));

        String text = ArtifactFormatTest.gunzip(download(artifacts.store(2, ids(1, 2)).orElseThrow()));

        assertTrue(text.endsWith("whale\t1 2\n"), text);
    }

    @Test
    void aLaterVersionOnlyReadsTheSegmentsOfItsNewBooks() {
        writer.add(IndexBatch.of(book(1, "whale")));
        artifacts.store(1, ids(1));
        // If version 2 read book 1 again, it would not find it.
        database.getCollection(MongoSegmentWriter.SEGMENTS).deleteOne(Filters.eq("_id", 1));
        writer.add(IndexBatch.of(book(2, "sea")));

        artifacts.store(2, ids(1, 2));

        GridFsVersionArtifacts newHolder = new GridFsVersionArtifacts(database);
        assertThrows(IllegalStateException.class, () -> newHolder.store(3, ids(1, 2)),
                "a new holder reads every segment");
    }

    @Test
    void aBookThatLeftTheVersionIsNotInItsArtifact() throws Exception {
        writer.add(IndexBatch.of(book(1, "whale"), book(2, "sea")));
        artifacts.store(1, ids(1, 2));

        String text = ArtifactFormatTest.gunzip(download(artifacts.store(2, ids(1)).orElseThrow()));

        assertTrue(text.startsWith("{\"format\": 1, \"version\": 2, \"books\": 1, \"terms\": 1}\n"), text);
    }

    @Test
    void aBookOfTheVersionWithoutASegmentStopsThePublication() {
        writer.add(IndexBatch.of(book(1, "whale")));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> artifacts.store(1, ids(1, 2)));

        assertTrue(e.getMessage().contains("[2]"), e.getMessage());
        assertEquals(List.of(), storedVersions(), "nothing is uploaded");
    }

    @Test
    void onlyTheArtifactsOfTheLastVersionsAreKept() {
        writer.add(IndexBatch.of(book(1, "whale")));
        for (long version = 1; version <= 8; version++) {
            artifacts.store(version, ids(1));
        }
        artifacts.store(8, ids(1));                   // the same number again: lost a race, uploaded anyway

        assertEquals(List.of(3L, 4L, 5L, 6L, 7L, 8L, 8L), storedVersions());
    }

    @Test
    void withoutMongoDBNothingIsPublished() {
        try (MongoClient down = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://localhost:1/?serverSelectionTimeoutMS=300"))
                .build())) {
            GridFsVersionArtifacts unreachable = new GridFsVersionArtifacts(down.getDatabase("x"));

            assertThrows(StorageUnavailableException.class, () -> unreachable.store(1, ids(1)));
        }
    }
}
