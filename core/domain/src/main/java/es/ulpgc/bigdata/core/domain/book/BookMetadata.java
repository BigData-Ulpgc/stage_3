package es.ulpgc.bigdata.core.domain.book;

import java.util.Objects;

/**
 * What Search shows and filters by (Stage 2's BookMetadata without the datalake paths, which
 * disappear with the datalake by ranges). Any field but the id may be unknown (null): the parser
 * leaves a field null when the header does not have it or it is empty (FB-1).
 */
public record BookMetadata(BookId id, String title, String author, String language, Integer year,
                           YearSource yearSource, String releaseDate) {

    public BookMetadata {
        Objects.requireNonNull(id, "id");
        if ((year == null) != (yearSource == null)) {
            throw new IllegalArgumentException("year and yearSource go together: year=" + year
                    + ", yearSource=" + yearSource);
        }
    }
}
