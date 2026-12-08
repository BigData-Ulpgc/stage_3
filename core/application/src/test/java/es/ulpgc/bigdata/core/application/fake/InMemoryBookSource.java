package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.BookNotFoundException;
import es.ulpgc.bigdata.core.domain.error.SourceUnavailableException;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** A source with the texts it was given. {@link #breakFor} simulates a source that is down. */
public final class InMemoryBookSource implements BookSource {

    private final Map<BookId, String> texts = new ConcurrentHashMap<>();
    private final Set<BookId> unavailable = ConcurrentHashMap.newKeySet();

    public InMemoryBookSource(Map<BookId, String> texts) {
        this.texts.putAll(texts);
    }

    public void breakFor(BookId id) {
        unavailable.add(id);
    }

    public void repair(BookId id) {
        unavailable.remove(id);
    }

    @Override
    public String fetch(BookId id) {
        if (unavailable.contains(id)) {
            throw new SourceUnavailableException(id, "simulated outage");
        }
        String text = texts.get(id);
        if (text == null) {
            throw new BookNotFoundException(id);
        }
        return text;
    }
}
