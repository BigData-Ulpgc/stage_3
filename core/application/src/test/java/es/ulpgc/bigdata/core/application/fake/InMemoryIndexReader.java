package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * A reader that serves what {@link #serve} gives it: only the books of the manifest, even if more
 * were written (design B shares one index for every version). Like the real ones, it keeps the
 * previous snapshot readable, so a query that started before a swap can finish.
 */
public final class InMemoryIndexReader implements IndexReader {

    private record Loaded(IndexSnapshot snapshot, Map<String, SortedSet<BookId>> postings,
                          Map<BookId, BookMetadata> books) {
    }

    private volatile Loaded current;
    private volatile Loaded previous;

    /** Loads a version: the manifest and the written books (those outside the manifest are ignored). */
    public synchronized void serve(Manifest manifest, Collection<IndexedBook> written) {
        Map<String, SortedSet<BookId>> postings = new HashMap<>();
        Map<BookId, BookMetadata> books = new TreeMap<>();
        for (IndexedBook book : written) {
            if (manifest.contains(book.id())) {
                books.put(book.id(), book.metadata());
                book.terms().forEach(t -> postings.computeIfAbsent(t, k -> new TreeSet<>()).add(book.id()));
            }
        }
        if (books.size() != manifest.books().size()) {
            throw new IllegalArgumentException("the manifest names books that were not written");
        }
        previous = current;
        current = new Loaded(IndexSnapshot.of(manifest), postings, books);
    }

    @Override
    public Optional<IndexSnapshot> current() {
        Loaded loaded = current;
        return loaded == null ? Optional.empty() : Optional.of(loaded.snapshot);
    }

    @Override
    public Map<String, List<BookId>> postings(IndexSnapshot snapshot, Set<String> terms) {
        Loaded loaded = find(snapshot);
        Map<String, List<BookId>> result = new LinkedHashMap<>();
        for (String term : terms) {
            result.put(term, List.copyOf(loaded.postings.getOrDefault(term, new TreeSet<>())));
        }
        return result;
    }

    @Override
    public Map<BookId, BookMetadata> books(IndexSnapshot snapshot) {
        return Map.copyOf(find(snapshot).books);
    }

    private Loaded find(IndexSnapshot snapshot) {
        for (Loaded loaded : new Loaded[]{current, previous}) {
            if (loaded != null && loaded.snapshot.equals(snapshot)) {
                return loaded;
            }
        }
        throw new IndexUnavailableException("version " + snapshot.version() + " is not loaded");
    }
}
