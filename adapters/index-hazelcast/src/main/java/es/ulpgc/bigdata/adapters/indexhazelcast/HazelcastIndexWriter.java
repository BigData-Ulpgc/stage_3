package es.ulpgc.bigdata.adapters.indexhazelcast;

import com.hazelcast.core.HazelcastException;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.HazelcastInstanceNotActiveException;
import com.hazelcast.map.IMap;
import com.hazelcast.partition.PartitionService;
import es.ulpgc.bigdata.core.application.port.IndexWriter;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Design B's {@link IndexWriter} (DR-09): the two maps of docs/index-formats.md, which search-hazelcast's
 * HazelcastIndexReader reads.
 *
 * <ul>
 *   <li>{@value #BOOKS}: book id ({@code Integer}) → {@link BookMetadata}.</li>
 *   <li>{@value #POSTINGS}: term → {@code int[]} of book ids, ascending, without repetitions. The map
 *       is partitioned by term, and each list only grows: the ids of a batch are merged into it on
 *       the member that owns the term ({@link AddPostings}).</li>
 * </ul>
 *
 * <p>The maps have no versions: what is written is invisible until a manifest that contains the
 * book is published, because the reader ignores the ids of books outside the version it serves.
 *
 * <p>The batch is sent with one call per partition that it touches, all of them at the same time,
 * and {@link #add} returns when every member (and, with the default synchronous backup, its backup)
 * has applied its share. If anything fails, part of the batch may be written; writing it again is
 * harmless, since metadata is replaced and ids are merged.
 *
 * <p>Both maps need at least one backup on another machine, so that killing a member loses nothing:
 * Hazelcast's default is one synchronous backup, and with one member per machine it is always on
 * another machine (plan §4.3). That holds once the cluster is safe (every backup in sync, no
 * migrations): a member that dies while partitions are still moving, for example just after another
 * member joined or left, can take postings with it. The failure tests kill one member at a time, and
 * only when the cluster is safe again.
 */
public final class HazelcastIndexWriter implements IndexWriter {

    /** Same names as search-hazelcast's HazelcastIndexReader; apps/worker checks they match. */
    public static final String POSTINGS = "postings";
    public static final String BOOKS = "books";

    private final HazelcastInstance hazelcast;
    private final Duration timeout;

    /**
     * @param hazelcast a client of the cluster, or a member
     * @param timeout   the longest a batch waits for the members before it is retried
     */
    public HazelcastIndexWriter(HazelcastInstance hazelcast, Duration timeout) {
        this.hazelcast = Objects.requireNonNull(hazelcast, "hazelcast");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("the timeout must be positive: " + timeout);
        }
    }

    @Override
    public void add(IndexBatch batch) {
        if (batch.isEmpty()) {
            return;
        }
        List<CompletableFuture<?>> pending = new ArrayList<>();
        try {
            IMap<Integer, BookMetadata> books = hazelcast.getMap(BOOKS);
            IMap<String, int[]> postings = hazelcast.getMap(POSTINGS);

            Map<Integer, BookMetadata> metadata = new HashMap<>();
            batch.books().forEach(book -> metadata.put(book.id().value(), book.metadata()));
            pending.add(books.putAllAsync(metadata).toCompletableFuture());

            for (Map<String, int[]> share : byPartition(postingsOf(batch)).values()) {
                pending.add(postings.submitToKeys(share.keySet(), new AddPostings(share)).toCompletableFuture());
            }
            CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            throw failure(e.getCause() == null ? e : e.getCause());
        } catch (TimeoutException e) {
            pending.forEach(future -> future.cancel(true));
            throw new StorageUnavailableException("hazelcast (no answer in " + timeout.toMillis() + " ms)", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageUnavailableException("hazelcast (interrupted)", e);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    /** Term → the ids of the batch's books that contain it, ascending. */
    static Map<String, int[]> postingsOf(IndexBatch batch) {
        Map<String, SortedSet<Integer>> byTerm = new TreeMap<>();
        for (IndexedBook book : batch.books()) {
            for (String term : book.terms()) {
                byTerm.computeIfAbsent(term, t -> new TreeSet<>()).add(book.id().value());
            }
        }
        Map<String, int[]> postings = new HashMap<>();
        byTerm.forEach((term, ids) -> postings.put(term, ids.stream().mapToInt(Integer::intValue).toArray()));
        return postings;
    }

    /** Each member gets only the terms it owns: one entry-processor call per partition. */
    private Map<Integer, Map<String, int[]>> byPartition(Map<String, int[]> postings) {
        PartitionService partitions = hazelcast.getPartitionService();
        Map<Integer, Map<String, int[]>> shares = new HashMap<>();
        postings.forEach((term, ids) -> shares
                .computeIfAbsent(partitions.getPartition(term).getPartitionId(), p -> new HashMap<>())
                .put(term, ids));
        return shares;
    }

    /** A missing class is a mistake of the deployment: it must not look like an outage that passes. */
    private static RuntimeException failure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ClassNotFoundException) {
                return new IllegalStateException("the Hazelcast members do not have the index-hazelcast classes ("
                        + t.getMessage() + "): mount adapter-index-hazelcast.jar on them (deploy/infra/hazelcast.sh)", e);
            }
        }
        if (e instanceof HazelcastException || e instanceof HazelcastInstanceNotActiveException
                || e instanceof IllegalStateException) {
            return new StorageUnavailableException("hazelcast", e);
        }
        return e instanceof RuntimeException r ? r : new IllegalStateException(e);
    }
}
