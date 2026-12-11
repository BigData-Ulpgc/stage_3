package es.ulpgc.bigdata.core.application.port;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.error.DocumentNotReadyException;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;

import java.util.Optional;
import java.util.Set;

/**
 * The downloaded books, reachable from every node (statement §2.3: a newly assigned worker
 * reads what it needs without anybody copying files). Owner: Carlos (CF-05). Adapter:
 * documents-mongo, one document per book in the replica set.
 *
 * <p>A book becomes visible to the indexers in two steps: {@link #save} writes the content and
 * its checksum, {@link #markReady} is the LAST step of an ingestion. Between both a crash leaves
 * a book that nobody indexes and a retry saves again. Every method may throw
 * {@link StorageUnavailableException}.
 */
public interface DocumentStore {

    /**
     * Stores a book, not ready yet. Idempotent: saving the same book again changes nothing. A
     * book that is already ready is immutable: saving it again is ignored.
     *
     * @throws InvalidBookException the book is larger than the store accepts (16 MB for a MongoDB
     *                              document): retrying would give the same result
     */
    void save(StoredBook book);

    /**
     * Makes a saved book visible to the indexers. Idempotent.
     *
     * @throws DocumentNotReadyException the book was never saved
     */
    void markReady(BookId id);

    /** The book, only if it is ready: never a half-stored one. */
    Optional<StoredBook> findReady(BookId id);

    /** The ids of every ready book, without their content: what the integrity check (CF-08) compares. */
    Set<BookId> readyIds();
}
