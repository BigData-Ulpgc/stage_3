package es.ulpgc.bigdata.core.domain.index;

import es.ulpgc.bigdata.core.domain.Digests;

import java.util.Objects;

/**
 * Design A only: where the complete, immutable copy of an index version is stored, and its
 * checksum. A search worker downloads it, checks the sha256 and only then serves it (plan §4.3).
 *
 * @param location where the artifact is, in the terms of its store (e.g. a GridFS file id)
 */
public record IndexArtifact(String location, String sha256, long bytes) {

    public IndexArtifact {
        Objects.requireNonNull(location, "location");
        if (!Digests.isSha256(sha256)) {
            throw new IllegalArgumentException("not a sha256 digest: " + sha256);
        }
        if (bytes < 0) {
            throw new IllegalArgumentException("negative size: " + bytes);
        }
    }
}
