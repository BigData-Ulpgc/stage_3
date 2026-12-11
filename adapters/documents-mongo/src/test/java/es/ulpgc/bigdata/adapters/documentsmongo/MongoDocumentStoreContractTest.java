package es.ulpgc.bigdata.adapters.documentsmongo;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.core.application.contract.DocumentStoreContract;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.RawBook;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The contract of the fake against a real MongoDB, plus its size limit; skipped without MONGO_URI. */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class MongoDocumentStoreContractTest extends DocumentStoreContract {

    private static MongoClient client;
    private static MongoDatabase database;

    @BeforeAll
    static void connect() {
        client = MongoClients.create(System.getenv("MONGO_URI"));
        database = client.getDatabase("documents_mongo_test_" + UUID.randomUUID().toString().substring(0, 8));
    }

    @AfterAll
    static void drop() {
        database.drop();
        client.close();
    }

    @Override
    protected DocumentStore newStore() {
        database.getCollection(MongoDocumentStore.COLLECTION).drop();
        return new MongoDocumentStore(database);
    }

    /** Review of #17: over the 16 MB of a document it fails for good instead of being retried. */
    @Test
    void aBookLargerThanADocumentIsInvalid() {
        BookId id = new BookId(18);
        StoredBook huge = StoredBook.of(new RawBook(id, "Title: Huge\n", "x".repeat(17 * 1024 * 1024)), NODE, AT);

        InvalidBookException e = assertThrows(InvalidBookException.class, () -> newStore().save(huge));

        assertEquals(id, e.book());
    }
}
