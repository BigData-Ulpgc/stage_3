/**
 * Design A writer (DR-08): {@link es.ulpgc.bigdata.adapters.indexlocal.MongoSegmentWriter} keeps the
 * segment of every indexed book in MongoDB, and {@link es.ulpgc.bigdata.adapters.indexlocal.GridFsVersionArtifacts}
 * builds from them the immutable copy of each version, computes its sha256 and stores it in GridFS next to its
 * manifest (docs/index-formats.md).
 * It also holds {@link es.ulpgc.bigdata.adapters.indexlocal.MongoIndexPublisher}, the publisher of the manifests in
 * MongoDB (plan §7.3, DR-07), which design B uses too with {@link es.ulpgc.bigdata.adapters.indexlocal.VersionArtifacts#NONE}.
 * Owner: Daniel Rodríguez. Implements ports of {@code es.ulpgc.bigdata.core.application.port}.
 */
package es.ulpgc.bigdata.adapters.indexlocal;
