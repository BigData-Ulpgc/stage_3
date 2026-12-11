package es.ulpgc.bigdata.core.domain.book;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A list of books written as ids and ranges separated by commas: {@code 1-500,1342}. It is how
 * SEED_BOOKS and the integrity check name the books of a run.
 */
public final class BookRanges {

    /** More is a mistake: the scale experiment uses 100,000 books. */
    public static final int MAX_BOOKS = 1_000_000;

    private BookRanges() {
    }

    /**
     * The books, in the order written, without repetitions; empty for a blank text.
     *
     * @throws IllegalArgumentException an item is not an id nor a range, or there are more than
     *                                  {@link #MAX_BOOKS}; the message names the item
     */
    public static List<BookId> parse(String text) {
        Set<BookId> books = new LinkedHashSet<>();
        for (String part : text.split(",")) {
            String item = part.strip();
            if (!item.isEmpty()) {
                addItem(books, item);
            }
        }
        return new ArrayList<>(books);
    }

    private static void addItem(Set<BookId> books, String item) {
        try {
            String[] bounds = item.split("-", -1);
            if (bounds.length > 2) {
                throw new IllegalArgumentException(item);
            }
            int from = Integer.parseInt(bounds[0].strip());
            int to = bounds.length == 2 ? Integer.parseInt(bounds[1].strip()) : from;
            if (to < from || (long) books.size() + to - from + 1 > MAX_BOOKS) {
                throw new IllegalArgumentException(item);
            }
            for (int id = from; id <= to; id++) {
                books.add(new BookId(id));
            }
        } catch (IllegalArgumentException e) {      // also NumberFormatException and an invalid BookId
            throw new IllegalArgumentException("'" + item + "' is not a book id or a range like 1-500"
                    + " (at most " + MAX_BOOKS + " books)", e);
        }
    }
}
