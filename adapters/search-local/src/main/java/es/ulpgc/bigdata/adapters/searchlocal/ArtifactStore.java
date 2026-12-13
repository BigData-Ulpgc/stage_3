package es.ulpgc.bigdata.adapters.searchlocal;

import es.ulpgc.bigdata.core.domain.index.IndexArtifact;

import java.io.IOException;
import java.io.InputStream;

/** Where the artifacts of the versions are downloaded from: GridFS, or a fake in the tests. */
@FunctionalInterface
public interface ArtifactStore {

    /** The bytes of the artifact, unchecked: the reader verifies them. */
    InputStream open(IndexArtifact artifact) throws IOException;
}
