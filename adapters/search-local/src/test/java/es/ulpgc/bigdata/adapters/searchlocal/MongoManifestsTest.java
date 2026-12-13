package es.ulpgc.bigdata.adapters.searchlocal;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Documents as plan §7.3 writes them. */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class MongoManifestsTest {

    MongoClient client;
    MongoDatabase database;
    MongoManifests manifests;

    @BeforeEach
    void connect() {
        client = MongoClients.create(System.getenv("MONGO_URI"));
        database = client.getDatabase("manifests_test_" + UUID.randomUUID().toString().substring(0, 8));
        manifests = new MongoManifests(database);
    }

    @AfterEach
    void drop() {
        database.drop();
        client.close();
    }

    @Test
    void nothingPublishedIsTheEmptyVersion() {
        assertSame(Manifest.EMPTY, manifests.get());
    }

    @Test
    void readsTheManifestCurrentPointsToAndFollowsIt() {
        ObjectId file = new ObjectId();
        String sha = "sha256:" + "a".repeat(64);
        publish(1, List.of(2, 1), new Document("file_id", file).append("sha256", sha).append("bytes", 10));
        publish(2, List.of(1, 2, 3), null);
        current(1);

        Manifest v1 = manifests.get();
        assertEquals(1, v1.version());
        assertEquals(List.of(new BookId(1), new BookId(2)), List.copyOf(v1.books()));
        assertEquals(file.toHexString(), v1.artifact().orElseThrow().location());
        assertSame(v1, manifests.get(), "the same version is not read again");

        current(2);
        assertEquals(3, manifests.get().books().size());
    }

    @Test
    void aManifestThatDoesNotMatchItsDigestIsNotServed() {
        publish(1, List.of(1), null);
        database.getCollection("index_manifests").updateOne(new Document("_id", 1L),
                new Document("$set", new Document("books", List.of(1, 2))));
        current(1);
        assertThrows(IndexUnavailableException.class, manifests::get);
    }

    @Test
    void aMissingOrMalformedManifestIsNotServed() {
        current(7);
        assertThrows(IndexUnavailableException.class, manifests::get);
        database.getCollection("index_manifests").insertOne(new Document("_id", 7L).append("books", "x"));
        assertThrows(IndexUnavailableException.class, manifests::get);
    }

    @Test
    void mongoNotAnsweringIsAnOutage() {
        try (MongoClient nowhere = MongoClients.create("mongodb://localhost:1/?serverSelectionTimeoutMS=200")) {
            MongoManifests broken = new MongoManifests(nowhere.getDatabase("x"));
            assertThrows(StorageUnavailableException.class, broken::get);
        }
    }

    void publish(long version, List<Integer> books, Document artifact) {
        Document manifest = new Document("_id", version).append("books", books)
                .append("books_digest", Manifest.digestOf(books.stream().map(BookId::new).toList()))
                .append("token", 3L).append("published_by", "n1").append("published_at", Date.from(Instant.now()));
        if (artifact != null) {
            manifest.append("artifact", artifact);
        }
        database.getCollection("index_manifests").insertOne(manifest);
    }

    void current(long version) {
        database.getCollection("index_meta").replaceOne(new Document("_id", "CURRENT"),
                new Document("_id", "CURRENT").append("version", version).append("token", 3L),
                new com.mongodb.client.model.ReplaceOptions().upsert(true));
    }
}
