package es.ulpgc.bigdata.adapters.registryconsul;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import es.ulpgc.bigdata.core.application.contract.ServiceRegistryContract;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Against a real Consul; skipped without CONSUL_ADDR (e.g. http://localhost:8500). The contract's
 * instance has an address that does not exist, so for it Consul checks itself, which passes; a
 * worker that dies has its own test, where CONSUL_SEES_US_AS is how Consul
 * reaches this machine (host.docker.internal if it runs in Docker).
 */
@EnabledIfEnvironmentVariable(named = "CONSUL_ADDR", matches = ".+")
class ConsulServiceRegistryTest extends ServiceRegistryContract<ConsulServiceRegistry> {

    static final URI CONSUL = URI.create(System.getenv().getOrDefault("CONSUL_ADDR", "http://localhost:8500"));
    static final Duration INTERVAL = Duration.ofMillis(1000);

    @Override
    protected ConsulServiceRegistry newRegistry() {
        return new ConsulServiceRegistry(CONSUL, "/health/ready", INTERVAL,
                worker -> "http://127.0.0.1:8500/v1/status/leader");
    }

    @AfterEach
    void clean() throws Exception {
        registry.deregister();
        send("PUT", "/v1/agent/service/deregister/" + SELF.id(), "");
    }

    @Override
    protected boolean isRegistered(ConsulServiceRegistry registry, ServiceInstance instance) {
        return entry(instance) != null;
    }

    @Override
    protected boolean isRoutable(ConsulServiceRegistry registry, ServiceInstance instance) {
        // After its first HTTP check, which takes up to INTERVAL: the rest is the readiness.
        for (int i = 0; i < 50 && isRegistered(registry, instance) && !httpCheckPasses(instance); i++) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        return passing(instance);
    }

    @Test
    void aDeadWorkerLeavesThePoolByItselfAndComesBack() throws Exception {
        HttpServer worker = worker(0);
        int port = worker.getAddress().getPort();
        ServiceInstance self = new ServiceInstance(new NodeId("dies"), "search",
                System.getenv().getOrDefault("CONSUL_SEES_US_AS", "127.0.0.1"), port);
        ConsulServiceRegistry registry = new ConsulServiceRegistry(CONSUL, "/health/ready", INTERVAL);
        registry.register(self);
        registry.setReady(true, "index version 1");
        await(() -> passing(self));

        worker.stop(0);
        await(() -> !passing(self));
        assertTrue(isRegistered(registry, self), "out of the pool, still in the catalogue");

        worker = worker(port);
        await(() -> passing(self));
        worker.stop(0);
        registry.deregister();
    }

    @Test
    void anInstanceThatConsulForgotIsRegisteredAgain() throws Exception {
        registry.register(SELF);
        send("PUT", "/v1/agent/service/deregister/" + SELF.id(), "");
        assertFalse(isRegistered(registry, SELF));

        registry.setReady(true, "index version 1");
        assertTrue(isRoutable(registry, SELF));
    }

    @Test
    void aConsulThatDoesNotAnswerIsAnOutage() {
        ConsulServiceRegistry nowhere = new ConsulServiceRegistry(URI.create("http://localhost:1"), "/", INTERVAL);
        assertThrows(StorageUnavailableException.class, () -> nowhere.register(SELF));
    }

    static HttpServer worker(int port) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/health/ready", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    static void await(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        assertTrue(condition.getAsBoolean(), "not in 10 s");
    }

    /** The service as Consul's agent sees it now (the catalogue follows a moment later). */
    static JsonObject entry(ServiceInstance instance) {
        try {
            JsonArray all = JsonParser.parseString(
                    send("GET", "/v1/agent/health/service/name/" + instance.service(), "")).getAsJsonArray();
            for (JsonElement e : all) {
                if (e.getAsJsonObject().getAsJsonObject("Service").get("ID").getAsString().equals(instance.id())) {
                    return e.getAsJsonObject();
                }
            }
            return null;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean httpCheckPasses(ServiceInstance instance) {
        for (JsonElement check : entry(instance).getAsJsonArray("Checks")) {
            if (check.getAsJsonObject().get("CheckID").getAsString().startsWith("http:")) {
                return check.getAsJsonObject().get("Status").getAsString().equals("passing");
            }
        }
        return false;
    }

    static boolean passing(ServiceInstance instance) {
        JsonObject entry = entry(instance);
        return entry != null && entry.get("AggregatedStatus").getAsString().equals("passing");
    }

    static String send(String method, String path, String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(CONSUL.resolve(path))
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }
}
