package es.ulpgc.bigdata.core.domain.index;

import es.ulpgc.bigdata.core.domain.book.BookId;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The books an indexer writes in one go (plan §4.4, step 3). A batch is the unit of retry: if it
 * fails half-way, the whole batch is written again, so writing it must be idempotent. A book
 * appears at most once in a batch.
 */
public record IndexBatch(List<IndexedBook> books) {

    public IndexBatch {
        Objects.requireNonNull(books, "books");
        books = List.copyOf(books);
        Set<BookId> seen = new HashSet<>();
        for (IndexedBook book : books) {
            if (!seen.add(book.id())) {
                throw new IllegalArgumentException("book " + book.id() + " twice in the batch");
            }
        }
    }

    public static IndexBatch of(IndexedBook... books) {
        return new IndexBatch(List.of(books));
    }

    public Set<BookId> ids() {
        return books.stream().map(IndexedBook::id).collect(Collectors.toUnmodifiableSet());
    }

    public boolean isEmpty() {
        return books.isEmpty();
    }
}
