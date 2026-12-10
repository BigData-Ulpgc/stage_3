package es.ulpgc.bigdata.adapters.documentsmongo;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** Without a MongoDB to answer, every operation is an outage of the store, not a bug. Needs no server. */
class UnreachableMongoTest {

    private final MongoClient client = MongoClients.create(MongoClientSettings.builder()
            .applyConnectionString(new ConnectionString("mongodb://127.0.0.1:" + closedPort()))
            .applyToClusterSettings(cluster -> cluster.serverSelectionTimeout(300, TimeUnit.MILLISECONDS))
            .build());
    private final MongoDocumentStore store = new MongoDocumentStore(client.getDatabase("nowhere"));

    @AfterEach
    void close() {
        client.close();
    }

    @Test
    void readingIsStorageUnavailable() {
        assertThrows(StorageUnavailableException.class, () -> store.findReady(new BookId(1)));
    }

    @Test
    void markingReadyIsStorageUnavailable() {
        assertThrows(StorageUnavailableException.class, () -> store.markReady(new BookId(1)));
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();                       // free, and nobody listens once closed
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
