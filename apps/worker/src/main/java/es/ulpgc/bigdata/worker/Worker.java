package es.ulpgc.bigdata.worker;

import es.ulpgc.bigdata.adapters.http.HealthRoutes;
import es.ulpgc.bigdata.adapters.http.IntegrityRoutes;
import es.ulpgc.bigdata.adapters.http.JobsRoutes;
import es.ulpgc.bigdata.adapters.http.SearchRoutes;
import es.ulpgc.bigdata.adapters.http.WorkerHttpServer;
import es.ulpgc.bigdata.core.application.integrity.CheckIntegrity;
import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.application.search.Readiness;
import es.ulpgc.bigdata.core.application.search.ReadinessCheck;
import es.ulpgc.bigdata.core.application.search.ReadinessMonitor;
import es.ulpgc.bigdata.core.application.search.SearchBooks;
import es.ulpgc.bigdata.core.application.search.SnapshotRefresher;
import es.ulpgc.bigdata.core.domain.cluster.NodeIdentity;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;
import es.ulpgc.bigdata.worker.search.SearchParts;
import io.javalin.Javalin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A running worker: its HTTP server, its registration, the search role if it has it and the roles
 * that work in their own threads. Stopping goes in the opposite order of starting: first the
 * background roles, then out of the pool, last the search resources.
 */
public final class Worker implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Worker.class);
    private static final Duration READINESS_INTERVAL = Duration.ofSeconds(1);
    /** What the gateway needs to stop sending requests to a worker that has left the pool. */
    private static final Duration DRAIN = Duration.ofSeconds(1);

    private final Deque<Runnable> onStop = new ArrayDeque<>();
    private final int port;

    /**
     * @param search     the parts of the search role; null without it
     * @param background the roles that work in their own threads, started once the server runs
     * @param integrity  the integrity check of {@code GET /ops/integrity}; null without it
     * @param jobs       the coordinator that {@code POST /ops/jobs} seeds books into; null without it
     * @param registries the registry for the service whose health is at a path; null without Consul
     * @param port       0 for any free one
     */
    Worker(WorkerConfig config, WorkerSettings settings, SearchParts search, List<BackgroundRole> background,
           Supplier<CheckIntegrity> integrity, Supplier<WorkCoordinator> jobs,
           Function<String, ServiceRegistry> registries, int port) {
        try {
            Clock clock = Clock.systemUTC();
            Supplier<Readiness> readiness = Readiness::notSearch;
            SearchBooks books = null;
            if (search != null) {
                onStop.push(search.resources());
                SnapshotRefresher refresher =
                        new SnapshotRefresher(search.manifests(), search.reader(), search.loader(), clock);
                onStop.push(refresher::close);
                refresher.start(settings.pollInterval());
                readiness = new ReadinessCheck(search.reader(), refresher, search.cluster(), settings.readyGrace(),
                        clock)::evaluate;
                books = new SearchBooks(search.reader(), search.tokenizer());
            }

            NodeIdentity self = new NodeIdentity(config.nodeId(), settings.advertiseHost());
            Javalin app = WorkerHttpServer.create(config.nodeId(), settings.httpThreads(),
                    books == null ? Optional::empty : books::currentSnapshot, settings.requestLog());
            new HealthRoutes(self, List.of(config.rolesAsConfig().split(",")), config.design().name(), clock.instant(),
                    readiness).register(app);
            if (books != null) {
                new SearchRoutes(books).register(app);
            }
            if (integrity != null) {
                new IntegrityRoutes(integrity).register(app);
            }
            if (jobs != null) {
                new JobsRoutes(jobs).register(app);
            }
            onStop.push(() -> app.stop());
            app.start(port);
            this.port = app.port();

            if (registries == null) {
                LOG.warn("CONSUL_ADDR is not set: this worker is not registered and the gateway does not see it");
            } else {
                onStop.push(Worker::drain);
                Readiness alive = new Readiness(List.of(), null, null, null, null, Map.of());
                announce(registries.apply("/health/live"), instance(config, settings, "worker"), () -> alive);
                if (books != null) {
                    announce(registries.apply("/health/ready"), instance(config, settings, "search"), readiness);
                }
            }
            for (BackgroundRole role : background) {
                onStop.push(role::close);
                role.start();
            }
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    int port() {
        return port;
    }

    private ServiceInstance instance(WorkerConfig config, WorkerSettings settings, String service) {
        return new ServiceInstance(config.nodeId(), service, settings.advertiseHost(), port);
    }

    private void announce(ServiceRegistry registry, ServiceInstance instance, Supplier<Readiness> check) {
        ReadinessMonitor monitor = new ReadinessMonitor(registry, instance, check);
        onStop.push(monitor::close);
        monitor.start(READINESS_INTERVAL);
    }

    private static void drain() {
        try {
            Thread.sleep(DRAIN.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized void close() {
        while (!onStop.isEmpty()) {
            try {
                onStop.pop().run();
            } catch (RuntimeException e) {
                LOG.warn("stopping: {}", e.toString());
            }
        }
    }
}
