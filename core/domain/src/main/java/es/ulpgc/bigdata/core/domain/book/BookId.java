package es.ulpgc.bigdata.core.domain.book;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A Project Gutenberg book id, from 1 to 999,999,999 (the rule of Stage 2's BookIds). Ordered by
 * value: posting lists and manifests keep their ids sorted.
 */
public record BookId(int value) implements Comparable<BookId> {

    public static final int MAX = 999_999_999;

    /** Canonical text: no sign, no leading zeros, at most 9 digits. */
    private static final Pattern CANONICAL = Pattern.compile("[1-9][0-9]{0,8}");

    public BookId {
        if (value < 1 || value > MAX) {
            throw new IllegalArgumentException("book id out of range 1.." + MAX + ": " + value);
        }
    }

    /** Parses the canonical text of an id; empty for anything else ("007", "-1", "1e3", null...). */
    public static Optional<BookId> parse(String text) {
        if (text == null || !CANONICAL.matcher(text).matches()) {
            return Optional.empty();
        }
        return Optional.of(new BookId(Integer.parseInt(text)));
    }

    @Override
    public int compareTo(BookId other) {
        return Integer.compare(value, other.value);
    }

    @Override
    public String toString() {
        return Integer.toString(value);
    }
}
