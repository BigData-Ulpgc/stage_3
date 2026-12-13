package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.error.DocumentNotReadyException;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The document store in a map. */
public final class InMemoryDocumentStore implements DocumentStore {

    private final Map<BookId, StoredBook> books = new HashMap<>();
    private final Set<BookId> ready = new HashSet<>();

    @Override
    public synchronized void save(StoredBook book) {
        if (!ready.contains(book.id())) {
            books.put(book.id(), book);
        }
    }

    @Override
    public synchronized void markReady(BookId id) {
        if (!books.containsKey(id)) {
            throw new DocumentNotReadyException(id);
        }
        ready.add(id);
    }

    @Override
    public synchronized Optional<StoredBook> findReady(BookId id) {
        return ready.contains(id) ? Optional.of(books.get(id)) : Optional.empty();
    }

    @Override
    public synchronized Set<BookId> readyIds() {
        return Set.copyOf(ready);
    }
}
