package es.ulpgc.bigdata.adapters.http;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import es.ulpgc.bigdata.core.application.fake.InMemoryIndexReader;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.application.search.QueryTokenizer;
import es.ulpgc.bigdata.core.application.search.SearchBooks;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The routes on a real server (port 0), over the in-memory reader of core-application-tests. */
class SearchRoutesTest {

    static final QueryTokenizer TOKENIZER = text -> Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
            .filter(t -> t.length() >= 2 && !Set.of("the", "and").contains(t))
            .collect(Collectors.toSet());

    static final NodeId NODE = new NodeId("lab-pc07");
    final HttpClient client = HttpClient.newHttpClient();
    Javalin app;

    @AfterEach
    void stop() {
        if (app != null) {
            app.stop();
        }
    }

    // ---------------------------------------------------------------- 200

    @Test
    void searchAnswersFromOneSnapshotWithItsVersionInBodyAndHeaders() throws Exception {
        Manifest manifest = start();
        HttpResponse<String> response = get("/search?q=river&language=en&limit=1", "run-A-000042");
        assertEquals(200, response.statusCode());
        JsonObject body = json(response);
        assertEquals("river", body.get("query").getAsString());
        assertEquals("{\"language\":\"en\"}", body.get("filters").toString());
        assertEquals(2, body.get("total").getAsInt());
        assertEquals(0, body.get("offset").getAsInt());
        assertEquals(1, body.get("limit").getAsInt());
        assertEquals(7, body.get("index_version").getAsLong());
        assertEquals(manifest.booksDigest(), body.get("snapshot_digest").getAsString());
        assertEquals(76, body.getAsJsonArray("results").get(0).getAsJsonObject().get("book_id").getAsInt());

        assertEquals("run-A-000042", header(response, "X-Request-Id"));
        assertEquals("lab-pc07", header(response, "X-Served-By"));
        assertEquals("7", header(response, "X-Index-Version"));
        assertEquals(manifest.booksDigest(), header(response, "X-Snapshot-Digest"));
        assertTrue(header(response, "Content-Type").startsWith("application/json"));
    }

    @Test
    void theYearFilterIsEchoedAsANumberAndAnEmptyResultIsA200() throws Exception {
        start();
        JsonObject body = json(get("/search?q=river&year=2004&author=Twain"));
        assertEquals("{\"author\":\"Twain\",\"year\":2004}", body.get("filters").toString());
        JsonObject none = json(get("/search?q=xyzzyqqq"));
        assertEquals(0, none.get("total").getAsInt());
        assertEquals(0, none.getAsJsonArray("results").size());
    }

    @Test
    void bookShowsItsDetailAndWritesUnknownFieldsAsNull() throws Exception {
        start();
        JsonObject body = json(get("/books/76"));
        assertEquals("Huckleberry Finn", body.get("title").getAsString());
        assertEquals("release_date", body.get("year_source").getAsString());
        assertEquals("January 1, 2004", body.get("release_date").getAsString());
        assertEquals(7, body.get("index_version").getAsLong());

        HttpResponse<String> unknown = get("/books/5");
        assertEquals(200, unknown.statusCode());
        assertTrue(unknown.body().contains("\"author\":null"), unknown.body());
        assertTrue(unknown.body().contains("\"year_source\":null"), unknown.body());
    }

    @Test
    void filtersOfTheServedVersion() throws Exception {
        start();
        JsonObject body = json(get("/search/filters"));
        assertEquals(4, body.get("books").getAsInt());
        assertEquals("[{\"code\":\"en\",\"books\":2},{\"code\":\"fr\",\"books\":1}]", body.get("languages").toString());
        assertEquals("{\"min\":1993,\"max\":2006}", body.get("years").toString());
        assertEquals(7, body.get("index_version").getAsLong());
    }

    // ---------------------------------------------------------------- 4xx

    @Test
    void missingAndInvalidParametersAre400WithTheirField() throws Exception {
        start();
        assertError(get("/search"), 400, "MISSING_PARAMETER", "q");
        assertError(get("/search?q=the"), 400, "INVALID_PARAMETER", "q");
        assertError(get("/search?q=river&limit=101"), 400, "INVALID_PARAMETER", "limit");
        assertError(get("/search?q=river&language=xx"), 400, "INVALID_PARAMETER", "language");
        assertError(get("/books/0084"), 400, "INVALID_PARAMETER", "book_id");
    }

    @Test
    void aQueryStringThatIsNotValidPercentEncodingIs400() throws Exception {
        start();
        // java.net.URI refuses to build it, so it goes through a raw socket.
        try (java.net.Socket socket = new java.net.Socket("localhost", app.port())) {
            socket.getOutputStream().write(("GET /search?q=%ZZ HTTP/1.1\r\nHost: localhost\r\n"
                    + "Connection: close\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            String raw = new String(socket.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(raw.startsWith("HTTP/1.1 400"), raw);
            assertTrue(raw.contains("\"code\":\"INVALID_PARAMETER\""), raw);
            assertTrue(raw.contains("X-Served-By: lab-pc07"), raw);
        }
    }

    @Test
    void aBookNotInTheVersionIs404WithItsField() throws Exception {
        start();
        HttpResponse<String> response = get("/books/999");
        assertError(response, 404, "NOT_FOUND", "book_id");
        assertEquals("book 999 is not in index version 7", json(response).getAsJsonObject("error")
                .get("message").getAsString());
    }

    @Test
    void anUnknownRouteIs404InTheCommonFormatAndStillSaysTheVersion() throws Exception {
        start();
        HttpResponse<String> response = get("/nope");
        assertError(response, 404, "NOT_FOUND", null);
        assertEquals("7", header(response, "X-Index-Version"));
        assertEquals("lab-pc07", header(response, "X-Served-By"));
    }

    @Test
    void anInvalidRequestIdIsReplacedByANewOne() throws Exception {
        start();
        HttpResponse<String> response = get("/search?q=river", "bad id with spaces");
        String id = header(response, "X-Request-Id");
        assertNotEquals("bad id with spaces", id);
        assertTrue(id.matches("[A-Za-z0-9._-]{1,64}"), id);
        assertNotEquals(id, header(get("/search?q=river"), "X-Request-Id"));
    }

    // ---------------------------------------------------------------- 5xx

    @Test
    void nothingLoadedIs503IndexNotReadyWithoutVersionHeaders() throws Exception {
        app = server(new InMemoryIndexReader());
        HttpResponse<String> response = get("/search?q=river");
        assertError(response, 503, "INDEX_NOT_READY", null);
        assertFalse(response.headers().firstValue("X-Index-Version").isPresent());
        assertEquals("lab-pc07", header(response, "X-Served-By"));
        assertError(get("/search/filters"), 503, "INDEX_NOT_READY", null);
    }

    @Test
    void storeErrorsAre503AndABugIs500WithoutDetails() throws Exception {
        IndexSnapshot snapshot = new IndexSnapshot(3, Manifest.digestOf(List.of()), 0);
        app = server(failing(snapshot, new IndexUnavailableException("partition lost")));
        assertError(get("/search?q=river"), 503, "INDEX_UNAVAILABLE", null);
        stop();
        app = server(failing(snapshot, new StorageUnavailableException("hazelcast")));
        assertError(get("/search?q=river"), 503, "STORAGE_UNAVAILABLE", null);
        stop();
        app = server(failing(snapshot, new IllegalStateException("secret detail")));
        HttpResponse<String> response = get("/search?q=river");
        assertError(response, 500, "INTERNAL_ERROR", null);
        assertFalse(response.body().contains("secret"), response.body());
        assertEquals("3", header(response, "X-Index-Version"));
    }

    // ---------------------------------------------------------------- helpers

    Manifest start() {
        InMemoryIndexReader reader = new InMemoryIndexReader();
        List<IndexedBook> books = List.of(
                book(84, "Frankenstein", "Mary Shelley", "en", 1993, "frankenstein", "river"),
                book(76, "Huckleberry Finn", "Mark Twain", "en", 2004, "river", "raft"),
                book(17489, "Les Misérables", "Victor Hugo", "fr", 2006, "river"),
                new IndexedBook(new BookMetadata(new BookId(5), "Anonymous", null, null, null, null, null),
                        Set.of("river")));
        Manifest manifest = Manifest.published(7, books.stream().map(IndexedBook::id).toList(), 7,
                new NodeId("publisher"), Instant.parse("2026-12-09T10:00:00Z"), Optional.empty());
        reader.serve(manifest, books);
        app = server(reader);
        return manifest;
    }

    static Javalin server(IndexReader reader) {
        SearchBooks search = new SearchBooks(reader, TOKENIZER);
        Javalin app = WorkerHttpServer.create(NODE, WorkerHttpServer.MIN_THREADS, search::currentSnapshot);
        new SearchRoutes(search).register(app);
        return app.start(0);
    }

    static IndexReader failing(IndexSnapshot snapshot, RuntimeException error) {
        return new IndexReader() {
            @Override
            public Optional<IndexSnapshot> current() {
                return Optional.of(snapshot);
            }

            @Override
            public Map<String, List<BookId>> postings(IndexSnapshot s, Set<String> terms) {
                throw error;
            }

            @Override
            public Map<BookId, BookMetadata> books(IndexSnapshot s) {
                throw error;
            }
        };
    }

    static IndexedBook book(int id, String title, String author, String language, int year, String... terms) {
        return new IndexedBook(new BookMetadata(new BookId(id), title, author, language, year,
                YearSource.RELEASE_DATE, "January 1, " + year), Set.of(terms));
    }

    HttpResponse<String> get(String path) throws Exception {
        return get(path, null);
    }

    HttpResponse<String> get(String path, String requestId) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path));
        if (requestId != null) {
            request.header("X-Request-Id", requestId);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    static String header(HttpResponse<String> response, String name) {
        return response.headers().firstValue(name).orElseThrow(() -> new AssertionError("no header " + name));
    }

    static void assertError(HttpResponse<String> response, int status, String code, String field) {
        assertEquals(status, response.statusCode(), response.body());
        JsonObject error = json(response).getAsJsonObject("error");
        assertEquals(code, error.get("code").getAsString(), response.body());
        if (field == null) {
            assertTrue(error.get("field").isJsonNull(), response.body());
        } else {
            assertEquals(field, error.get("field").getAsString(), response.body());
        }
    }
}
