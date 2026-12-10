package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.domain.book.BookMetadata;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * A validated {@code GET /search} (api/search-openapi.yaml). {@link #parse} is the only way to get
 * one, and it checks every rule, so the search never sees an invalid value. The rules and the
 * messages are those of Stage 2 (SearchQuery of search-service), so the answers do not change.
 *
 * @param q        the q parameter as received (echoed in the response)
 * @param terms    the terms of q after the indexer's tokenizer
 * @param author   the author filter as received, or null
 * @param language ISO 639-1 code, or null
 * @param year     4-digit year, or null
 */
public record SearchQuery(String q, Set<String> terms, String author, String language, Integer year,
                          int offset, int limit) {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;
    public static final int MAX_Q_LENGTH = 200;
    public static final int MAX_AUTHOR_LENGTH = 100;

    /** The language codes the metadata parser produces (Stage 2's LanguageCodes); any other is a 400. */
    public static final SortedSet<String> LANGUAGES = java.util.Collections.unmodifiableSortedSet(new TreeSet<>(
            List.of("da", "de", "el", "en", "eo", "es", "fi", "fr", "it", "la", "nl", "pt", "ru", "sv", "zh")));

    public SearchQuery {
        Objects.requireNonNull(q, "q");
        terms = Set.copyOf(terms);
        if (terms.isEmpty()) {
            throw new IllegalArgumentException("a query needs at least one term");
        }
        if (offset < 0 || limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("offset " + offset + " or limit " + limit + " out of range");
        }
    }

    /**
     * Validates the parameters in the order of the contract; the first invalid one is reported.
     * Unknown parameters are ignored; a repeated parameter counts with its first value.
     *
     * @throws InvalidQueryException 400, with the parameter in {@code field}
     */
    public static SearchQuery parse(Map<String, List<String>> params, QueryTokenizer tokenizer) {
        Objects.requireNonNull(params, "params");
        Objects.requireNonNull(tokenizer, "tokenizer");
        String q = first(params, "q");
        if (q == null || q.isBlank()) {
            throw InvalidQueryException.missing("q");
        }
        if (q.length() > MAX_Q_LENGTH) {
            throw InvalidQueryException.invalid("q", "q must be at most " + MAX_Q_LENGTH + " characters");
        }
        Set<String> terms = tokenizer.uniqueTerms(q);
        if (terms.isEmpty()) {
            throw InvalidQueryException.invalid("q",
                    "q has no searchable terms (only stopwords or 1-character words)");
        }

        String author = first(params, "author");
        if (author != null && (author.isBlank() || author.length() > MAX_AUTHOR_LENGTH)) {
            throw InvalidQueryException.invalid("author",
                    "author must have between 1 and " + MAX_AUTHOR_LENGTH + " characters");
        }

        String language = first(params, "language");
        if (language != null && !LANGUAGES.contains(language)) {
            throw InvalidQueryException.invalid("language",
                    "language must be one of: " + String.join(", ", LANGUAGES));
        }

        Integer year = null;
        String yearText = first(params, "year");
        if (yearText != null) {
            year = integerIn(yearText, 1000, 9999);
            if (year == null) {
                throw InvalidQueryException.invalid("year", "year must be a 4-digit year");
            }
        }

        int offset = 0;
        String offsetText = first(params, "offset");
        if (offsetText != null) {
            Integer value = integerIn(offsetText, 0, Integer.MAX_VALUE);
            if (value == null) {
                throw InvalidQueryException.invalid("offset", "offset must be an integer >= 0");
            }
            offset = value;
        }

        int limit = DEFAULT_LIMIT;
        String limitText = first(params, "limit");
        if (limitText != null) {
            Integer value = integerIn(limitText, 1, MAX_LIMIT);
            if (value == null) {
                throw InvalidQueryException.invalid("limit", "limit must be an integer between 1 and " + MAX_LIMIT);
            }
            limit = value;
        }
        return new SearchQuery(q, terms, author, language, year, offset, limit);
    }

    /** Do the metadata of a book pass every filter (AND)? The author is a case-insensitive substring. */
    public boolean accepts(BookMetadata book) {
        if (author != null) {
            String wanted = author.strip().toLowerCase(Locale.ROOT);
            if (book.author() == null || !book.author().toLowerCase(Locale.ROOT).contains(wanted)) {
                return false;
            }
        }
        if (language != null && !language.equals(book.language())) {
            return false;
        }
        return year == null || year.equals(book.year());
    }

    private static String first(Map<String, List<String>> params, String name) {
        List<String> values = params.get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    /** The text as an int in [min, max], or null if it is not one ("abc", "1e3", "-1"...). */
    private static Integer integerIn(String text, int min, int max) {
        try {
            int value = Integer.parseInt(text.strip());
            return value >= min && value <= max ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
