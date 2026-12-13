package es.ulpgc.bigdata.core.application.search;

import java.util.Set;

/**
 * Turns the text of {@code q} into the terms to look up. It MUST be the tokenizer of the indexer,
 * or a query would look up terms that were never written. The worker passes the domain tokenizer
 * ({@code tokenizer::uniqueTerms}, DR-05); the use case does not know its rules.
 */
@FunctionalInterface
public interface QueryTokenizer {

    /** The distinct terms of the text, in any order; empty if it has none (only stopwords...). */
    Set<String> uniqueTerms(String text);
}
