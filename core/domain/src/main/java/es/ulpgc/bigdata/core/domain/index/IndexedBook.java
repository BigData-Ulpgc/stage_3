package es.ulpgc.bigdata.core.domain.index;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;

import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * A book ready to enter the index: its metadata (what Search shows and filters by) and the set of
 * its distinct terms, as the tokenizer produced them. Positions and frequencies are not kept: the
 * search is a boolean AND, the same as in Stages 1 and 2.
 */
public record IndexedBook(BookMetadata metadata, SortedSet<String> terms) {

    public IndexedBook(BookMetadata metadata, Set<String> terms) {
        this(metadata, new TreeSet<>(terms));
    }

    public IndexedBook {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(terms, "terms");
        terms = java.util.Collections.unmodifiableSortedSet(new TreeSet<>(terms));
        if (terms.stream().anyMatch(t -> t == null || t.isEmpty())) {
            throw new IllegalArgumentException("empty term in book " + metadata.id());
        }
    }

    public BookId id() {
        return metadata.id();
    }
}
