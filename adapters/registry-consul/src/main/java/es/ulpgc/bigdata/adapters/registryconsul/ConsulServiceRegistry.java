package es.ulpgc.bigdata.adapters.registryconsul;

import com.google.gson.Gson;
import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * The registry on Consul's HTTP API (DP-06). An instance gets traffic when BOTH hold:
 * <ul>
 *   <li>Consul's own HTTP check of the worker ({@code checkPath}) passes: it is how a worker that
 *       dies, or whose machine is cut off, leaves the pool without doing anything;</li>
 *   <li>it is not in Consul's maintenance mode, which {@link #setReady} turns on and off: at
 *       once, without waiting for the next check. Consul keeps the reason of the first change only;
 *       the reasons now are in the output of its HTTP check.</li>
 * </ul>
 * Registered instances start in maintenance, so not ready.
 */
public final class ConsulServiceRegistry implements ServiceRegistry {

    /** A worker that has been gone this long is removed from the catalogue, not only from the pool. */
    private static final String FORGET_AFTER = "10m";
    private static final Gson GSON = new Gson();

    private final URI consul;
    private final Function<ServiceInstance, String> checkUrl;
    private final String checkPath;
    private final Duration checkInterval;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private ServiceInstance self;

    /**
     * @param consul        e.g. {@code http://10.0.0.10:8500} (CONSUL_ADDR)
     * @param checkPath     what Consul asks the worker: {@code /health/ready} for the service search
     * @param checkInterval how often; also the longest Consul waits for the answer
     */
    public ConsulServiceRegistry(URI consul, String checkPath, Duration checkInterval) {
        this(consul, checkPath, checkInterval,
                worker -> "http://" + worker.host() + ":" + worker.port() + checkPath);
    }

    /** For the contract test, whose instance has an address that does not exist. */
    ConsulServiceRegistry(URI consul, String checkPath, Duration checkInterval,
                          Function<ServiceInstance, String> checkUrl) {
        this.checkUrl = Objects.requireNonNull(checkUrl, "checkUrl");
        this.consul = Objects.requireNonNull(consul, "consul");
        this.checkPath = Objects.requireNonNull(checkPath, "checkPath");
        this.checkInterval = Objects.requireNonNull(checkInterval, "checkInterval");
    }

    @Override
    public synchronized void register(ServiceInstance instance) {
        String millis = checkInterval.toMillis() + "ms";
        put("/v1/agent/service/register?replace-existing-checks=true", GSON.toJson(Map.of(
                "ID", instance.id(),
                "Name", instance.service(),
                "Address", instance.host(),
                "Port", instance.port(),
                "Meta", Map.of("node_id", instance.node().value()),
                "Check", Map.of(
                        "CheckID", "http:" + instance.id(),
                        "Name", "GET " + checkPath,
                        "HTTP", checkUrl.apply(instance),
                        "Interval", millis,
                        "Timeout", millis,
                        "DeregisterCriticalServiceAfter", FORGET_AFTER))), false);
        // The new check starts critical, so the instance gets no traffic before this call either.
        maintenance(instance, true, "not ready: see the output of the HTTP check");
        self = instance;
    }

    @Override
    public synchronized void setReady(boolean ready, String reason) {
        if (self == null) {
            throw new IllegalStateException("nothing is registered");
        }
        if (!maintenance(self, !ready, reason)) {       // Consul forgot it: restarted, or gone for long
            register(self);
            maintenance(self, !ready, reason);
        }
    }

    @Override
    public synchronized void deregister() {
        if (self != null) {
            put("/v1/agent/service/deregister/" + encode(self.id()), "", true);
            self = null;
        }
    }

    /** @return false if Consul does not know the instance */
    private boolean maintenance(ServiceInstance instance, boolean enable, String reason) {
        return put("/v1/agent/service/maintenance/" + encode(instance.id()) + "?enable=" + enable
                + "&reason=" + encode(reason), "", true);
    }

    private boolean put(String path, String body, boolean mayBeMissing) {
        HttpRequest request = HttpRequest.newBuilder(consul.resolve(path)).timeout(Duration.ofSeconds(3))
                .PUT(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new StorageUnavailableException("Consul", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageUnavailableException("Consul (interrupted)", e);
        }
        if (response.statusCode() == 404 && mayBeMissing) {
            return false;
        }
        if (response.statusCode() != 200) {
            throw new StorageUnavailableException("Consul (HTTP " + response.statusCode() + ": "
                    + response.body().strip() + ")");
        }
        return true;
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
