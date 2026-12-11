package es.ulpgc.bigdata.core.application.integrity;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.task.BookState;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The result of one integrity check.
 *
 * @param unreachable    the store that did not answer; then nothing else was checked
 * @param books          books per state, every state included
 * @param currentVersion the version CURRENT points to (0 if nothing is published)
 * @param currentBooks   books in that version
 * @param contentChecked books whose stored content was checked against its sha256
 */
public record IntegrityReport(Instant checkedAt, Verdict verdict, Optional<String> unreachable,
                              Map<BookState, Integer> books, long currentVersion, int currentBooks,
                              int contentChecked, List<Problem> problems) {

    public enum Verdict {
        /** Every book is where its state says, and nothing is in flight. */
        OK,
        /** Nothing is wrong, but books are still moving through the pipeline. */
        SETTLING,
        /** Data is lost or does not agree between the stores: see the problems. */
        BROKEN,
        /** A store did not answer: nothing can be said about the data. */
        UNREACHABLE
    }

    /** What can be wrong. A broken kind means data lost or inconsistent; the others pass by themselves. */
    public enum Kind {
        LOST(true, "seeded, but the cluster does not know the book"),
        NOT_STORED(true, "DOWNLOADED or later, but there is no ready document"),
        CORRUPT_CONTENT(true, "the stored content does not match its sha256"),
        CORRUPT_MANIFEST(true, "the manifest of CURRENT does not match its books_digest"),
        MISSING_FROM_INDEX(true, "PUBLISHED, but not in the version CURRENT points to"),
        IN_INDEX_WITHOUT_STATE(true, "in the version CURRENT points to, but the cluster does not know it, or it FAILED"),
        REPROCESSING(false, "in the version CURRENT points to, and being processed again: the index still serves it"),
        NOT_MARKED_YET(false, "in the version CURRENT points to, still INDEXED: the publisher marks it next");

        private final boolean broken;
        private final String meaning;

        Kind(boolean broken, String meaning) {
            this.broken = broken;
            this.meaning = meaning;
        }

        public boolean broken() {
            return broken;
        }

        public String meaning() {
            return meaning;
        }
    }

    /**
     * @param count    how many books, exact
     * @param examples the first of them, ascending, at most {@link CheckIntegrity#MAX_LISTED}
     */
    public record Problem(Kind kind, int count, List<BookId> examples) {

        public Problem {
            Objects.requireNonNull(kind, "kind");
            examples = List.copyOf(examples);
        }
    }

    public IntegrityReport {
        Objects.requireNonNull(checkedAt, "checkedAt");
        Objects.requireNonNull(verdict, "verdict");
        Objects.requireNonNull(unreachable, "unreachable");
        EnumMap<BookState, Integer> inOrder = new EnumMap<>(BookState.class);   // the order of the pipeline
        inOrder.putAll(books);
        books = Collections.unmodifiableMap(inOrder);
        problems = List.copyOf(problems);
    }

    static IntegrityReport unreachable(Instant checkedAt, String store) {
        return new IntegrityReport(checkedAt, Verdict.UNREACHABLE, Optional.of(store), Map.of(),
                0, 0, 0, List.of());
    }
}
