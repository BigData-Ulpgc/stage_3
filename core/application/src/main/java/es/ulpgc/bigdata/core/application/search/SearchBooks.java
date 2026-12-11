package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The three public search routes (api/search-openapi.yaml), the same for design A and B (DP-03).
 *
 * <p>Every call validates first (400 before touching the index), then takes ONE snapshot from
 * the reader and uses only that one, so an answer never mixes two versions; it returns that
 * snapshot with the answer, for {@code index_version} and {@code snapshot_digest} (FB-2).
 *
 * <p>The metadata of a version and its filter values are read once per version and kept until
 * the reader serves another one: a version never changes, and in design B reading every book
 * on each query would read the whole map of Hazelcast.
 *
 * <p>Search, per query:
 * <ol>
 *   <li>the posting list of each term, from the reader;</li>
 *   <li>AND: walk the SHORTEST list and keep an id only if every other list has it (binary
 *       search), so the cost follows the rarest term;</li>
 *   <li>only the books of the snapshot (its manifest), then the filters;</li>
 *   <li>ascending book id over ALL the matches, then the page: the order of the contract, which
 *       lets the answers of A and B be compared byte by byte.</li>
 * </ol>
 *
 * <p>Thread-safe: no mutable state but the cache, swapped as one immutable value.
 *
 * <p>Errors: {@link InvalidQueryException} (400), {@link BookNotPublishedException} (404),
 * {@link IndexNotReadyException} (503 INDEX_NOT_READY), and from the reader
 * {@code IndexUnavailableException} and {@code StorageUnavailableException} (503).
 */
public final class SearchBooks {

    private final IndexReader reader;
    private final QueryTokenizer tokenizer;
    private volatile VersionView cached;

    public SearchBooks(IndexReader reader, QueryTokenizer tokenizer) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.tokenizer = Objects.requireNonNull(tokenizer, "tokenizer");
    }

    /** All the matches counted in {@code total}; only the page [offset, offset + limit) returned. */
    public record SearchResult(IndexSnapshot snapshot, SearchQuery query, int total, List<BookMetadata> page) {
        public SearchResult {
            page = List.copyOf(page);
        }
    }

    /** One book of the served version. */
    public record BookResult(IndexSnapshot snapshot, BookMetadata book) {
    }

    /** How many books of the version have one language. */
    public record LanguageCount(String code, int books) {
    }

    /** The filter values of a version: languages most frequent first (ties by code), and years. */
    public record FilterValues(IndexSnapshot snapshot, int books, List<LanguageCount> languages,
                               Integer minYear, Integer maxYear) {
        public FilterValues {
            languages = List.copyOf(languages);
        }
    }

    /** The snapshot being served, if any: for the headers of an answer that failed. */
    public Optional<IndexSnapshot> currentSnapshot() {
        return reader.current();
    }

    /** {@code GET /search}: {@code params} are the decoded query parameters, as received. */
    public SearchResult search(Map<String, List<String>> params) {
        SearchQuery query = SearchQuery.parse(params, tokenizer);
        return search(query);
    }

    /** The same with a query already validated. */
    public SearchResult search(SearchQuery query) {
        Objects.requireNonNull(query, "query");
        VersionView view = view();
        Map<String, List<BookId>> lists = reader.postings(view.snapshot, query.terms());

        List<List<BookId>> byLength = new ArrayList<>(query.terms().size());
        for (String term : query.terms()) {
            List<BookId> list = lists.get(term);
            if (list == null || list.isEmpty()) {
                return new SearchResult(view.snapshot, query, 0, List.of());   // AND with an empty list
            }
            byLength.add(list);
        }
        byLength.sort(Comparator.comparingInt(List::size));

        List<BookMetadata> matches = new ArrayList<>();
        candidates:
        for (BookId id : byLength.get(0)) {
            for (int i = 1; i < byLength.size(); i++) {
                if (Collections.binarySearch(byLength.get(i), id) < 0) {
                    continue candidates;
                }
            }
            BookMetadata book = view.books.get(id);     // null: written but not in this version
            if (book != null && query.accepts(book)) {
                matches.add(book);
            }
        }
        matches.sort(Comparator.comparing(BookMetadata::id));
        int from = Math.min(query.offset(), matches.size());
        int to = (int) Math.min((long) from + query.limit(), matches.size());
        return new SearchResult(view.snapshot, query, matches.size(), matches.subList(from, to));
    }

    /** {@code GET /books/{book_id}}: {@code bookId} as it came in the path. */
    public BookResult book(String bookId) {
        BookId id = BookId.parse(bookId).orElseThrow(() -> InvalidQueryException.invalid("book_id",
                "book_id must be a positive integer (1 to " + BookId.MAX + ", digits only)"));
        VersionView view = view();
        BookMetadata book = view.books.get(id);
        if (book == null) {
            throw new BookNotPublishedException(id, view.snapshot.version());
        }
        return new BookResult(view.snapshot, book);
    }

    /** {@code GET /search/filters}: computed once per version. */
    public FilterValues filters() {
        return view().filters;
    }

    /** The view of the version being served: from the cache, or read now if the version changed. */
    private VersionView view() {
        IndexSnapshot snapshot = reader.current().orElseThrow(IndexNotReadyException::new);
        VersionView view = cached;
        if (view == null || !view.snapshot.equals(snapshot)) {
            view = VersionView.read(reader, snapshot);   // two threads may both read it: same result
            cached = view;
        }
        return view;
    }

    /** What a version shows: its books and its filter values. Immutable. */
    private record VersionView(IndexSnapshot snapshot, Map<BookId, BookMetadata> books, FilterValues filters) {

        static VersionView read(IndexReader reader, IndexSnapshot snapshot) {
            Map<BookId, BookMetadata> books = Map.copyOf(reader.books(snapshot));
            Map<String, Integer> perLanguage = new HashMap<>();
            Integer minYear = null;
            Integer maxYear = null;
            for (BookMetadata book : books.values()) {
                if (book.language() != null) {
                    perLanguage.merge(book.language(), 1, Integer::sum);
                }
                if (book.year() != null) {
                    minYear = minYear == null ? book.year() : Math.min(minYear, book.year());
                    maxYear = maxYear == null ? book.year() : Math.max(maxYear, book.year());
                }
            }
            List<LanguageCount> languages = new ArrayList<>();
            perLanguage.forEach((code, count) -> languages.add(new LanguageCount(code, count)));
            languages.sort(Comparator.comparingInt(LanguageCount::books).reversed()
                    .thenComparing(LanguageCount::code));
            return new VersionView(snapshot, books,
                    new FilterValues(snapshot, books.size(), languages, minYear, maxYear));
        }
    }
}
