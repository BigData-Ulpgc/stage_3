package es.ulpgc.bigdata.worker.search;

import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.adapters.searchhazelcast.HazelcastIndexReader;
import es.ulpgc.bigdata.adapters.searchhazelcast.HazelcastIndexReader.Mode;
import es.ulpgc.bigdata.adapters.searchhazelcast.LookupTrace;
import es.ulpgc.bigdata.adapters.searchlocal.GridFsArtifactStore;
import es.ulpgc.bigdata.adapters.searchlocal.LocalIndexReader;
import es.ulpgc.bigdata.adapters.searchlocal.MongoManifests;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.application.search.QueryTokenizer;
import es.ulpgc.bigdata.core.application.search.VersionLoader;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.text.Tokenizer;
import es.ulpgc.bigdata.worker.Connections;
import es.ulpgc.bigdata.worker.Design;
import es.ulpgc.bigdata.worker.WorkerConfig;
import es.ulpgc.bigdata.worker.WorkerSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * What the search role is made of in each design: the only place that knows which adapters.
 *
 * @param manifests the version to serve
 * @param cluster   design B: what is wrong with the Hazelcast cluster, if anything
 * @param resources what the role itself opened and closes at the end (the connections are the worker's)
 */
public record SearchParts(IndexReader reader, VersionLoader loader, Supplier<Manifest> manifests,
                          Optional<Supplier<Optional<String>>> cluster, QueryTokenizer tokenizer, Runnable resources) {

    private static final Logger LOG = LoggerFactory.getLogger(SearchParts.class);
    private static final Duration QUERY_TIMEOUT = Duration.ofSeconds(4);      // less than the gateway's 5 s

    /**
     * The tokenizer of the indexer, so a query looks up exactly the terms that were written. One
     * instance for the whole worker: it is immutable.
     */
    private static final QueryTokenizer QUERY_TOKENIZER = Tokenizer.standard()::uniqueTerms;

    /** What the search role tokenizes queries with, in both designs (also for the tests). */
    static QueryTokenizer queryTokenizer() {
        return QUERY_TOKENIZER;
    }

    /** @param connections shared with the other roles of the worker, which close them */
    public static SearchParts connect(WorkerConfig config, WorkerSettings settings, Connections connections) {
        MongoDatabase database = connections.mongo();
        MongoManifests manifests = new MongoManifests(database);

        if (config.design() == Design.A) {
            LocalIndexReader reader = new LocalIndexReader(new GridFsArtifactStore(database),
                    settings.indexDir().resolve(config.nodeId().value()));
            return new SearchParts(reader, reader, manifests, Optional.empty(), queryTokenizer(), () -> { });
        }
        HazelcastIndexReader reader = new HazelcastIndexReader(connections.hazelcast(),
                settings.remoteRead() ? Mode.REMOTE_READ : Mode.EXECUTOR, QUERY_TIMEOUT, SearchParts::trace);
        return new SearchParts(reader, reader, manifests,
                Optional.of(() -> reader.problem(settings.hzMinMembers())), queryTokenizer(), reader::close);
    }

    /** One line per task of a query (statement 3.2), only with the log level debug: it is per query. */
    private static void trace(LookupTrace task) {
        if (task.fallback()) {
            LOG.warn("lookup {}", task);
        } else {
            LOG.debug("lookup {}", task);
        }
    }
}
