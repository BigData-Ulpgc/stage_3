package es.ulpgc.bigdata.worker;

/** The two compared designs (plan §4.3): same core, a different set of index adapters. */
public enum Design {
    /** Complete local copy of the index on every search worker, published as an immutable artifact. */
    A,
    /** Index partitioned in the RAM of the Hazelcast members, query split with the executor. */
    B
}
