package es.ulpgc.bigdata.worker.coordinator;

import es.ulpgc.bigdata.adapters.coordinationhazelcast.HazelcastWorkCoordinator;
import es.ulpgc.bigdata.adapters.coordinationhazelcast.MongoLeaderLease;
import es.ulpgc.bigdata.core.application.coordinate.CoordinateCluster;
import es.ulpgc.bigdata.core.application.coordinate.CoordinateCluster.Turn;
import es.ulpgc.bigdata.worker.BackgroundRole;
import es.ulpgc.bigdata.worker.Connections;
import es.ulpgc.bigdata.worker.CoordinationSettings;
import es.ulpgc.bigdata.worker.WorkerConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The role {@code coordinator}: one thread that takes a turn of {@link CoordinateCluster} every
 * third of LEADER_LEASE_SECONDS, so the holder renews its lease well before it expires. Each
 * change of leadership, seed and requeue is one log line. Stopping gives the role up.
 */
public final class CoordinatorRole implements BackgroundRole {

    private static final Logger LOG = LoggerFactory.getLogger(CoordinatorRole.class);
    private static final Duration STOP_GRACE = Duration.ofSeconds(5);

    private final CoordinateCluster cluster;
    private final Duration every;
    private final ScheduledExecutorService thread =
            Executors.newSingleThreadScheduledExecutor(task -> new Thread(task, "coordinator"));

    CoordinatorRole(CoordinateCluster cluster, Duration every) {
        this.cluster = Objects.requireNonNull(cluster, "cluster");
        this.every = Objects.requireNonNull(every, "every");
    }

    /** The only place that knows which adapters the role is made of. */
    public static CoordinatorRole connect(WorkerConfig config, CoordinatorSettings settings,
                                          CoordinationSettings coordination, Connections connections) {
        Clock clock = Clock.systemUTC();
        CoordinateCluster cluster = new CoordinateCluster(
                new MongoLeaderLease(connections.mongo(), clock, settings.leaderLease()),
                new HazelcastWorkCoordinator(connections.hazelcast(), clock, coordination.lease(),
                        coordination.maxAttempts()),
                settings::seed, config.nodeId(), clock, settings.checkEvery());
        LOG.info("coordinator: {} books seeded, and leases checked, every {} s while elected", settings.seed().size(),
                settings.checkEvery().toSeconds());
        return new CoordinatorRole(cluster, settings.leaderLease().dividedBy(3));
    }

    @Override
    public void start() {
        thread.scheduleWithFixedDelay(this::takeTurn, 0, every.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void takeTurn() {
        try {
            log(cluster.runOnce());
        } catch (RuntimeException e) {
            // MongoDB or Hazelcast down: the next turn tries again; a missed renewal only shortens the lease
            LOG.warn("coordinator: turn failed: {}", e.toString());
        }
    }

    private static void log(Turn turn) {
        switch (turn.status()) {
            case ELECTED -> LOG.info("coordinator: elected token={} seeded={}", turn.token().orElseThrow(),
                    turn.seeded());
            case DEPOSED -> LOG.warn("coordinator: lost the role; it stops coordinating");
            case LEADER, FOLLOWER -> {
                if (turn.seeded() > 0) {
                    LOG.warn("coordinator: seeded={} books the cluster did not know (lost state?)", turn.seeded());
                }
            }
        }
        if (turn.requeued() > 0) {
            LOG.info("coordinator: expired claims requeued or failed: {}", turn.requeued());
        }
    }

    @Override
    public void close() {
        thread.shutdown();
        try {
            if (!thread.awaitTermination(STOP_GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                thread.shutdownNow();
                return;                                  // a turn still runs: the lease just expires
            }
            cluster.stepDown();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            LOG.warn("coordinator: could not give the role up ({}); it expires in its lease", e.toString());
        }
    }
}
