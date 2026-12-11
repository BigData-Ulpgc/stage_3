package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.Manifest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Keeps a search worker on the version CURRENT points to, the same way in both designs: it polls
 * the current manifest ({@code IndexPublisher.current()}) and has the reader load it when it is
 * newer. What it sees is what readiness needs to know ({@link #status()}).
 *
 * <p>Polling and loading run in different threads: in design A a load is a download, and while
 * it lasts the worker must still notice that newer versions exist or that the store is down.
 * An error is never fatal: the reader keeps its version and the next poll tries again.
 */
public final class SnapshotRefresher implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(SnapshotRefresher.class.getName());

    private final Supplier<Manifest> currentManifest;
    private final IndexReader reader;
    private final VersionLoader loader;
    private final Clock clock;

    /** When each version newer than the loaded one was first seen as CURRENT. */
    private final ConcurrentSkipListMap<Long, Instant> newerSeenAt = new ConcurrentSkipListMap<>();
    private final AtomicBoolean loading = new AtomicBoolean();
    private volatile Long currentVersion;
    private volatile Instant confirmedAt;
    private volatile String storeError;
    private volatile String loadError;
    private ScheduledExecutorService poller;
    private ExecutorService loaderThread;

    public SnapshotRefresher(Supplier<Manifest> currentManifest, IndexReader reader, VersionLoader loader,
                             Clock clock) {
        this.currentManifest = Objects.requireNonNull(currentManifest, "currentManifest");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.loader = Objects.requireNonNull(loader, "loader");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * @param currentVersion the last version seen in CURRENT; null if it was never read
     * @param confirmedAt    when CURRENT was last read; null if never
     * @param behindSince    since when a version newer than the loaded one exists; null if none
     * @param storeError     why CURRENT could not be read the last time; null if it could
     * @param loadError      why the last load failed; null if it did not
     */
    public record Status(Long currentVersion, Instant confirmedAt, Instant behindSince, String storeError,
                         String loadError) {
    }

    public Status status() {
        Instant behindSince = reader.current()
                .map(snapshot -> newerSeenAt.higherEntry(snapshot.version()))
                .map(Map.Entry::getValue).orElse(null);
        return new Status(currentVersion, confirmedAt, behindSince, storeError, loadError);
    }

    /** One poll and, if there is a newer version, its load. Never throws; the tests drive it. */
    public void refresh() {
        poll().filter(this::isNewer).ifPresent(this::load);
    }

    /** Polls every {@code interval} until {@link #close()}. */
    public synchronized void start(Duration interval) {
        if (poller != null) {
            throw new IllegalStateException("already started");
        }
        poller = Executors.newSingleThreadScheduledExecutor(daemon("index-poller"));
        loaderThread = Executors.newSingleThreadExecutor(daemon("index-loader"));
        poller.scheduleWithFixedDelay(() -> poll().filter(this::isNewer).ifPresent(manifest -> {
            if (loading.compareAndSet(false, true)) {       // one load at a time; the next poll retries
                loaderThread.execute(() -> {
                    try {
                        load(manifest);
                    } finally {
                        loading.set(false);
                    }
                });
            }
        }), 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void close() {
        if (poller != null) {
            poller.shutdownNow();
            loaderThread.shutdownNow();
        }
    }

    private Optional<Manifest> poll() {
        try {
            Manifest manifest = currentManifest.get();
            if (isNewer(manifest)) {
                newerSeenAt.putIfAbsent(manifest.version(), clock.instant());
            }
            currentVersion = manifest.version();
            confirmedAt = clock.instant();
            storeError = null;
            return Optional.of(manifest);
        } catch (RuntimeException e) {
            storeError = String.valueOf(e.getMessage());
            LOG.log(System.Logger.Level.WARNING, "cannot read the current index version: {0}", storeError);
            return Optional.empty();
        }
    }

    /** A version older than the loaded one (a lagging secondary of MongoDB) is never loaded. */
    private boolean isNewer(Manifest manifest) {
        Optional<IndexSnapshot> loaded = reader.current();
        return loaded.isEmpty() || manifest.version() > loaded.get().version();
    }

    private void load(Manifest manifest) {
        try {
            long start = System.nanoTime();
            loader.load(manifest);
            loadError = null;
            newerSeenAt.headMap(manifest.version(), true).clear();
            LOG.log(System.Logger.Level.INFO, "index version " + manifest.version() + " loaded: "
                    + manifest.books().size() + " books, snapshot_digest=" + manifest.booksDigest() + ", "
                    + (System.nanoTime() - start) / 1_000_000 + " ms");
        } catch (RuntimeException e) {
            loadError = "index version " + manifest.version() + ": " + e.getMessage();
            LOG.log(System.Logger.Level.WARNING, "cannot load " + loadError);
        }
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        };
    }
}
