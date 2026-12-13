package es.ulpgc.bigdata.adapters.documentsmongo;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import org.bson.Document;

import java.util.Date;

/**
 * The format of one book in the collection {@value MongoDocumentStore#COLLECTION}:
 *
 * <pre>
 *   {_id: 1342, header: "...", body: "...", sha256: "sha256:...",
 *    stored_by: "lab-pc07", stored_at: ISODate(...), ready: true}
 * </pre>
 *
 * The book id is the {@code _id}, so a book is one document and every write on it is atomic.
 * {@code stored_at} keeps milliseconds, what a MongoDB date holds.
 */
final class BookDocuments {

    static final String ID = "_id";
    static final String HEADER = "header";
    static final String BODY = "body";
    static final String SHA256 = "sha256";
    static final String STORED_BY = "stored_by";
    static final String STORED_AT = "stored_at";
    static final String READY = "ready";

    private BookDocuments() {
    }

    /** A book as {@code save} writes it: never ready yet. */
    static Document notReady(StoredBook book) {
        return new Document(ID, book.id().value())
                .append(HEADER, book.header())
                .append(BODY, book.body())
                .append(SHA256, book.sha256())
                .append(STORED_BY, book.storedBy().value())
                .append(STORED_AT, Date.from(book.storedAt()))
                .append(READY, false);
    }

    static StoredBook toStoredBook(Document document) {
        return new StoredBook(
                new BookId(document.getInteger(ID)),
                document.getString(HEADER),
                document.getString(BODY),
                document.getString(SHA256),
                new NodeId(document.getString(STORED_BY)),
                document.getDate(STORED_AT).toInstant());
    }
}
