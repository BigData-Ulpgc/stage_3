package es.ulpgc.bigdata.adapters.searchhazelcast;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.HazelcastInstanceAware;
import com.hazelcast.map.IMap;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

/**
 * The part of a query that runs on ONE member: the posting lists of the terms it owns. The
 * member needs this class on its classpath: it is there if Hazelcast runs inside the worker, and
 * a separate member needs the worker jar mounted (ADR R2).
 */
final class TermLookup implements Callable<TermLookup.Result>, HazelcastInstanceAware, Serializable {

    private static final long serialVersionUID = 1L;

    private final ArrayList<String> terms;
    private transient HazelcastInstance hazelcast;

    TermLookup(List<String> terms) {
        this.terms = new ArrayList<>(terms);
    }

    /** What the member found, and which member it was: the one that really ran it. */
    static final class Result implements Serializable {
        private static final long serialVersionUID = 1L;
        final String member;
        final HashMap<String, int[]> postings;

        Result(String member, HashMap<String, int[]> postings) {
            this.member = member;
            this.postings = postings;
        }
    }

    @Override
    public void setHazelcastInstance(HazelcastInstance instance) {
        this.hazelcast = Objects.requireNonNull(instance);
    }

    @Override
    public Result call() {
        IMap<String, int[]> map = hazelcast.getMap(HazelcastIndexReader.POSTINGS);
        HashMap<String, int[]> found = new HashMap<>();
        for (String term : terms) {
            // Local, unless the partition has just moved: then get() follows it, and is still right.
            int[] list = map.get(term);
            if (list != null) {
                found.put(term, list);
            }
        }
        return new Result(hazelcast.getCluster().getLocalMember().getAddress().toString(), found);
    }
}
