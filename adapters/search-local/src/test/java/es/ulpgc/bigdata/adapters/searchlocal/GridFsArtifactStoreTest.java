package es.ulpgc.bigdata.adapters.searchlocal;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.gridfs.GridFSBuckets;
import es.ulpgc.bigdata.core.application.contract.IndexReaderContract;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The whole contract again, downloading from a real MongoDB; skipped without MONGO_URI. */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class GridFsArtifactStoreTest extends IndexReaderContract {

    static MongoClient client;
    static MongoDatabase database;
    @TempDir
    Path dir;

    @BeforeAll
    static void connect() {
        client = MongoClients.create(System.getenv("MONGO_URI"));
        database = client.getDatabase("search_local_test_" + UUID.randomUUID().toString().substring(0, 8));
    }

    @AfterAll
    static void drop() {
        database.drop();
        client.close();
    }

    @Override
    protected IndexReader emptyReader() {
        return new LocalIndexReader(new GridFsArtifactStore(database), dir);
    }

    @Override
    protected IndexReader readerServing(Manifest manifest, List<IndexedBook> written) {
        LocalIndexReader reader = (LocalIndexReader) emptyReader();
        reader.load(manifest.version() == 0 ? manifest : upload(manifest, written));
        return reader;
    }

    Manifest upload(Manifest manifest, List<IndexedBook> written) {
        try {
            byte[] bytes = TestArtifacts.encode(manifest, written);
            ObjectId id = GridFSBuckets.create(database, GridFsArtifactStore.BUCKET)
                    .uploadFromStream("v" + manifest.version(), new ByteArrayInputStream(bytes));
            return TestArtifacts.with(manifest, id.toHexString(), bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void chunksLostInGridFsAreDetected() {
        Manifest manifest = upload(manifest(1, 1), List.of(book(1, "en", "whale")));
        database.getCollection(GridFsArtifactStore.BUCKET + ".chunks")
                .deleteMany(new org.bson.Document("files_id", new ObjectId(manifest.artifact().orElseThrow().location())));
        LocalIndexReader reader = (LocalIndexReader) emptyReader();

        assertThrows(IndexUnavailableException.class, () -> reader.load(manifest));
        assertEquals(java.util.Optional.empty(), reader.current());
    }

    @Test
    void aMissingOrImpossibleFileIsUnavailable() throws Exception {
        for (String location : List.of(new ObjectId().toHexString(), "not-an-id")) {
            Manifest manifest = TestArtifacts.with(manifest(1, 1), location, new byte[]{1});
            assertThrows(IndexUnavailableException.class, () -> ((LocalIndexReader) emptyReader()).load(manifest));
        }
    }
}
