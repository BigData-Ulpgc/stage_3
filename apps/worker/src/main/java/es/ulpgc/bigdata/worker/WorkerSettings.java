package es.ulpgc.bigdata.worker;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The settings of the web server, the routing and the search of the worker (plan §4.5), next to
 * {@link WorkerConfig}. deploy/README.md says what each variable is for.
 *
 * @param advertiseHost how the other machines reach this one
 * @param consul        empty: not registered, so it gets no traffic from the gateway
 */
public record WorkerSettings(String advertiseHost, int httpPort, int httpThreads, Optional<URI> consul,
                             String mongoUri, String mongoDatabase, List<String> hzMembers, String hzClusterName,
                             int hzMinMembers, Path indexDir, Duration readyGrace, Duration pollInterval,
                             boolean remoteRead) {

    public static WorkerSettings fromEnv(Map<String, String> env, String hostname) {
        String mode = text(env, "SEARCH_B_MODE", "executor").toLowerCase(Locale.ROOT);
        if (!mode.equals("executor") && !mode.equals("remote-read")) {
            throw new ConfigException("SEARCH_B_MODE", "unknown mode '" + mode + "'; expected executor or remote-read");
        }
        return new WorkerSettings(
                text(env, "ADVERTISE_HOST", hostname),
                number(env, "WORKER_HTTP_PORT", 7070, 1, 65_535),
                number(env, "HTTP_THREADS", 64, 8, 1_000),
                consul(env),
                text(env, "MONGO_URI", "mongodb://localhost:27017/?replicaSet=rs0"),
                text(env, "MONGO_DATABASE", "search_engine"),
                Arrays.stream(text(env, "HZ_MEMBERS", "localhost:5701").split(",")).map(String::trim)
                        .filter(m -> !m.isEmpty()).toList(),
                text(env, "HZ_CLUSTER_NAME", "search-engine"),
                number(env, "HZ_MIN_MEMBERS", 2, 1, 1_000),
                Path.of(text(env, "INDEX_DIR", "data/index")),
                Duration.ofSeconds(number(env, "READY_STALE_GRACE_S", 30, 1, 3_600)),
                Duration.ofMillis(number(env, "INDEX_POLL_MS", 1_000, 50, 60_000)),
                mode.equals("remote-read"));
    }

    private static Optional<URI> consul(Map<String, String> env) {
        String value = text(env, "CONSUL_ADDR", "");
        if (value.isEmpty()) {
            return Optional.empty();
        }
        try {
            URI uri = URI.create(value.contains("://") ? value : "http://" + value);
            if (uri.getHost() == null) {
                throw new IllegalArgumentException("no host");
            }
            return Optional.of(uri);
        } catch (IllegalArgumentException e) {
            throw new ConfigException("CONSUL_ADDR", "'" + value + "' is not an address like http://10.0.0.10:8500");
        }
    }

    private static String text(Map<String, String> env, String name, String byDefault) {
        String value = env.get(name);
        if (value != null && !value.isBlank()) {
            return value.trim();
        }
        if (byDefault == null) {
            throw new ConfigException(name, "not set");
        }
        return byDefault;
    }

    private static int number(Map<String, String> env, String name, int byDefault, int min, int max) {
        String value = text(env, name, Integer.toString(byDefault));
        try {
            int n = Integer.parseInt(value);
            if (n >= min && n <= max) {
                return n;
            }
        } catch (NumberFormatException e) {
            // the same message
        }
        throw new ConfigException(name, "'" + value + "' is not an integer from " + min + " to " + max);
    }
}
