package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.StaleTokenException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** Immutable manifests and CURRENT in memory, with the newest token seen (FB-2). */
public final class InMemoryIndexPublisher implements IndexPublisher {

    private final Clock clock;
    private final Map<Long, Manifest> manifests = new HashMap<>();
    private long current;
    private long newestToken;

    public InMemoryIndexPublisher(Clock clock) {
        this.clock = clock;
        manifests.put(0L, Manifest.EMPTY);
    }

    @Override
    public synchronized Manifest publish(Set<BookId> newBooks, FencingToken token) {
        accept(token);
        Manifest base = manifests.get(current);
        if (base.books().containsAll(newBooks)) {
            return base;
        }
        TreeSet<BookId> books = new TreeSet<>(base.books());
        books.addAll(newBooks);
        Manifest next = Manifest.published(current + 1, books, token.value(), token.holder(), clock.instant(),
                Optional.empty());
        manifests.put(next.version(), next);    // insert-only: version current + 1 never existed
        current = next.version();
        return next;
    }

    @Override
    public synchronized void fence(FencingToken token) {
        accept(token);
    }

    @Override
    public synchronized Manifest current() {
        return manifests.get(current);
    }

    @Override
    public synchronized Optional<Manifest> manifest(long version) {
        return Optional.ofNullable(manifests.get(version));
    }

    private void accept(FencingToken token) {
        token.requireRole(LeaseRole.PUBLISHER);
        if (token.value() < newestToken) {
            throw new StaleTokenException(token, newestToken);
        }
        newestToken = token.value();
    }
}
