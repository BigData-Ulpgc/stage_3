package es.ulpgc.bigdata.adapters.http;

import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The request log line, the search evidence of the node-by-task matrix (CF-06). slf4j-simple
 * writes to System.err, which the test reads.
 */
class RequestLogTest {

    static final NodeId NODE = new NodeId("lab-pc07");

    final HttpClient client = HttpClient.newHttpClient();
    final ByteArrayOutputStream log = new ByteArrayOutputStream();
    PrintStream stderr;
    Javalin app;

    @BeforeEach
    void start() {
        stderr = System.err;
        System.setErr(new PrintStream(log, true, StandardCharsets.UTF_8));
        app = serve(true);
    }

    static Javalin serve(boolean logRequests) {
        Javalin server = WorkerHttpServer.create(NODE, WorkerHttpServer.MIN_THREADS, Optional::empty, logRequests);
        server.get("/search", ctx -> ctx.result("ok"));
        server.get("/health/ready", ctx -> ctx.result("ready"));
        return server.start(0);
    }

    @AfterEach
    void stop() {
        app.stop();
        System.setErr(stderr);
    }

    @Test
    void aSearchLeavesOneLineWithItsRequestIdAndTheNodeThatAnsweredIt() throws Exception {
        get("/search?q=river", "run-A-000042");

        String line = onlyLineWith("request id=run-A-000042");
        assertTrue(line.contains(" node=lab-pc07 method=GET path=/search status=200 version=- ms="), line);
        assertFalse(line.contains("river"), "the query text is not logged: " + line);
    }

    @Test
    void anErrorIsLoggedWithItsStatus() throws Exception {
        get("/nowhere", "req-404");

        assertTrue(onlyLineWith("request id=req-404").contains(" path=/nowhere status=404 "), log.toString());
    }

    @Test
    void theHealthChecksAreNotLogged() throws Exception {
        get("/health/ready", "probe-1");

        assertFalse(log.toString(StandardCharsets.UTF_8).contains("probe-1"), log.toString());
    }

    @Test
    void turnedOffNoRequestIsLogged() throws Exception {
        app.stop();
        app = serve(false);

        get("/search?q=river", "quiet-1");

        assertFalse(log.toString(StandardCharsets.UTF_8).contains("quiet-1"), log.toString());
    }

    void get(String path, String requestId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path))
                .header(WorkerHttpServer.REQUEST_ID, requestId).build();
        client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    String onlyLineWith(String text) {
        var lines = log.toString(StandardCharsets.UTF_8).lines().filter(line -> line.contains(text)).toList();
        assertEquals(1, lines.size(), log.toString(StandardCharsets.UTF_8));
        return lines.get(0);
    }
}
