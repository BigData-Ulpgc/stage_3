package es.ulpgc.bigdata.core.application.index;

import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.error.DocumentNotReadyException;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.metadata.MetadataParser;
import es.ulpgc.bigdata.core.domain.text.Tokenizer;

import java.util.Objects;
import java.util.Set;

/**
 * Prepares one book for the index: read it from the DocumentStore (only if ready), check its
 * content against the checksum written when it was stored, parse the header into its metadata and
 * tokenize the body into its distinct terms. As in Stage 2, only the body is tokenized: the
 * header is metadata, shown and filtered by, not searched.
 *
 * <p>It writes nothing and knows nothing about queues: {@link IndexFromQueue} writes the batch
 * and moves the tasks. Pure apart from the read, so preparing a book twice gives the same result.
 *
 * <p>Errors: {@link DocumentNotReadyException} (transient: the book is not ready, which should not
 * happen once it is DOWNLOADED), {@link InvalidBookException} (permanent: the stored content does
 * not match its checksum), {@link EmptyBookException} (permanent), and
 * {@code StorageUnavailableException} from the store (an outage).
 */
public final class IndexBook {

    private final DocumentStore store;
    private final Tokenizer tokenizer;
    private final MetadataParser parser = new MetadataParser();

    public IndexBook(DocumentStore store, Tokenizer tokenizer) {
        this.store = Objects.requireNonNull(store, "store");
        this.tokenizer = Objects.requireNonNull(tokenizer, "tokenizer");
    }

    public IndexedBook prepare(BookId id) {
        StoredBook book = store.findReady(id).orElseThrow(() -> new DocumentNotReadyException(id));
        if (!book.matchesContent()) {
            throw new InvalidBookException(id, "its stored content does not match its checksum " + book.sha256());
        }
        Set<String> terms = tokenizer.uniqueTerms(book.body());
        if (terms.isEmpty()) {
            throw new EmptyBookException(id);
        }
        return new IndexedBook(parser.parse(id, book.header()), terms);
    }
}
