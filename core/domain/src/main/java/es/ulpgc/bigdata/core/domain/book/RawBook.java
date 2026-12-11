package es.ulpgc.bigdata.core.domain.book;

import java.util.Objects;

/** A downloaded book split into its Gutenberg header (metadata) and its body (the text). */
public record RawBook(BookId id, String header, String body) {

    public RawBook {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(header, "header");
        Objects.requireNonNull(body, "body");
    }
}
