package es.ulpgc.bigdata.adapters.indexlocal;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;

import java.util.Optional;
import java.util.SortedSet;

/**
 * What a design stores with a version before its manifest is written. Design A builds the
 * complete copy of the version and uploads it (DR-08); design B stores nothing, its index is
 * already in Hazelcast ({@link #NONE}).
 *
 * <p>It runs inside {@link MongoIndexPublisher#publish}, so only the holder of the PUBLISHER lease
 * calls it. It may be called more than once for the same version if another publication wins the
 * race for that number: an artifact that no manifest points to is never read.
 */
@FunctionalInterface
public interface VersionArtifacts {

    /** Design B: the manifest has no artifact. */
    VersionArtifacts NONE = (version, books) -> Optional.empty();

    /**
     * @param version the version being published
     * @param books   all its books
     * @return the stored artifact, to be referenced by the manifest
     */
    Optional<IndexArtifact> store(long version, SortedSet<BookId> books);
}
