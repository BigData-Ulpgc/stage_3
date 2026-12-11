package es.ulpgc.bigdata.worker.index;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.core.HazelcastInstance;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.adapters.coordinationhazelcast.HazelcastWorkCoordinator;
import es.ulpgc.bigdata.adapters.coordinationhazelcast.MongoLeaderLease;
import es.ulpgc.bigdata.adapters.documentsmongo.MongoDocumentStore;
import es.ulpgc.bigdata.adapters.indexhazelcast.HazelcastIndexWriter;
import es.ulpgc.bigdata.adapters.indexlocal.GridFsVersionArtifacts;
import es.ulpgc.bigdata.adapters.indexlocal.MongoIndexPublisher;
import es.ulpgc.bigdata.adapters.indexlocal.MongoSegmentWriter;
import es.ulpgc.bigdata.adapters.indexlocal.VersionArtifacts;
import es.ulpgc.bigdata.core.application.index.IndexBook;
import es.ulpgc.bigdata.core.application.index.IndexFromQueue;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.application.port.IndexWriter;
import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.application.publish.PublishVersion;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.text.Tokenizer;
import es.ulpgc.bigdata.worker.BackgroundRole;
import es.ulpgc.bigdata.worker.Design;
import es.ulpgc.bigdata.worker.WorkerConfig;
import es.ulpgc.bigdata.worker.WorkerSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The {@code index} role of a worker (plan §4.4, steps 3 and 4): {@link IndexSettings#threads()}
 * indexer loops ({@link IndexFromQueue}), and the publisher loop ({@link PublishVersion}), which
 * competes for the PUBLISHER lease with the other workers of this role: only its holder publishes.
 *
 * <p>The same in both designs except for where the books go: design A writes segments to MongoDB
 * and the publisher builds the artifact of each version in GridFS; design B writes the posting
 * lists to Hazelcast and its manifests have no artifact. Both coordinate through Hazelcast
 * (book states and queues) and MongoDB (books, leases, manifests).
 *
 * <p>Every book of a turn is logged with its node, task and attempt: the node-by-task matrix
 * (CF-06) is built from these lines.
 */
public final class IndexRole implements BackgroundRole {

    private static final Logger LOG = LoggerFactory.getLogger(IndexRole.class);
    /** After an error that is not the book's (a store is down), before claiming again. */
    private static final Duration BACKOFF = Duration.ofSeconds(1);
    /** How long a stopping loop may take to finish the batch it is writing. */
    private static final Duration FINISH = Duration.ofSeconds(10);

    private final NodeId node;
    private final List<IndexFromQueue> indexers;
    private final PublishVersion publisher;
    private final LeaderLease lease;
    private final Duration claimWait;
    private final Duration publishInterval;
    private final Deque<Runnable> onClose = new ArrayDeque<>();
    private final List<Thread> threads = new ArrayList<>();
    private final AtomicReference<FencingToken> holding = new AtomicReference<>();
    private volatile boolean running;
    private ScheduledExecutorService publisherLoop;

    /** The parts, already connected: also how the tests build it on their own stores. */
    IndexRole(NodeId node, WorkCoordinator coordinator, DocumentStore store, IndexWriter writer,
              LeaderLease lease, PublishVersion publisher, IndexSettings settings) {
        this.node = Objects.requireNonNull(node, "node");
        this.lease = Objects.requireNonNull(lease, "lease");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.claimWait = settings.claimWait();
        this.publishInterval = settings.publishInterval();
        List<IndexFromQueue> loops = new ArrayList<>();
        for (int i = 0; i < settings.threads(); i++) {
            // One per thread: IndexBook and its parser are cheap, and nothing is shared but the ports.
            loops.add(new IndexFromQueue(coordinator, new IndexBook(store, Tokenizer.standard()), writer, node,
                    settings.claimWait(), settings.batchSize()));
        }
        this.indexers = List.copyOf(loops);
    }

    /** Connects to MongoDB and Hazelcast with the worker's settings and builds the role for its design. */
    public static IndexRole connect(WorkerConfig config, WorkerSettings settings, IndexSettings index) {
        Clock clock = Clock.systemUTC();
        MongoClient mongo = MongoClients.create(MongoClientSettings.builder()
                .applicationName("worker-" + config.nodeId() + "-index")
                .applyToClusterSettings(cluster -> cluster.serverSelectionTimeout(5, TimeUnit.SECONDS))
                .applyConnectionString(new ConnectionString(settings.mongoUri())).build());
        HazelcastInstance hazelcast;
        try {
            LOG.info("index role: connecting to Hazelcast cluster {} at {}", settings.hzClusterName(),
                    settings.hzMembers());
            ClientConfig client = new ClientConfig().setClusterName(settings.hzClusterName())
                    .setInstanceName("worker-" + config.nodeId() + "-index");
            settings.hzMembers().forEach(client.getNetworkConfig()::addAddress);
            client.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.ON);
            hazelcast = HazelcastClient.newHazelcastClient(client);
        } catch (RuntimeException e) {
            mongo.close();
            throw e;
        }
        MongoDatabase database = mongo.getDatabase(settings.mongoDatabase());
        WorkCoordinator coordinator = new HazelcastWorkCoordinator(hazelcast, clock, index.taskLease(),
                index.maxAttempts());
        boolean designA = config.design() == Design.A;
        IndexWriter writer = designA ? new MongoSegmentWriter(database)
                : new HazelcastIndexWriter(hazelcast, index.writeTimeout());
        VersionArtifacts artifacts = designA ? new GridFsVersionArtifacts(database) : VersionArtifacts.NONE;
        LeaderLease lease = new MongoLeaderLease(database, clock, index.leaderLease());
        PublishVersion publisher = new PublishVersion(lease, new MongoIndexPublisher(database, artifacts, clock),
                coordinator, config.nodeId());

        IndexRole role = new IndexRole(config.nodeId(), coordinator, new MongoDocumentStore(database), writer,
                lease, publisher, index);
        role.onClose.push(mongo::close);
        role.onClose.push(hazelcast::shutdown);
        LOG.info("index role: design {}, {} indexer(s), batches of {}, publisher every {} ms", config.design(),
                index.threads(), index.batchSize(), index.publishInterval().toMillis());
        return role;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        for (int i = 0; i < indexers.size(); i++) {
            IndexFromQueue indexer = indexers.get(i);
            Thread thread = new Thread(() -> indexLoop(indexer), "indexer-" + i);
            thread.setDaemon(true);
            threads.add(thread);
            thread.start();
        }
        publisherLoop = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "publisher");
            thread.setDaemon(true);
            return thread;
        });
        publisherLoop.scheduleWithFixedDelay(this::publishTurn, 0, publishInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void indexLoop(IndexFromQueue indexer) {
        while (running) {
            try {
                IndexFromQueue.Turn turn = indexer.runOnce();
                for (IndexFromQueue.Turn.Book book : turn.books()) {
                    log(book);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                // Claiming or reporting failed (a store is down): the books stay claimed until their
                // lease expires, and the coordinator requeues them.
                LOG.warn("indexer: {}; trying again in {} ms", e.toString(), BACKOFF.toMillis());
                if (!pause(BACKOFF)) {
                    return;
                }
            }
        }
    }

    private void log(IndexFromQueue.Turn.Book book) {
        var claim = book.claim();
        String line = "index book={} task={} node={} attempt={} status={}{}";
        String error = book.error().map(code -> " error=" + code).orElse("");
        if (book.status() == IndexFromQueue.Turn.Status.COMPLETED) {
            LOG.info(line, claim.bookId(), claim.taskId(), node, claim.attempt(), book.status(), error);
        } else {
            LOG.warn(line, claim.bookId(), claim.taskId(), node, claim.attempt(), book.status(), error);
        }
    }

    private void publishTurn() {
        try {
            PublishVersion.Turn turn = publisher.runOnce();
            holding.set(turn.token().orElse(null));
            switch (turn.status()) {
                case PUBLISHED -> turn.manifest().ifPresent(m -> {
                    if (turn.marked() > 0) {
                        LOG.info("publish version={} books={} new={} digest={} token={} node={}", m.version(),
                                m.books().size(), turn.marked(), m.booksDigest(),
                                turn.token().map(FencingToken::value).orElse(0L), node);
                    }
                });
                case FENCED_OUT -> {
                    holding.set(null);
                    LOG.warn("publish: fenced out by a newer publisher (token {}), lease released",
                            turn.token().map(FencingToken::value).orElse(0L));
                }
                case NOT_LEADER, NOTHING_TO_PUBLISH -> LOG.debug("publish: {}", turn.status());
            }
        } catch (RuntimeException e) {
            // A store is down, or publishing gave up: the books stay INDEXED for the next turn.
            LOG.warn("publish: {}", e.toString());
        }
    }

    /** Sleeps unless stopping; false if it was told to stop. */
    private boolean pause(Duration time) {
        try {
            Thread.sleep(time.toMillis());
            return running;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Which PUBLISHER token this worker holds, if any (for /health and the tests). */
    Optional<FencingToken> publisherToken() {
        return Optional.ofNullable(holding.get());
    }

    /**
     * Lets the loops finish the batch they are writing, then stops them; gives the PUBLISHER lease
     * up at once, so another worker publishes without waiting for it to expire.
     */
    @Override
    public synchronized void close() {
        running = false;
        if (publisherLoop != null) {
            publisherLoop.shutdown();
            try {
                publisherLoop.awaitTermination(FINISH.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            publisherLoop.shutdownNow();
        }
        long deadline = System.nanoTime() + claimWait.plus(FINISH).toNanos();
        for (Thread thread : threads) {
            try {
                thread.join(Math.max(1, (deadline - System.nanoTime()) / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            thread.interrupt();
        }
        FencingToken token = holding.getAndSet(null);
        if (token != null) {
            try {
                lease.release(token);
                LOG.info("publish: PUBLISHER lease released (token {})", token.value());
            } catch (RuntimeException e) {
                LOG.warn("publish: could not release the lease: {}", e.toString());
            }
        }
        while (!onClose.isEmpty()) {
            try {
                onClose.pop().run();
            } catch (RuntimeException e) {
                LOG.warn("index role: stopping: {}", e.toString());
            }
        }
    }
}
