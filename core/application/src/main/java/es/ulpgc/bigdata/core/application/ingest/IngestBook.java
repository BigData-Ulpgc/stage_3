package es.ulpgc.bigdata.core.application.ingest;

import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookSplitter;
import es.ulpgc.bigdata.core.domain.book.RawBook;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;

import java.time.Clock;
import java.util.Objects;

/**
 * Ingests one book (plan §4.4, step 2): fetch it from the source, split it, store it with its
 * checksum and, as the LAST step, mark it ready. Only then may an indexer read it, from any node.
 *
 * <p>Idempotent: a book that is already ready is not fetched again, and a crash between
 * {@code save} and {@code markReady} leaves a book nobody indexes, which the retry stores whole.
 * It knows nothing about queues or threads: {@link IngestFromQueue} drives it.
 *
 * <p>Errors (from the ports, untouched): {@code BookNotFoundException} and
 * {@link InvalidBookException} are permanent, {@code SourceUnavailableException} is transient,
 * {@code StorageUnavailableException} is an outage.
 */
public final class IngestBook {

    public enum Outcome {
        /** Fetched now and stored as ready. */
        DOWNLOADED,
        /** It was already ready: nothing was fetched or written. */
        ALREADY_STORED
    }

    private final BookSource source;
    private final DocumentStore store;
    private final NodeId node;
    private final Clock clock;

    /**
     * @param node  the worker that stores the books (provenance, for the node-by-task matrix)
     * @param clock when they were stored
     */
    public IngestBook(BookSource source, DocumentStore store, NodeId node, Clock clock) {
        this.source = Objects.requireNonNull(source, "source");
        this.store = Objects.requireNonNull(store, "store");
        this.node = Objects.requireNonNull(node, "node");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Outcome ingest(BookId id) {
        if (store.findReady(id).isPresent()) {
            return Outcome.ALREADY_STORED;
        }
        RawBook book = BookSplitter.split(id, source.fetch(id)).orElseThrow(() -> new InvalidBookException(id));
        store.save(StoredBook.of(book, node, clock.instant()));
        store.markReady(id);
        return Outcome.DOWNLOADED;
    }

    /** The source in use, for the start-up log. */
    public String sourceDescription() {
        return source.describe();
    }
}
