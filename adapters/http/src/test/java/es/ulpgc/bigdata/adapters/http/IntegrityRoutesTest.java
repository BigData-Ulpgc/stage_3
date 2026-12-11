package es.ulpgc.bigdata.adapters.http;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import es.ulpgc.bigdata.core.application.fake.InMemoryDocumentStore;
import es.ulpgc.bigdata.core.application.fake.InMemoryIndexPublisher;
import es.ulpgc.bigdata.core.application.fake.InMemoryWorkCoordinator;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.integrity.CheckIntegrity;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The route on a real server (port 0), over the fakes of core-application-tests. */
class IntegrityRoutesTest {

    private final MutableClock clock = new MutableClock();
    private final InMemoryWorkCoordinator coordinator = new InMemoryWorkCoordinator(clock, Duration.ofSeconds(60), 3);
    private final HttpClient client = HttpClient.newHttpClient();
    private Javalin app;

    @AfterEach
    void stop() {
        app.stop();
    }

    @Test
    void theReportSaysWhatIsLostAndCountsEveryState() throws Exception {
        coordinator.seed(List.of(new BookId(1)));
        start(new InMemoryDocumentStore());

        HttpResponse<String> response = get("/ops/integrity?books=1-3&sample=5");

        assertEquals(200, response.statusCode());
        JsonObject body = json(response);
        assertEquals("BROKEN", body.get("verdict").getAsString());
        assertEquals("{\"PENDING\":1,\"INGESTING\":0,\"DOWNLOADED\":0,\"INDEXING\":0,\"INDEXED\":0,\"PUBLISHED\":0,"
                + "\"FAILED\":0}", body.get("books").toString());
        assertEquals(0, body.get("current_version").getAsLong());
        JsonObject lost = body.getAsJsonArray("problems").get(0).getAsJsonObject();
        assertEquals("LOST", lost.get("kind").getAsString());
        assertEquals(2, lost.get("count").getAsInt());
        assertEquals("[2,3]", lost.get("examples").toString());
    }

    @Test
    void aStoreThatDoesNotAnswerIs503WithTheReport() throws Exception {
        start(new DownDocuments());

        HttpResponse<String> response = get("/ops/integrity");

        assertEquals(503, response.statusCode());
        JsonObject body = json(response);
        assertEquals("UNREACHABLE", body.get("verdict").getAsString());
        assertEquals("document store (MongoDB) unavailable", body.get("unreachable").getAsString());
    }

    @Test
    void wrongParametersAre400WithTheirField() throws Exception {
        start(new InMemoryDocumentStore());

        SearchRoutesTest.assertError(get("/ops/integrity?books=1-x"), 400, "INVALID_PARAMETER", "books");
        SearchRoutesTest.assertError(get("/ops/integrity?sample=-1"), 400, "INVALID_PARAMETER", "sample");
        SearchRoutesTest.assertError(get("/ops/integrity?sample=many"), 400, "INVALID_PARAMETER", "sample");
    }

    private void start(DocumentStore documents) {
        CheckIntegrity integrity = new CheckIntegrity(coordinator, documents, new InMemoryIndexPublisher(clock), clock);
        app = WorkerHttpServer.create(new NodeId("lab-pc07"), WorkerHttpServer.MIN_THREADS, Optional::empty);
        new IntegrityRoutes(() -> integrity).register(app);
        app.start(0);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static final class DownDocuments implements DocumentStore {

        @Override
        public void save(StoredBook book) {
            throw down();
        }

        @Override
        public void markReady(BookId id) {
            throw down();
        }

        @Override
        public Optional<StoredBook> findReady(BookId id) {
            throw down();
        }

        @Override
        public Set<BookId> readyIds() {
            throw down();
        }

        private static StorageUnavailableException down() {
            return new StorageUnavailableException("document store (MongoDB)");
        }
    }
}
