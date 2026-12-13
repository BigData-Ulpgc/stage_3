/**
 * The search use case (DP-03): the same rules for design A and design B.
 *
 * <p>{@link es.ulpgc.bigdata.core.application.search.SearchBooks} validates the request
 * ({@link es.ulpgc.bigdata.core.application.search.SearchQuery}), takes ONE snapshot from the
 * {@link es.ulpgc.bigdata.core.application.port.IndexReader} and answers only from it: AND of
 * the terms, filters, order by book id and page. Each answer carries the version and the
 * snapshot digest of that snapshot (FB-2). The two designs differ only in the reader.
 */
package es.ulpgc.bigdata.core.application.search;
