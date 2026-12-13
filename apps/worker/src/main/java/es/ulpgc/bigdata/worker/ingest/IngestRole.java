package es.ulpgc.bigdata.worker.ingest;

import es.ulpgc.bigdata.adapters.coordinationhazelcast.HazelcastWorkCoordinator;
import es.ulpgc.bigdata.adapters.documentsmongo.MongoDocumentStore;
import es.ulpgc.bigdata.adapters.inqueue.IngestionLoop;
import es.ulpgc.bigdata.adapters.sourcegutenberg.GutenbergSource;
import es.ulpgc.bigdata.adapters.sourcelocal.LocalFileSource;
import es.ulpgc.bigdata.core.application.ingest.IngestBook;
import es.ulpgc.bigdata.core.application.ingest.IngestFromQueue;
import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.worker.BackgroundRole;
import es.ulpgc.bigdata.worker.Connections;
import es.ulpgc.bigdata.worker.CoordinationSettings;
import es.ulpgc.bigdata.worker.WorkerConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;

/** The role {@code ingest}: the only place that knows which adapters it is made of. */
public final class IngestRole {

    private static final Logger LOG = LoggerFactory.getLogger(IngestRole.class);

    /** How long one turn waits for a book: also how soon an idle thread notices it must stop. */
    private static final Duration CLAIM_WAIT = Duration.ofSeconds(2);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** Gutenberg's own pause (at most 60 s) plus this stays under the 120 s of a lease. */
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(30);

    private IngestRole() {
    }

    public static BackgroundRole connect(WorkerConfig config, IngestSettings settings,
                                         CoordinationSettings coordination, Connections connections) {
        Clock clock = Clock.systemUTC();
        WorkCoordinator coordinator = new HazelcastWorkCoordinator(connections.hazelcast(), clock,
                coordination.lease(), coordination.maxAttempts());
        IngestBook ingest = new IngestBook(source(settings), new MongoDocumentStore(connections.mongo()),
                config.nodeId(), clock);
        IngestionLoop loop = new IngestionLoop(new IngestFromQueue(coordinator, ingest, config.nodeId(), CLAIM_WAIT),
                settings.threads());
        LOG.info("ingest: {} threads from {}", settings.threads(), ingest.sourceDescription());
        return BackgroundRole.of(loop::start, loop::close);
    }

    private static BookSource source(IngestSettings settings) {
        return switch (settings.source()) {
            case GUTENBERG -> new GutenbergSource(GutenbergSource.DEFAULT_BASE_URL, CONNECT_TIMEOUT, DOWNLOAD_TIMEOUT);
            case LOCAL -> new LocalFileSource(settings.sourceDir().orElseThrow());
        };
    }
}
