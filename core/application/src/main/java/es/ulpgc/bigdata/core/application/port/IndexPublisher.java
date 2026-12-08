package es.ulpgc.bigdata.core.application.port;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.StaleTokenException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;

import java.util.Optional;
import java.util.Set;

/**
 * Publishes index versions as immutable manifests (FB-2, plan §7.3). Owner: Daniel R. (DR-07).
 * Adapters: index-local (design A, also builds the version's artifact) and index-hazelcast
 * (design B). Only the holder of the PUBLISHER lease calls it, and every call carries its token.
 *
 * <p>Publishing V+1 is: (1) insert the manifest of V+1, which fails if it exists; (2) move CURRENT
 * from V to V+1 with a compare-and-set that also requires the token not to be older than the
 * newest one seen. If (2) fails, the orphan manifest is ignored: Search only follows CURRENT. A
 * manifest is never modified, so every replica that loads V sees the same books.
 *
 * <p>The store remembers the newest token it has seen. Because a new holder may take the lease
 * and not publish for a while, it must call {@link #fence} right after acquiring it: from then
 * on the old holder's writes are rejected even if the new holder has not published anything.
 */
public interface IndexPublisher {

    /**
     * Publishes a version that contains the current books plus {@code newBooks}, all of them
     * already written with the IndexWriter.
     *
     * @return the new manifest; the current one, unchanged, if every book was already published
     * @throws StaleTokenException a newer PUBLISHER token was seen: nothing was published
     * @throws IllegalArgumentException the token is not a PUBLISHER token
     */
    Manifest publish(Set<BookId> newBooks, FencingToken token);

    /**
     * Records {@code token} as the newest one seen, so older tokens are rejected from now on.
     * Idempotent; a token older than the newest one is rejected.
     *
     * @throws StaleTokenException a newer token was already seen
     */
    void fence(FencingToken token);

    /** The manifest CURRENT points to; {@link Manifest#EMPTY} before the first publication. */
    Manifest current();

    /** A published version, if it exists (version 0 is {@link Manifest#EMPTY}). */
    Optional<Manifest> manifest(long version);
}
