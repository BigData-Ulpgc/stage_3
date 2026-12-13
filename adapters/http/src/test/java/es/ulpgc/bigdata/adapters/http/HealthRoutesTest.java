package es.ulpgc.bigdata.adapters.http;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import es.ulpgc.bigdata.core.application.search.Readiness;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.cluster.NodeIdentity;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthRoutesTest {

    volatile Readiness readiness = new Readiness(List.of(), 7L, 7L, "sha256:abc", 3,
            Map.of("mongodb", "ok", "hazelcast", "not_used", "index", "ok"));
    Javalin app;

    @BeforeEach
    void start() {
        NodeIdentity self = new NodeIdentity(new NodeId("n1"), "10.0.0.1");
        app = WorkerHttpServer.create(self.id(), WorkerHttpServer.MIN_THREADS, Optional::empty);
        new HealthRoutes(self, List.of("search"), "A", Instant.parse("2026-12-10T10:00:00Z"), () -> readiness)
                .register(app);
        app.start(0);
    }

    @AfterEach
    void stop() {
        app.stop();
    }

    @Test
    void readyIs200WithTheVersion() throws Exception {
        HttpResponse<String> response = get("/health/ready");
        assertEquals(200, response.statusCode());
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
        assertTrue(body.get("ready").getAsBoolean());
        assertEquals(7, body.get("index_version").getAsLong());
        assertEquals("sha256:abc", body.get("snapshot_digest").getAsString());
        assertEquals("n1", response.headers().firstValue("X-Served-By").orElseThrow());
    }

    @Test
    void notReadyIs503WithTheReasonsAndTheSameFields() throws Exception {
        readiness = Readiness.notSearch();
        HttpResponse<String> response = get("/health/ready");
        assertEquals(503, response.statusCode());
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("[\"no search role\"]", body.get("reasons").toString());
        assertTrue(body.get("index_version").isJsonNull());
    }

    @Test
    void liveDoesNotDependOnReadiness() throws Exception {
        readiness = Readiness.notSearch();
        HttpResponse<String> response = get("/health/live");
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"status\":\"up\""), response.body());
    }

    HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + app.port() + path)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
