package es.ulpgc.bigdata.adapters.indexlocal;

import com.mongodb.MongoException;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.gridfs.GridFSBucket;
import com.mongodb.client.gridfs.GridFSBuckets;
import com.mongodb.client.gridfs.model.GridFSFile;
import com.mongodb.client.gridfs.model.GridFSUploadOptions;
import com.mongodb.client.model.Filters;
import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.bson.Document;
import org.bson.types.ObjectId;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Design A's {@link VersionArtifacts} (DR-08): builds the complete, immutable copy of a version from
 * the segments of its books ({@link MongoSegmentWriter}), and stores it in the GridFS bucket
 * {@value #BUCKET}, where every search worker downloads it and checks its sha256 (DP-04).
 *
 * <p>The holder of the PUBLISHER lease calls it once per publication. It keeps the segments it
 * already read, so a version reads from MongoDB only the books that are new since the previous one;
 * a new holder starts empty and reads them all once. This is safe because a segment never changes:
 * it is computed from the stored book, which is immutable once READY, so rewriting it after a retry
 * gives the same document.
 *
 * <p>The artifacts of versions older than {@link #KEEP_VERSIONS} before the one being stored are
 * deleted, and so are those uploaded for a version number that another publication won: a search
 * worker only downloads the version CURRENT points to, or one of the few before it while it catches
 * up.
 */
public final class GridFsVersionArtifacts implements VersionArtifacts {

    /** The bucket search-local's GridFsArtifactStore reads. */
    public static final String BUCKET = "index_artifacts";
    /** Artifacts of this many versions before the newest are kept, for search workers that lag. */
    static final int KEEP_VERSIONS = 5;

    private static final int READ_CHUNK = 500;

    private final MongoCollection<Document> segments;
    private final GridFSBucket bucket;
    /** The segments read so far, of the books of the last version stored. */
    private final Map<BookId, IndexedBook> known = new HashMap<>();

    public GridFsVersionArtifacts(MongoDatabase database) {
        Objects.requireNonNull(database, "database");
        this.segments = database.getCollection(MongoSegmentWriter.SEGMENTS)
                .withReadConcern(ReadConcern.MAJORITY).withReadPreference(ReadPreference.primary());
        this.bucket = GridFSBuckets.create(database, BUCKET).withWriteConcern(WriteConcern.MAJORITY)
                .withReadConcern(ReadConcern.MAJORITY).withReadPreference(ReadPreference.primary());
    }

    /**
     * @throws IllegalStateException       a book of the version has no segment: it was marked INDEXED
     *                                     without being written, which the indexers never do
     * @throws StorageUnavailableException MongoDB could not be read or written: nothing is published
     */
    @Override
    public synchronized Optional<IndexArtifact> store(long version, SortedSet<BookId> books) {
        try {
            readMissing(books);
            List<IndexedBook> contents = books.stream().map(known::get).toList();
            byte[] artifact = ArtifactFormat.encode(version, contents);
            ObjectId file = bucket.uploadFromStream("v" + version, new ByteArrayInputStream(artifact),
                    new GridFSUploadOptions().metadata(new Document("version", version)
                            .append("books", books.size())));
            deleteOlderThan(version - KEEP_VERSIONS);
            return Optional.of(new IndexArtifact(file.toHexString(), Digests.sha256(artifact), artifact.length));
        } catch (MongoException e) {
            throw new StorageUnavailableException("MongoDB", e);
        }
    }

    /** Reads the segments of the books not yet known, and forgets those that left the version. */
    private void readMissing(SortedSet<BookId> books) {
        known.keySet().retainAll(books);
        List<Integer> missing = books.stream().filter(id -> !known.containsKey(id)).map(BookId::value).toList();
        for (int from = 0; from < missing.size(); from += READ_CHUNK) {
            List<Integer> chunk = missing.subList(from, Math.min(from + READ_CHUNK, missing.size()));
            for (Document segment : segments.find(Filters.in("_id", chunk))) {
                IndexedBook book = MongoSegmentWriter.fromDocument(segment);
                known.put(book.id(), book);
            }
        }
        if (known.size() != books.size()) {
            SortedSet<BookId> lost = new TreeSet<>(books);
            lost.removeAll(known.keySet());
            throw new IllegalStateException("books " + lost + " are in the version but have no segment in "
                    + MongoSegmentWriter.SEGMENTS);
        }
    }

    /** Best effort: an artifact that is not deleted now is deleted by the next publication. */
    private void deleteOlderThan(long version) {
        if (version < 1) {
            return;
        }
        try {
            List<ObjectId> old = new ArrayList<>();
            for (GridFSFile file : bucket.find(Filters.lt("metadata.version", version))) {
                old.add(file.getObjectId());
            }
            old.forEach(bucket::delete);
        } catch (MongoException e) {
            // the new artifact is stored: a failed clean-up must not stop the publication
        }
    }
}
