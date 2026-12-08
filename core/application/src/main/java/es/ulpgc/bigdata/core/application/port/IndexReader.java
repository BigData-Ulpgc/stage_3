package es.ulpgc.bigdata.core.application.port;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What a search worker reads to answer a query (plan §4.3). Owner: Daniel P. (DP-04, DP-05).
 * Adapters: search-local (design A: the downloaded copy, swapped atomically) and search-hazelcast
 * (design B: per-term lookups sent with the executor to the member that holds each term).
 *
 * <p>The search rules (AND of the terms, filters, paging, ranking) live in the core and are the
 * same for both designs: the reader only returns data of ONE snapshot, so a query never mixes
 * two versions. Both designs answer only with the books of the snapshot's manifest.
 */
public interface IndexReader {

    /** The snapshot being served; empty until the first version is loaded (not ready). */
    Optional<IndexSnapshot> current();

    /**
     * The posting list of each term in {@code snapshot}: the ids of the books that contain it,
     * sorted and without repetitions. A term no book has maps to an empty list; every asked term
     * is in the result.
     *
     * @throws IndexUnavailableException the snapshot cannot be read any more (replaced and
     *                                   dropped, or partitions lost)
     */
    Map<String, List<BookId>> postings(IndexSnapshot snapshot, Set<String> terms);

    /**
     * The metadata of every book of the snapshot, for the results and the filters.
     *
     * @throws IndexUnavailableException as in {@link #postings}
     */
    Map<BookId, BookMetadata> books(IndexSnapshot snapshot);
}
