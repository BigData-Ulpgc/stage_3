package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.application.port.IndexWriter;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The written index in memory: every book written, and the posting list of each term. Writing a
 * book again replaces it. {@link #books()} feeds the fake reader in the use-case tests.
 */
public final class InMemoryIndexWriter implements IndexWriter {

    private final Map<BookId, IndexedBook> books = new HashMap<>();
    private final Map<String, SortedSet<BookId>> postings = new HashMap<>();

    @Override
    public synchronized void add(IndexBatch batch) {
        for (IndexedBook book : batch.books()) {
            IndexedBook previous = books.put(book.id(), book);
            if (previous != null) {
                previous.terms().forEach(term -> postings.get(term).remove(book.id()));
            }
            book.terms().forEach(term -> postings.computeIfAbsent(term, t -> new TreeSet<>()).add(book.id()));
        }
    }

    /** The books that contain {@code term}, sorted. */
    public synchronized List<BookId> postings(String term) {
        return List.copyOf(postings.getOrDefault(term, new TreeSet<>()));
    }

    public synchronized Optional<IndexedBook> book(BookId id) {
        return Optional.ofNullable(books.get(id));
    }

    public synchronized List<IndexedBook> books() {
        return List.copyOf(books.values());
    }
}
