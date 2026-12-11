package es.ulpgc.bigdata.worker;

import es.ulpgc.bigdata.adapters.registryconsul.ConsulServiceRegistry;
import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.worker.index.IndexRole;
import es.ulpgc.bigdata.worker.index.IndexSettings;
import es.ulpgc.bigdata.worker.search.SearchParts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.function.Function;

/**
 * Entry point of the worker: the same jar on every machine (plan §4.2).
 *
 * <p>The adapters are wired here, by role and design, as each one is finished (plan §8.2: what is
 * not ready is not connected). Today: the HTTP server, the registration and the search role.
 */
public final class Main {

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private static final Duration HEALTH_INTERVAL = Duration.ofSeconds(2);

    private Main() {
    }

    public static void main(String[] args) {
        WorkerConfig config;
        WorkerSettings settings;
        IndexSettings indexSettings;
        try {
            config = WorkerConfig.fromEnv(System.getenv(), Main::hostname);
            settings = WorkerSettings.fromEnv(System.getenv(), hostname());
            indexSettings = IndexSettings.fromEnv(System.getenv());
        } catch (ConfigException e) {
            // Fail fast with the variable in the message (plan §4.5, §10)
            System.err.println("worker: invalid configuration: " + e.getMessage());
            System.exit(2);
            return;
        }
        LOG.info("worker node_id={} roles={} design={}", config.nodeId(), config.rolesAsConfig(),
                config.design());
        config.roles().stream().filter(role -> role != WorkerRole.SEARCH && role != WorkerRole.INDEX).forEach(role ->
                LOG.warn("role {} is not mounted yet: this worker does nothing for it", role.configName()));

        Worker worker;
        IndexRole index = null;
        try {
            if (config.has(WorkerRole.INDEX)) {
                index = IndexRole.connect(config, settings, indexSettings);
            }
            worker = new Worker(config, settings,
                    config.has(WorkerRole.SEARCH) ? SearchParts.connect(config, settings) : null,
                    settings.consul().<Function<String, ServiceRegistry>>map(consul -> healthPath ->
                            new ConsulServiceRegistry(consul, healthPath, HEALTH_INTERVAL)).orElse(null),
                    settings.httpPort());
        } catch (RuntimeException e) {
            LOG.error("the worker cannot start", e);
            if (index != null) {
                index.close();
            }
            System.exit(1);
            return;
        }
        IndexRole indexRole = index;
        if (indexRole != null) {
            indexRole.start();
        }
        // The index role first: it finishes its batches and gives up the PUBLISHER lease.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (indexRole != null) {
                indexRole.close();
            }
            worker.close();
        }, "shutdown"));
        LOG.info("worker {} listens on {}:{}", config.nodeId(), settings.advertiseHost(), worker.port());
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
