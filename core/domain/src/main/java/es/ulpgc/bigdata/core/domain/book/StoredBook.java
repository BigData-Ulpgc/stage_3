package es.ulpgc.bigdata.core.domain.book;

import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;

import java.time.Instant;
import java.util.Objects;

/**
 * A book as the DocumentStore keeps it: its content, the checksum of that content, and which
 * worker stored it and when (evidence for the node-by-task matrix and the reconciler).
 *
 * <p>The checksum is NOT verified by the constructor, so that a corrupted copy can still be
 * represented and reported: call {@link #matchesContent()}.
 */
public record StoredBook(BookId id, String header, String body, String sha256, NodeId storedBy,
                         Instant storedAt) {

    public StoredBook {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(header, "header");
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(storedBy, "storedBy");
        Objects.requireNonNull(storedAt, "storedAt");
    }

    /** The book a worker is about to store, with the checksum of its content. */
    public static StoredBook of(RawBook book, NodeId storedBy, Instant storedAt) {
        return new StoredBook(book.id(), book.header(), book.body(),
                contentDigest(book.header(), book.body()), storedBy, storedAt);
    }

    /**
     * Checksum of a book's content. The NUL separator keeps ("ab", "c") and ("a", "bc") apart;
     * Gutenberg texts never contain it.
     */
    public static String contentDigest(String header, String body) {
        return Digests.sha256(header + '\0' + body);
    }

    /** Does the content still match the checksum written when it was stored? */
    public boolean matchesContent() {
        return sha256.equals(contentDigest(header, body));
    }

    public RawBook raw() {
        return new RawBook(id, header, body);
    }
}
