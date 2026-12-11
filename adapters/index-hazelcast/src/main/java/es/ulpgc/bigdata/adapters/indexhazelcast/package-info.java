/**
 * Design B writer (DR-09): {@link es.ulpgc.bigdata.adapters.indexhazelcast.HazelcastIndexWriter} keeps the posting lists
 * in a Hazelcast IMap, partitioned by term, with a backup on another machine, and the metadata of the books in another
 * (docs/index-formats.md). Its entry processor runs inside the members, which mount this module's jar.
 * Owner: Daniel Rodríguez. Implements ports of {@code es.ulpgc.bigdata.core.application.port}.
 */
package es.ulpgc.bigdata.adapters.indexhazelcast;
