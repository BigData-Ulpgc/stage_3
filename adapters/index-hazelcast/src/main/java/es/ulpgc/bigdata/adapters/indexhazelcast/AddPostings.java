package es.ulpgc.bigdata.adapters.indexhazelcast;

import com.hazelcast.map.EntryProcessor;

import java.io.Serial;
import java.io.Serializable;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/**
 * Adds book ids to the posting lists of some terms, on the member that owns them: the list never
 * travels, and two indexers adding to the same term at the same time cannot lose each other's ids,
 * because a partition runs its entry processors one after the other.
 *
 * <p>It carries the ids of the terms of ONE partition only (see {@link HazelcastIndexWriter}), so
 * what is sent to each member is just its share of the batch. Backups apply the same processor.
 *
 * <p>The union is idempotent: adding ids that are already there changes nothing, which makes
 * {@link HazelcastIndexWriter#add} safe to retry.
 *
 * <p>Runs inside the Hazelcast members: their classpath needs this jar (deploy/infra/hazelcast.sh).
 */
final class AddPostings implements EntryProcessor<String, int[], Void>, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Term → ids to add, ascending and without repetitions. */
    private final Map<String, int[]> additions;

    AddPostings(Map<String, int[]> additions) {
        this.additions = Objects.requireNonNull(additions, "additions");
    }

    @Override
    public Void process(Map.Entry<String, int[]> entry) {
        int[] add = additions.get(entry.getKey());
        if (add == null || add.length == 0) {
            return null;
        }
        int[] current = entry.getValue();
        int[] merged = current == null ? add : union(current, add);
        if (merged != current) {
            entry.setValue(merged);
        }
        return null;
    }

    /**
     * The sorted union of two ascending lists without repetitions; {@code a} itself (the same
     * array) when {@code b} adds nothing, so the entry is not rewritten.
     */
    static int[] union(int[] a, int[] b) {
        int[] out = new int[a.length + b.length];
        int i = 0;
        int j = 0;
        int n = 0;
        while (i < a.length && j < b.length) {
            if (a[i] < b[j]) {
                out[n++] = a[i++];
            } else if (a[i] > b[j]) {
                out[n++] = b[j++];
            } else {
                out[n++] = a[i++];
                j++;
            }
        }
        while (i < a.length) {
            out[n++] = a[i++];
        }
        while (j < b.length) {
            out[n++] = b[j++];
        }
        return n == a.length ? a : Arrays.copyOf(out, n);
    }
}
