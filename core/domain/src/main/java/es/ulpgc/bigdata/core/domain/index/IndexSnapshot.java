package es.ulpgc.bigdata.core.domain.index;

import java.util.Objects;

/**
 * The index version a search worker is serving, as it reports it in every response and in
 * /health/ready (FB-2): two replicas at the same version must show the same digest.
 */
public record IndexSnapshot(long version, String booksDigest, int bookCount) {

    public IndexSnapshot {
        Objects.requireNonNull(booksDigest, "booksDigest");
        if (version < 0 || bookCount < 0) {
            throw new IllegalArgumentException("negative version or count: " + version + ", " + bookCount);
        }
    }

    public static IndexSnapshot of(Manifest manifest) {
        return new IndexSnapshot(manifest.version(), manifest.booksDigest(), manifest.books().size());
    }
}
