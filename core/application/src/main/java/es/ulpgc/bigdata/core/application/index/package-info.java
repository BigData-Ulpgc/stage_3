/**
 * Indexing (plan §4.4, step 3; DR-06): {@link es.ulpgc.bigdata.core.application.index.IndexBook}
 * turns one ready book into its metadata and terms, and
 * {@link es.ulpgc.bigdata.core.application.index.IndexFromQueue} is one turn of an index worker:
 * claim a batch, write it, and only then complete the tasks. Owner: Daniel Rodríguez.
 */
package es.ulpgc.bigdata.core.application.index;
