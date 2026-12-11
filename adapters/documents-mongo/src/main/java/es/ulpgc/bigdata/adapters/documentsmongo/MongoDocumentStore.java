package es.ulpgc.bigdata.adapters.documentsmongo;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoException;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReplaceOptions;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.error.DocumentNotReadyException;
import es.ulpgc.bigdata.core.domain.error.InvalidBookException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import org.bson.BsonMaximumSizeExceededException;
import org.bson.Document;
import org.bson.conversions.Bson;

import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.ne;
import static com.mongodb.client.model.Updates.set;
import static es.ulpgc.bigdata.adapters.documentsmongo.BookDocuments.ID;
import static es.ulpgc.bigdata.adapters.documentsmongo.BookDocuments.READY;

/**
 * The downloaded books in the MongoDB replica set, one document per book ({@link BookDocuments}),
 * so any worker of any machine reads them without copying files (statement §2.3).
 *
 * <ul>
 *   <li>{@code save} is ONE conditional write: it replaces the document only while it is not
 *       ready. On a ready book the filter matches nothing, the upsert collides with the existing
 *       {@code _id}, and that duplicate key means "ready, so immutable": the save is ignored.</li>
 *   <li>Writes and reads use the majority, so a book marked ready survives the election of a new
 *       primary and nobody reads one that is later rolled back.</li>
 *   <li>Errors: a book over the 16 MB of a document is {@link InvalidBookException} (permanent);
 *       any other failure of MongoDB is {@link StorageUnavailableException} (an outage).</li>
 * </ul>
 *
 * <p>Thread-safe: the driver's collection is.
 */
public final class MongoDocumentStore implements DocumentStore {

    public static final String COLLECTION = "documents";

    private static final ReplaceOptions UPSERT = new ReplaceOptions().upsert(true);

    private final MongoCollection<Document> documents;

    public MongoDocumentStore(MongoDatabase database) {
        this.documents = Objects.requireNonNull(database, "database").getCollection(COLLECTION)
                .withWriteConcern(WriteConcern.MAJORITY)
                .withReadConcern(ReadConcern.MAJORITY);
    }

    @Override
    public void save(StoredBook book) {
        guarded(book.id(), () -> replaceUnlessReady(book));
    }

    @Override
    public void markReady(BookId id) {
        long matched = guarded(id, () -> documents.updateOne(byId(id), set(READY, true)).getMatchedCount());
        if (matched == 0) {
            throw new DocumentNotReadyException(id);
        }
    }

    @Override
    public Optional<StoredBook> findReady(BookId id) {
        Document found = guarded(id, () -> documents.find(and(byId(id), eq(READY, true))).first());
        return Optional.ofNullable(found).map(BookDocuments::toStoredBook);
    }

    @Override
    public Set<BookId> readyIds() {
        return guarded(() -> {
            Set<BookId> ids = new HashSet<>();
            documents.find(eq(READY, true)).projection(Projections.include(ID))
                    .forEach(document -> ids.add(new BookId(document.getInteger(ID))));
            return ids;
        });
    }

    private void replaceUnlessReady(StoredBook book) {
        try {
            documents.replaceOne(and(byId(book.id()), ne(READY, true)), BookDocuments.notReady(book), UPSERT);
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                throw e;
            }
            // the book is already ready, so it is immutable: this save changes nothing
        }
    }

    private static Bson byId(BookId id) {
        return eq(ID, id.value());
    }

    private static void guarded(BookId id, Runnable operation) {
        guarded(id, () -> {
            operation.run();
            return null;
        });
    }

    /** The errors of the port for an operation on one book: a book too large is permanent. */
    private static <T> T guarded(BookId id, Supplier<T> operation) {
        try {
            return guarded(operation);
        } catch (BsonMaximumSizeExceededException e) {
            throw new InvalidBookException(id, "larger than the 16 MB of a MongoDB document");
        }
    }

    /** The one place where a MongoDB that does not answer becomes the outage of the port. */
    private static <T> T guarded(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (MongoException e) {
            throw new StorageUnavailableException("document store (MongoDB)", e);
        }
    }
}
