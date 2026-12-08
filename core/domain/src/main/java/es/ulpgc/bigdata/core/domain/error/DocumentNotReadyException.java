package es.ulpgc.bigdata.core.domain.error;

import es.ulpgc.bigdata.core.domain.book.BookId;

/** The book is not in the DocumentStore, or it is but not marked ready yet: an indexer may only take ready books (statement §2.3). TRANSIENT, NOT_READY. */
public final class DocumentNotReadyException extends DomainException {

    private final BookId book;

    public DocumentNotReadyException(BookId book) {
        super("book " + book + " is not ready in the document store");
        this.book = book;
    }

    public DocumentNotReadyException(BookId book, Throwable cause) {
        super("book " + book + " is not ready in the document store", cause);
        this.book = book;
    }

    public BookId book() {
        return book;
    }
}
