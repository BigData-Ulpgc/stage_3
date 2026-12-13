package es.ulpgc.bigdata.adapters.searchhazelcast;

import com.hazelcast.cluster.Member;
import com.hazelcast.core.HazelcastException;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.HazelcastInstanceNotActiveException;
import com.hazelcast.core.IExecutorService;
import com.hazelcast.core.MemberLeftException;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.MapPartitionLostListener;
import com.hazelcast.spi.exception.RetryableException;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.application.search.VersionLoader;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.Manifest;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Design B reader (DP-05): the index lives in the memory of the Hazelcast cluster.
 *
 * <ul>
 *   <li>Map {@value #POSTINGS}: term → {@code int[]} of book ids, ascending, without repetitions.</li>
 *   <li>Map {@value #BOOKS}: book id → {@link BookMetadata}.</li>
 * </ul>
 *
 * The maps have no versions. A version is its manifest: a posting of a book outside it is ignored,
 * so every replica that serves V shows the same books whenever it loaded V (FB-2).
 *
 * <p>A query is split: the terms are grouped by the member that owns them, and a task with each
 * group runs there ({@link TermLookup}). This worker joins the answers. {@link Mode#REMOTE_READ}
 * reads the map from here instead (plan §4.3, plan B), to measure one against the other.
 *
 * <p>The metadata of the version is read once, when it loads, and kept in this worker.
 */
public final class HazelcastIndexReader implements IndexReader, VersionLoader, AutoCloseable {

    public static final String POSTINGS = "postings";
    public static final String BOOKS = "books";
    static final String EXECUTOR = "search-lookups";

    /** Where the posting lists of a query are looked up. */
    public enum Mode {
        /** On the member that owns each term. */
        EXECUTOR,
        /** From this worker, with the map's own remote reads. */
        REMOTE_READ
    }

    private record Version(IndexSnapshot snapshot, Map<Integer, BookId> ids, Map<BookId, BookMetadata> books) {
    }

    private record Serving(Version current, Version previous) {
    }

    private final HazelcastInstance hazelcast;
    private final Mode mode;
    private final Duration timeout;
    private final Consumer<LookupTrace> trace;
    private final AtomicLong queries = new AtomicLong();
    private final Map<String, java.util.UUID> listeners = new HashMap<>();
    private volatile Serving serving;
    private volatile String lost;

    /**
     * @param timeout the longest a query waits for the members
     * @param trace   receives what each member did; called in the request's thread
     */
    public HazelcastIndexReader(HazelcastInstance hazelcast, Mode mode, Duration timeout,
                                Consumer<LookupTrace> trace) {
        this.hazelcast = Objects.requireNonNull(hazelcast, "hazelcast");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.trace = Objects.requireNonNull(trace, "trace");
        // A lost partition would look like "no book has this term": a wrong answer, not an error.
        for (String map : List.of(POSTINGS, BOOKS)) {
            listeners.put(map, hazelcast.getMap(map).addPartitionLostListener((MapPartitionLostListener) event ->
                    lost = "partition " + event.getPartitionId() + " of map '" + map + "' was lost"));
        }
    }

    @Override
    public void close() {
        if (hazelcast.getLifecycleService().isRunning()) {
            listeners.forEach((map, id) -> hazelcast.getMap(map).removePartitionLostListener(id));
        }
    }

    /**
     * Why this worker must not get traffic, if something is wrong with the cluster. It says nothing
     * about migrations: they happen when a node leaves, and the answers stay right meanwhile.
     */
    public Optional<String> problem(int minMembers) {
        if (lost != null) {
            return Optional.of(lost);
        }
        try {
            int members = hazelcast.getCluster().getMembers().size();
            return members >= minMembers ? Optional.empty()
                    : Optional.of("hazelcast cluster has " + members + " member(s), needs " + minMembers);
        } catch (HazelcastException | IllegalStateException e) {
            return Optional.of("hazelcast does not answer: " + e.getMessage());
        }
    }

    /** Reads the metadata of the books that the version being served does not have already. */
    @Override
    public synchronized void load(Manifest manifest) {
        Version before = serving == null ? null : serving.current;
        Map<BookId, BookMetadata> books = new HashMap<>();
        Map<Integer, BookId> ids = new HashMap<>();
        Set<Integer> missing = new HashSet<>();
        for (BookId id : manifest.books()) {
            ids.put(id.value(), id);
            BookMetadata known = before == null ? null : before.books.get(id);
            if (known != null) {
                books.put(id, known);
            } else {
                missing.add(id.value());
            }
        }
        if (!missing.isEmpty()) {
            IMap<Integer, BookMetadata> map = hazelcast.getMap(BOOKS);
            onCluster(() -> map.getAll(missing)).forEach((id, book) -> books.put(ids.get(id), book));
        }
        if (books.size() != ids.size()) {
            throw new IndexUnavailableException((ids.size() - books.size()) + " of the " + ids.size()
                    + " books of version " + manifest.version() + " are not in the cluster");
        }
        Version loaded = new Version(IndexSnapshot.of(manifest), ids, Collections.unmodifiableMap(books));
        serving = new Serving(loaded, before);
    }

    @Override
    public Optional<IndexSnapshot> current() {
        Serving now = serving;
        return now == null ? Optional.empty() : Optional.of(now.current.snapshot);
    }

    @Override
    public Map<BookId, BookMetadata> books(IndexSnapshot snapshot) {
        return find(snapshot).books;
    }

    @Override
    public Map<String, List<BookId>> postings(IndexSnapshot snapshot, Set<String> terms) {
        Version version = find(snapshot);
        Map<String, int[]> found = mode == Mode.EXECUTOR ? askOwners(terms) : read(terms, queries.incrementAndGet(), false);
        if (lost != null) {
            throw new IndexUnavailableException(lost);
        }
        Map<String, List<BookId>> result = new LinkedHashMap<>();
        for (String term : terms) {
            List<BookId> list = new ArrayList<>();
            for (int id : found.getOrDefault(term, new int[0])) {
                BookId book = version.ids.get(id);
                if (book != null) {              // null: written, but not in this version
                    list.add(book);
                }
            }
            result.put(term, Collections.unmodifiableList(list));
        }
        return result;
    }

    private record Pending(Member member, List<String> terms, Future<TermLookup.Result> future, long start) {
    }

    private Map<String, int[]> askOwners(Set<String> terms) {
        long query = queries.incrementAndGet();
        Map<Member, List<String>> byOwner = new LinkedHashMap<>();
        Set<String> ownerless = new HashSet<>();
        onCluster(() -> {
            for (String term : terms) {
                Member owner = hazelcast.getPartitionService().getPartition(term).getOwner();
                if (owner == null) {
                    ownerless.add(term);
                } else {
                    byOwner.computeIfAbsent(owner, m -> new ArrayList<>()).add(term);
                }
            }
            return null;
        });

        IExecutorService executor = hazelcast.getExecutorService(EXECUTOR);
        List<Pending> tasks = new ArrayList<>();
        byOwner.forEach((member, group) -> {
            try {
                tasks.add(new Pending(member, group, executor.submitToMember(new TermLookup(group), member),
                        System.nanoTime()));
            } catch (RuntimeException e) {
                if (!hasLeft(e)) {
                    throw failure(e);
                }
                ownerless.addAll(group);
            }
        });

        Map<String, int[]> found = new HashMap<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        for (Pending task : tasks) {
            try {
                TermLookup.Result result = task.future.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                found.putAll(result.postings);
                report(query, result.member, task.terms, result.postings, task.start, false);
            } catch (ExecutionException e) {
                if (!hasLeft(e)) {
                    throw failure(e.getCause() == null ? e : e.getCause());
                }
                ownerless.addAll(task.terms);
            } catch (TimeoutException e) {
                task.future.cancel(true);
                throw new StorageUnavailableException("hazelcast member " + task.member.getAddress(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new StorageUnavailableException("hazelcast (interrupted)", e);
            }
        }
        // The owner left between asking and answering: its backup has the terms, and the map knows where.
        if (!ownerless.isEmpty()) {
            found.putAll(read(ownerless, query, true));
        }
        return found;
    }

    private Map<String, int[]> read(Set<String> terms, long query, boolean fallback) {
        long start = System.nanoTime();
        IMap<String, int[]> map = hazelcast.getMap(POSTINGS);
        Map<String, int[]> found = onCluster(() -> map.getAll(terms));
        report(query, "client", terms, found, start, fallback);
        return found;
    }

    private void report(long query, String member, java.util.Collection<String> terms, Map<String, int[]> found,
                        long start, boolean fallback) {
        trace.accept(new LookupTrace(query, member, Set.copyOf(terms),
                found.values().stream().mapToInt(list -> list.length).sum(),
                (System.nanoTime() - start) / 1_000, fallback));
    }

    private Version find(IndexSnapshot snapshot) {
        Serving now = serving;
        if (now != null && now.current.snapshot.equals(snapshot)) {
            return now.current;
        }
        if (now != null && now.previous != null && now.previous.snapshot.equals(snapshot)) {
            return now.previous;
        }
        throw new IndexUnavailableException("version " + snapshot.version() + " is not loaded");
    }

    private static <T> T onCluster(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (HazelcastException | IllegalStateException e) {
            throw failure(e);
        }
    }

    private static boolean hasLeft(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof MemberLeftException || t instanceof RetryableException) {
                return true;
            }
        }
        return false;
    }

    /** A missing class is a mistake of the deployment: it must not look like an outage that passes. */
    private static RuntimeException failure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ClassNotFoundException) {
                return new IllegalStateException("the Hazelcast members do not have the worker classes ("
                        + t.getMessage() + "): mount the worker jar on them, or use REMOTE_READ", e);
            }
        }
        if (e instanceof HazelcastException || e instanceof HazelcastInstanceNotActiveException
                || e instanceof IllegalStateException) {
            return new StorageUnavailableException("hazelcast", e);
        }
        return e instanceof RuntimeException r ? r : new IllegalStateException(e);
    }
}
