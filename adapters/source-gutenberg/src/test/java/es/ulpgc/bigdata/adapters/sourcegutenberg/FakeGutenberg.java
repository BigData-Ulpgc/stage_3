package es.ulpgc.bigdata.adapters.sourcegutenberg;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import es.ulpgc.bigdata.core.domain.book.BookId;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/** A local HTTP server with Gutenberg's paths, so no test ever downloads from Project Gutenberg. */
final class FakeGutenberg implements AutoCloseable {

    /** What to answer on one path. A trickling body arrives in pieces over 3 s, after the headers. */
    record Answer(int status, String body, Optional<String> location, long delayMillis, boolean trickling) {

        static Answer of(int status, String body) {
            return new Answer(status, body, Optional.empty(), 0, false);
        }

        static Answer redirectTo(String location) {
            return new Answer(301, "", Optional.of(location), 0, false);
        }

        Answer delayedBy(long millis) {
            return new Answer(status, body, location, millis, trickling);
        }

        Answer trickled() {
            return new Answer(status, body, location, delayMillis, true);
        }
    }

    private static final String ROOT = "/cache/epub";

    private final HttpServer server;
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final Map<String, String> userAgents = new ConcurrentHashMap<>();

    private FakeGutenberg(HttpServer server) {
        this.server = server;
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    static FakeGutenberg start() {
        try {
            return new FakeGutenberg(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + ROOT;
    }

    static String pathOf(BookId id) {
        return ROOT + "/" + id + "/pg" + id + ".txt";
    }

    void serve(BookId id, String text) {
        answer(pathOf(id), Answer.of(200, text));
    }

    void answer(String path, Answer answer) {
        answers.put(path, answer);
    }

    String userAgentOn(String path) {
        return userAgents.get(path);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        userAgents.put(path, String.valueOf(exchange.getRequestHeaders().getFirst("User-Agent")));
        Answer answer = answers.getOrDefault(path, Answer.of(404, "no such book"));
        pause(answer.delayMillis());
        answer.location().ifPresent(location -> exchange.getResponseHeaders().add("Location", location));
        exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
        if (answer.trickling()) {
            trickle(exchange, answer.status(), body);
        } else {
            send(exchange, answer.status(), body);
        }
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /** Headers at once, then the body in ten pieces 300 ms apart: what a slow server does. */
    private static void trickle(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            for (int i = 0; i < 10; i++) {
                out.write(body);
                out.flush();
                pause(300);
            }
        } catch (IOException e) {
            // the client gave up: expected in the timeout tests
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
