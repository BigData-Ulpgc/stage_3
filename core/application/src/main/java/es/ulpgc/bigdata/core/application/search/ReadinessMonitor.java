package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Announces in the registry what the readiness check says, as soon as it changes, and again every
 * {@value #REANNOUNCE} checks in case the registry forgot it (it restarted). The registry not
 * answering is never fatal: it is tried again in the next check.
 */
public final class ReadinessMonitor implements AutoCloseable {

    static final int REANNOUNCE = 10;
    private static final System.Logger LOG = System.getLogger(ReadinessMonitor.class.getName());

    private final ServiceRegistry registry;
    private final ServiceInstance self;
    private final Supplier<Readiness> check;
    private ScheduledExecutorService scheduler;
    private boolean registered;
    private Readiness announced;
    private int sinceAnnounced;

    public ReadinessMonitor(ServiceRegistry registry, ServiceInstance self, Supplier<Readiness> check) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.self = Objects.requireNonNull(self, "self");
        this.check = Objects.requireNonNull(check, "check");
    }

    /** One check; the tests drive it. Never throws. */
    public synchronized void tick() {
        try {
            if (!registered) {
                registry.register(self);
                registered = true;
                announced = null;
                LOG.log(System.Logger.Level.INFO, "routing: " + self.id() + " registered, not ready");
            }
            Readiness now = check.get();
            boolean changed = announced == null || announced.ready() != now.ready();
            if (changed || ++sinceAnnounced >= REANNOUNCE) {
                String reason = !now.ready() ? String.join("; ", now.reasons())
                        : now.indexVersion() == null ? "up" : "index version " + now.indexVersion();
                registry.setReady(now.ready(), reason);
                if (changed) {
                    LOG.log(System.Logger.Level.INFO, "routing: " + self.id() + " ready=" + now.ready() + ", " + reason);
                }
                announced = now;
                sinceAnnounced = 0;
            }
        } catch (RuntimeException e) {
            announced = null;           // unknown: announce again
            LOG.log(System.Logger.Level.WARNING, "routing: cannot announce " + self.id() + ": " + e.getMessage());
        }
    }

    public synchronized void start(Duration interval) {
        if (scheduler != null) {
            throw new IllegalStateException("already started");
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "readiness-" + self.service());
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tick, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Orderly stop: out of the pool before the worker stops answering. */
    @Override
    public synchronized void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        if (registered) {
            registered = false;
            try {
                registry.deregister();
                LOG.log(System.Logger.Level.INFO, "routing: " + self.id() + " deregistered");
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "routing: cannot deregister " + self.id() + ": " + e.getMessage());
            }
        }
    }
}
