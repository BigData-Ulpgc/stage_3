package es.ulpgc.bigdata.core.domain.book;

import java.util.Arrays;

/**
 * Where the year of a book comes from (Stage 2, unchanged): "Original publication" is the year of
 * the work; "Release date" only the year Gutenberg published the e-book.
 */
public enum YearSource {
    ORIGINAL_PUBLICATION("original_publication"),
    RELEASE_DATE("release_date");

    private final String key;

    YearSource(String key) {
        this.key = key;
    }

    /** The value stored and returned by the API. */
    public String key() {
        return key;
    }

    public static YearSource fromKey(String key) {
        return Arrays.stream(values()).filter(s -> s.key.equals(key)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown year source: " + key));
    }
}
