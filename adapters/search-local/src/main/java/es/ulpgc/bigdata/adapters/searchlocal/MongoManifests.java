package es.ulpgc.bigdata.adapters.searchlocal;

import com.mongodb.MongoException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.bson.Document;

import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Reads the current manifest from MongoDB in the format of plan §7.3 ({@code index_meta} and
 * {@code index_manifests}), for the search workers of both designs. It never writes: publishing
 * is IndexPublisher's, and its {@code current()} can replace this class when DR-07 is merged.
 *
 * <p>A manifest never changes, so it is only read again when CURRENT moves: the poll costs one
 * small read and not the list of every book.
 */
public final class MongoManifests implements Supplier<Manifest> {

    private final MongoCollection<Document> meta;
    private final MongoCollection<Document> manifests;
    private volatile Manifest last = Manifest.EMPTY;

    public MongoManifests(MongoDatabase database) {
        Objects.requireNonNull(database, "database");
        this.meta = database.getCollection("index_meta");
        this.manifests = database.getCollection("index_manifests");
    }

    @Override
    public Manifest get() {
        try {
            Document current = meta.find(Filters.eq("_id", "CURRENT")).first();
            if (current == null) {
                return Manifest.EMPTY;
            }
            long version = number(current, "version");
            Manifest known = last;
            if (known.version() != version) {
                Document found = manifests.find(Filters.eq("_id", version)).first();
                if (found == null) {
                    throw new IndexUnavailableException("CURRENT is version " + version + ", which has no manifest");
                }
                known = manifest(version, found);
                last = known;
            }
            return known;
        } catch (MongoException e) {
            throw new StorageUnavailableException("MongoDB", e);
        }
    }

    private static Manifest manifest(long version, Document m) {
        try {
            List<BookId> books = m.getList("books", Number.class).stream().map(id -> new BookId(id.intValue())).toList();
            Document artifact = m.get("artifact", Document.class);
            Object at = m.get("published_at");
            Manifest manifest = Manifest.published(version, books, number(m, "token"),
                    new NodeId(m.getString("published_by")),
                    at instanceof Date date ? date.toInstant() : java.time.Instant.parse((String) at),
                    Optional.ofNullable(artifact).map(a -> new IndexArtifact(a.get("file_id").toString(),
                            a.getString("sha256"), number(a, "bytes"))));
            if (!manifest.booksDigest().equals(m.getString("books_digest"))) {
                throw new IndexUnavailableException("the books of version " + version + " do not match its digest");
            }
            return manifest;
        } catch (IllegalArgumentException | NullPointerException | ClassCastException
                 | java.time.format.DateTimeParseException e) {
            throw new IndexUnavailableException("malformed manifest of version " + version, e);
        }
    }

    private static long number(Document document, String field) {
        return document.get(field, Number.class).longValue();
    }
}
