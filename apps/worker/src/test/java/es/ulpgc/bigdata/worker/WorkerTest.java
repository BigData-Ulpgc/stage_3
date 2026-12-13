package es.ulpgc.bigdata.worker;

import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.worker.search.SearchParts;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerTest {

    final List<String> events = new CopyOnWriteArrayList<>();

    /** Serves an empty version as soon as it is loaded. */
    static final class Reader implements IndexReader {
        volatile IndexSnapshot snapshot;

        @Override
        public Optional<IndexSnapshot> current() {
            return Optional.ofNullable(snapshot);
        }

        @Override
        public Map<String, List<BookId>> postings(IndexSnapshot s, Set<String> terms) {
            return terms.stream().collect(Collectors.toMap(t -> t, t -> List.of()));
        }

        @Override
        public Map<BookId, BookMetadata> books(IndexSnapshot s) {
            return Map.of();
        }
    }

    ServiceRegistry registry(String path) {
        return new ServiceRegistry() {
            String id;

            @Override
            public void register(ServiceInstance self) {
                id = self.service();
                events.add(id + " registered " + path + " " + self.host());
            }

            @Override
            public void setReady(boolean ready, String reason) {
                events.add(id + " ready=" + ready);
            }

            @Override
            public void deregister() {
                events.add(id + " out");
            }
        };
    }

    static WorkerConfig config(String roles) {
        return WorkerConfig.fromEnv(Map.of("NODE_ID", "pc1", "WORKER_ROLES", roles, "DESIGN", "A"), () -> null);
    }

    static WorkerSettings settings() {
        return WorkerSettings.fromEnv(Map.of("ADVERTISE_HOST", "10.0.0.1", "INDEX_POLL_MS", "50"), null);
    }

    @Test
    void aSearchWorkerLoadsJoinsThePoolServesAndLeavesInOrder() throws Exception {
        Reader reader = new Reader();
        SearchParts search = new SearchParts(reader, m -> reader.snapshot = IndexSnapshot.of(m), () -> Manifest.EMPTY,
                Optional.empty(), text -> Set.of(text), () -> events.add("connections closed"));
        Worker worker = new Worker(config("search,index"), settings(), search, List.of(), null, null, this::registry, 0);

        for (int i = 0; i < 100 && !events.contains("search ready=true"); i++) {
            Thread.sleep(50);
        }
        assertTrue(events.contains("worker registered /health/live 10.0.0.1"), events.toString());
        assertTrue(events.contains("search registered /health/ready 10.0.0.1"), events.toString());
        assertTrue(events.contains("search ready=true"), events.toString());
        assertEquals(200, status(worker, "/health/ready"));
        assertEquals(200, status(worker, "/search?q=whale"));

        worker.close();
        assertEquals(List.of("search out", "worker out", "connections closed"),
                events.subList(events.size() - 3, events.size()));
    }

    @Test
    void aWorkerWithoutTheSearchRoleIsAliveButNeverInTheSearchPool() throws Exception {
        try (Worker worker = new Worker(config("ingest"), settings(), null, List.of(), null, null, this::registry, 0)) {
            assertEquals(200, status(worker, "/health/live"));
            assertEquals(503, status(worker, "/health/ready"));
            assertEquals(404, status(worker, "/search?q=whale"));
        }
        assertTrue(events.stream().noneMatch(e -> e.startsWith("search")), events.toString());
    }

    /**
     * What Worker promises: the roles start once the server answers, and stop before the node leaves
     * the pool. The registration runs on the readiness thread, so it may come before or after the
     * roles start: a background role does not need to be in Consul.
     */
    @Test
    void aBackgroundRoleStartsAfterTheServerAndStopsFirst() throws Exception {
        String registered = "worker registered /health/live 10.0.0.1";
        BackgroundRole ingest = BackgroundRole.of(() -> events.add("ingest started"), () -> events.add("ingest stopped"));

        Worker worker = new Worker(config("ingest"), settings(), null, List.of(ingest), null, null, this::registry, 0);
        assertEquals(200, status(worker, "/health/live"));
        for (int i = 0; i < 100 && !events.contains(registered); i++) {
            Thread.sleep(50);
        }
        worker.close();

        assertTrue(events.contains(registered), events.toString());
        List<String> order = events.stream().filter(e -> e.startsWith("ingest") || e.equals("worker out")).toList();
        assertEquals(List.of("ingest started", "ingest stopped", "worker out"), order);
    }

    @Test
    void theSettingsAreCheckedAndNameTheirVariable() {
        assertEquals(URI.create("http://10.0.0.10:8500"), WorkerSettings.fromEnv(
                Map.of("CONSUL_ADDR", "10.0.0.10:8500"), "pc1").consul().orElseThrow());
        assertTrue(WorkerSettings.fromEnv(Map.of(), "pc1").requestLog());
        assertFalse(WorkerSettings.fromEnv(Map.of("REQUEST_LOG", "OFF"), "pc1").requestLog());
        for (Map<String, String> bad : List.of(Map.of("WORKER_HTTP_PORT", "x"), Map.of("HTTP_THREADS", "2"),
                Map.of("SEARCH_B_MODE", "magic"), Map.of("CONSUL_ADDR", "http://"), Map.of("REQUEST_LOG", "no"))) {
            ConfigException e = assertThrows(ConfigException.class, () -> WorkerSettings.fromEnv(bad, "pc1"));
            assertEquals(bad.keySet().iterator().next(), e.variable());
        }
        assertEquals("ADVERTISE_HOST", assertThrows(ConfigException.class,
                () -> WorkerSettings.fromEnv(Map.of(), null)).variable());
    }

    static int status(Worker worker, String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + worker.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
