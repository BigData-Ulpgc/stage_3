package es.ulpgc.bigdata.adapters.http;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import es.ulpgc.bigdata.core.application.fake.InMemoryWorkCoordinator;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The route on a real server (port 0), over the fake coordinator of core-application-tests. */
class JobsRoutesTest {

    private final InMemoryWorkCoordinator coordinator =
            new InMemoryWorkCoordinator(new MutableClock(), Duration.ofSeconds(60), 3);
    private final HttpClient client = HttpClient.newHttpClient();
    private Javalin app;

    @AfterEach
    void stop() {
        app.stop();
    }

    @Test
    void newBooksArePendingAndKnownOnesAreLeftAlone() throws Exception {
        start(() -> coordinator);

        HttpResponse<String> first = post("{\"book_ids\": [1342, 84]}");
        HttpResponse<String> again = post("{\"book_ids\": [84, 11]}");

        assertEquals(202, first.statusCode(), first.body());
        assertEquals("{\"requested\":2,\"new\":2}", first.body());
        assertEquals("{\"requested\":2,\"new\":1}", again.body());
        assertEquals(Optional.of(BookState.PENDING), coordinator.state(new BookId(11)));
    }

    @Test
    void progressCountsTheBooksNamedByState() throws Exception {
        start(() -> coordinator);
        post("{\"book_ids\": [10, 11]}");

        HttpResponse<String> response = get("/ops/jobs?books=10-12");

        assertEquals(200, response.statusCode(), response.body());
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals(3, body.get("requested").getAsInt());
        assertEquals("{\"PENDING\":2,\"INGESTING\":0,\"DOWNLOADED\":0,\"INDEXING\":0,\"INDEXED\":0,"
                + "\"PUBLISHED\":0,\"FAILED\":0,\"UNKNOWN\":1}", body.get("books").toString());
        SearchRoutesTest.assertError(get("/ops/jobs"), 400, "INVALID_PARAMETER", "books");
        SearchRoutesTest.assertError(get("/ops/jobs?books=1-x"), 400, "INVALID_PARAMETER", "books");
    }

    @Test
    void aWrongBodyIs400AndSeedsNothing() throws Exception {
        start(() -> coordinator);

        for (String body : new String[] {"", "not json", "[1]", "{}", "{\"book_ids\": 5}", "{\"book_ids\": []}",
                "{\"book_ids\": [0]}", "{\"book_ids\": [1.5]}", "{\"book_ids\": [\"7\"]}",
                "{\"book_ids\": [1000000000]}", "{\"book_ids\": [3, -1]}"}) {
            SearchRoutesTest.assertError(post(body), 400, "INVALID_PARAMETER", "book_ids");
        }
        assertEquals(Optional.empty(), coordinator.state(new BookId(3)));
    }

    @Test
    void aCoordinatorThatDoesNotAnswerIs503() throws Exception {
        start(() -> {
            throw new IllegalStateException("not connected to the hazelcast cluster");
        });

        HttpResponse<String> response = post("{\"book_ids\": [1]}");

        SearchRoutesTest.assertError(response, 503, "COORDINATION_UNAVAILABLE", null);
        JsonObject error = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonObject("error");
        assertTrue(error.get("message").getAsString().contains("not connected"), response.body());
    }

    private void start(Supplier<WorkCoordinator> jobs) {
        app = WorkerHttpServer.create(new NodeId("lab-pc07"), WorkerHttpServer.MIN_THREADS, Optional::empty);
        new JobsRoutes(jobs).register(app);
        app.start(0);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + "/ops/jobs"))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
