package es.ulpgc.bigdata.worker;

import es.ulpgc.bigdata.adapters.registryconsul.ConsulServiceRegistry;
import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.worker.coordinator.CoordinatorRole;
import es.ulpgc.bigdata.worker.coordinator.CoordinatorSettings;
import es.ulpgc.bigdata.worker.index.IndexRole;
import es.ulpgc.bigdata.worker.index.IndexSettings;
import es.ulpgc.bigdata.worker.ingest.IngestRole;
import es.ulpgc.bigdata.worker.ingest.IngestSettings;
import es.ulpgc.bigdata.worker.ops.LazyCoordinator;
import es.ulpgc.bigdata.worker.ops.LazyIntegrity;
import es.ulpgc.bigdata.worker.search.SearchParts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Entry point of the worker: the same jar on every machine (plan §4.2).
 *
 * <p>The adapters are wired here, by role and design, as each one is finished (plan §8.2: what is
 * not ready is not connected). Today: the HTTP server, the registration, the four roles, and the
 * integrity check of {@code GET /ops/integrity} (CF-08).
 */
public final class Main {

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private static final Duration HEALTH_INTERVAL = Duration.ofSeconds(2);
    private static final Set<WorkerRole> MOUNTED = EnumSet.of(WorkerRole.SEARCH, WorkerRole.INGEST,
            WorkerRole.INDEX, WorkerRole.COORDINATOR);

    private Main() {
    }

    /**
     * Everything read from the environment, checked before anything is opened.
     *
     * @param ingest      present only with the role ingest
     * @param index       present only with the role index
     * @param coordinator present only with the role coordinator
     */
    private record Settings(WorkerConfig config, WorkerSettings worker, CoordinationSettings coordination,
                            Optional<IngestSettings> ingest, Optional<IndexSettings> index,
                            Optional<CoordinatorSettings> coordinator) {

        static Settings fromEnv(Map<String, String> env) {
            WorkerConfig config = WorkerConfig.fromEnv(env, Main::hostname);
            return new Settings(config, WorkerSettings.fromEnv(env, hostname()), CoordinationSettings.fromEnv(env),
                    config.has(WorkerRole.INGEST) ? Optional.of(IngestSettings.fromEnv(env)) : Optional.empty(),
                    config.has(WorkerRole.INDEX) ? Optional.of(IndexSettings.fromEnv(env)) : Optional.empty(),
                    config.has(WorkerRole.COORDINATOR) ? Optional.of(CoordinatorSettings.fromEnv(env)) : Optional.empty());
        }
    }

    public static void main(String[] args) {
        Settings settings;
        try {
            settings = Settings.fromEnv(System.getenv());
        } catch (ConfigException e) {
            // Fail fast with the variable in the message (plan §4.5, §10)
            System.err.println("worker: invalid configuration: " + e.getMessage());
            System.exit(2);
            return;
        }
        WorkerConfig config = settings.config();
        LOG.info("worker node_id={} roles={} design={}", config.nodeId(), config.rolesAsConfig(), config.design());
        config.roles().stream().filter(role -> !MOUNTED.contains(role)).forEach(role ->
                LOG.warn("role {} is not mounted yet: this worker does nothing for it", role.configName()));

        Connections connections = new Connections(config.nodeId(), settings.worker());
        Worker worker;
        try {
            worker = new Worker(config, settings.worker(),
                    config.has(WorkerRole.SEARCH) ? SearchParts.connect(config, settings.worker(), connections) : null,
                    backgroundRoles(settings, connections),
                    new LazyIntegrity(settings.coordination(), connections),
                    new LazyCoordinator(settings.coordination(), connections),
                    settings.worker().consul().<Function<String, ServiceRegistry>>map(consul -> healthPath ->
                            new ConsulServiceRegistry(consul, healthPath, HEALTH_INTERVAL)).orElse(null),
                    settings.worker().httpPort());
        } catch (RuntimeException e) {
            LOG.error("the worker cannot start", e);
            connections.close();
            System.exit(1);
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            worker.close();
            connections.close();
        }, "shutdown"));
        LOG.info("worker {} listens on {}:{}", config.nodeId(), settings.worker().advertiseHost(), worker.port());
    }

    private static List<BackgroundRole> backgroundRoles(Settings settings, Connections connections) {
        List<BackgroundRole> roles = new ArrayList<>();
        settings.ingest().ifPresent(ingest ->
                roles.add(IngestRole.connect(settings.config(), ingest, settings.coordination(), connections)));
        settings.index().ifPresent(index ->
                roles.add(IndexRole.connect(settings.config(), settings.worker(), index)));
        settings.coordinator().ifPresent(coordinator ->
                roles.add(CoordinatorRole.connect(settings.config(), coordinator, settings.coordination(), connections)));
        return roles;
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
