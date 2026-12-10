package es.ulpgc.bigdata.adapters.searchlocal;

import com.mongodb.MongoException;
import com.mongodb.MongoGridFSException;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.gridfs.GridFSBucket;
import com.mongodb.client.gridfs.GridFSBuckets;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import org.bson.types.ObjectId;

import java.io.InputStream;

/**
 * The artifacts in GridFS, bucket {@value #BUCKET}; the location of an artifact is the file id in
 * hexadecimal (docs/index-formats.md). A damaged file (missing chunks) shows up as an
 * IndexUnavailableException, MongoDB not answering as a StorageUnavailableException.
 */
public final class GridFsArtifactStore implements ArtifactStore {

    public static final String BUCKET = "index_artifacts";

    private final GridFSBucket bucket;

    public GridFsArtifactStore(MongoDatabase database) {
        this.bucket = GridFSBuckets.create(database, BUCKET);
    }

    @Override
    public InputStream open(IndexArtifact artifact) {
        if (!ObjectId.isValid(artifact.location())) {
            throw new IndexUnavailableException("'" + artifact.location() + "' is not a GridFS file id");
        }
        try {
            return bucket.openDownloadStream(new ObjectId(artifact.location()));
        } catch (MongoGridFSException e) {
            throw new IndexUnavailableException("artifact " + artifact.location() + " is not in GridFS", e);
        } catch (MongoException e) {
            throw new StorageUnavailableException("MongoDB", e);
        }
    }
}
