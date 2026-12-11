package es.ulpgc.bigdata.adapters.searchhazelcast;

import java.util.Set;

/**
 * What one member did for one query (statement §3.2: which task ran where and what it returned).
 *
 * @param query    number of the query in this worker: the tasks of a query share it
 * @param member   address of the member that ran the task; "client" for a direct read
 * @param terms    the terms it looked up
 * @param postings how many postings it returned
 * @param micros   time until its answer arrived, network included
 * @param fallback the owner had left the cluster: the terms were read directly from the map
 */
public record LookupTrace(long query, String member, Set<String> terms, int postings, long micros,
                          boolean fallback) {

    public LookupTrace {
        terms = Set.copyOf(terms);
    }
}
