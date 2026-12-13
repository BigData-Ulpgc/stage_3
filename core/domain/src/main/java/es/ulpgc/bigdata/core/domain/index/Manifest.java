package es.ulpgc.bigdata.core.domain.index;

import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;

import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * An index version, published once and never changed (FB-2, plan §7.3). Its book set is the
 * COMPLETE membership of the version, written before CURRENT points to it, so two search replicas
 * that load version V, one before and one after other publications, see exactly the same books:
 * same {@link #booksDigest()}. In Stage 2 the membership of V was derived from the index and a
 * second publisher could still add books to V after it was published.
 *
 * <p>Version 0 is {@link #EMPTY}: the state of a cluster where nothing was published yet.
 *
 * @param token    value of the publisher's fencing token (0 only for {@link #EMPTY})
 * @param artifact design A only: the complete copy of this version
 */
public record Manifest(long version, SortedSet<BookId> books, String booksDigest, long token,
                       NodeId publishedBy, Instant publishedAt, Optional<IndexArtifact> artifact) {

    /** Version 0: nothing published. */
    public static final Manifest EMPTY = new Manifest(0, new TreeSet<>(), digestOf(Collections.emptySet()),
            0, null, Instant.EPOCH, Optional.empty());

    public Manifest {
        Objects.requireNonNull(books, "books");
        Objects.requireNonNull(booksDigest, "booksDigest");
        Objects.requireNonNull(publishedAt, "publishedAt");
        Objects.requireNonNull(artifact, "artifact");
        if (version < 0) {
            throw new IllegalArgumentException("negative version: " + version);
        }
        if (version > 0 && (publishedBy == null || token < 1)) {
            throw new IllegalArgumentException("a published version needs its publisher and token");
        }
        books = Collections.unmodifiableSortedSet(new TreeSet<>(books));
        if (!booksDigest.equals(digestOf(books))) {
            throw new IllegalArgumentException("books_digest does not match the books of version " + version);
        }
    }

    /** A new published version; the digest is computed from the books. */
    public static Manifest published(long version, Collection<BookId> books, long token, NodeId publishedBy,
                                     Instant publishedAt, Optional<IndexArtifact> artifact) {
        return new Manifest(version, new TreeSet<>(books), digestOf(books), token, publishedBy, publishedAt,
                artifact);
    }

    /**
     * The digest of a set of books: sha256 of the sorted ids, one per line. The same set always
     * gives the same digest, whatever the order or the design; it is the snapshot_digest that
     * /health/ready shows.
     */
    public static String digestOf(Collection<BookId> books) {
        String lines = new TreeSet<>(books).stream().map(BookId::toString)
                .collect(Collectors.joining("\n"));
        return Digests.sha256(lines);
    }

    public boolean contains(BookId book) {
        return books.contains(book);
    }
}
