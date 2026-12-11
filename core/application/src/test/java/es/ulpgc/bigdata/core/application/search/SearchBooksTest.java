package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.application.fake.InMemoryIndexReader;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchBooksTest {

    /** Enough of the indexer's rules for these tests: lower case, 2+ characters, no stopwords. */
    static final QueryTokenizer TOKENIZER = text -> Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
            .filter(t -> t.length() >= 2 && !Set.of("the", "and", "of").contains(t))
            .collect(Collectors.toCollection(LinkedHashSet::new));

    static final IndexedBook FRANKENSTEIN = book(84, "Frankenstein", "Mary Wollstonecraft Shelley", "en", 1993,
            "frankenstein", "monster", "river");
    static final IndexedBook MOBY_DICK = book(2701, "Moby Dick", "Herman Melville", "en", 2001,
            "whale", "monster", "sea");
    static final IndexedBook TWAIN = book(76, "Huckleberry Finn", "Mark Twain", "en", 2004, "river", "raft");
    static final IndexedBook FRENCH = book(17489, "Les Misérables", "Victor Hugo", "fr", 2006, "river", "paris");
    static final IndexedBook UNKNOWN = new IndexedBook(new BookMetadata(new BookId(5), null, null, null, null,
            null, null), Set.of("river"));
    static final IndexedBook NOT_PUBLISHED = book(999, "Draft", "Nobody", "en", 2020, "river", "monster");

    InMemoryIndexReader reader;
    SearchBooks search;

    @BeforeEach
    void setUp() {
        reader = new InMemoryIndexReader();
        search = new SearchBooks(reader, TOKENIZER);
    }

    void publish(long version, IndexedBook... books) {
        List<BookId> ids = Arrays.stream(books).map(IndexedBook::id).toList();
        Manifest manifest = Manifest.published(version, ids, version, new NodeId("node-1"),
                Instant.parse("2026-12-09T10:00:00Z"), Optional.empty());
        List<IndexedBook> written = new java.util.ArrayList<>(List.of(books));
        written.add(NOT_PUBLISHED);                      // written to the index, not in the manifest
        reader.serve(manifest, written);
    }

    void publishAll() {
        publish(1, FRANKENSTEIN, MOBY_DICK, TWAIN, FRENCH, UNKNOWN);
    }

    // ---------------------------------------------------------------- search

    @Test
    void andOfTheTermsOnlyBooksWithEveryTerm() {
        publishAll();
        assertEquals(List.of(84, 2701), ids(search.search(params("q", "monster"))));
        assertEquals(List.of(84), ids(search.search(params("q", "river monster"))));
        assertEquals(List.of(), ids(search.search(params("q", "whale raft"))));
    }

    @Test
    void aTermNoBookHasGivesAnEmptyAnswerNotAnError() {
        publishAll();
        SearchBooks.SearchResult result = search.search(params("q", "xyzzyqqq river"));
        assertEquals(0, result.total());
        assertEquals(List.of(), result.page());
    }

    @Test
    void booksOutsideTheManifestAreNeverReturned() {
        publishAll();
        assertEquals(List.of(84, 2701), ids(search.search(params("q", "monster"))));
        assertThrows(BookNotPublishedException.class, () -> search.book("999"));
    }

    @Test
    void resultsAreSortedByBookIdAndThePageIsCutAfterCountingEverything() {
        publishAll();
        assertEquals(List.of(5, 76, 84, 17489), ids(search.search(params("q", "river"))));
        SearchBooks.SearchResult page = search.search(params("q", "river", "limit", "2", "offset", "1"));
        assertEquals(4, page.total());
        assertEquals(List.of(76, 84), ids(page));
        SearchBooks.SearchResult beyond = search.search(params("q", "river", "offset", "10"));
        assertEquals(4, beyond.total());
        assertEquals(List.of(), beyond.page());
    }

    @Test
    void anOffsetNearTheMaximumDoesNotOverflow() {
        publishAll();
        SearchBooks.SearchResult result = search.search(params("q", "river", "offset", "2147483647", "limit", "100"));
        assertEquals(4, result.total());
        assertEquals(List.of(), result.page());
    }

    @Test
    void filtersCombineWithAnd() {
        publishAll();
        assertEquals(List.of(76), ids(search.search(params("q", "river", "author", "TWAIN"))));
        assertEquals(List.of(76), ids(search.search(params("q", "river", "author", " twain "))));
        assertEquals(List.of(17489), ids(search.search(params("q", "river", "language", "fr"))));
        assertEquals(List.of(84), ids(search.search(params("q", "river", "year", "1993"))));
        assertEquals(List.of(), ids(search.search(params("q", "river", "language", "en", "year", "2006"))));
        assertEquals(List.of(), ids(search.search(params("q", "river", "language", "de"))));
    }

    @Test
    void aBookWithoutMetadataNeverPassesAFilterOnIt() {
        publishAll();
        assertTrue(ids(search.search(params("q", "river", "author", "a"))).stream().noneMatch(id -> id == 5));
    }

    @Test
    void theAnswerCarriesTheVersionAndDigestOfItsSnapshot() {
        publishAll();
        SearchBooks.SearchResult result = search.search(params("q", "river"));
        assertEquals(1, result.snapshot().version());
        assertEquals(Manifest.digestOf(List.of(new BookId(5), new BookId(76), new BookId(84), new BookId(2701),
                new BookId(17489))), result.snapshot().booksDigest());
    }

    @Test
    void aNewVersionIsServedWithItsOwnBooks() {
        publish(1, FRANKENSTEIN);
        assertEquals(List.of(84), ids(search.search(params("q", "river"))));
        publish(2, FRANKENSTEIN, TWAIN);
        SearchBooks.SearchResult result = search.search(params("q", "river"));
        assertEquals(2, result.snapshot().version());
        assertEquals(List.of(76, 84), ids(result));
        assertEquals(2, search.filters().books());
        assertEquals("Huckleberry Finn", search.book("76").book().title());
    }

    // ---------------------------------------------------------------- validation (Stage 2 rules)

    @Test
    void qIsRequired() {
        publishAll();
        InvalidQueryException e = assertThrows(InvalidQueryException.class, () -> search.search(Map.of()));
        assertEquals(InvalidQueryException.Reason.MISSING, e.reason());
        assertEquals("q", e.field());
        assertEquals("q", assertThrows(InvalidQueryException.class, () -> search.search(params("q", "  "))).field());
    }

    @Test
    void invalidParametersAreA400WithTheirField() {
        publishAll();
        assertInvalid("q", params("q", "the of"));
        assertInvalid("q", params("q", "a".repeat(201)));
        assertInvalid("author", params("q", "river", "author", " "));
        assertInvalid("language", params("q", "river", "language", "xx"));
        assertInvalid("language", params("q", "river", "language", "EN"));
        assertInvalid("year", params("q", "river", "year", "99"));
        assertInvalid("year", params("q", "river", "year", "1e3"));
        assertInvalid("offset", params("q", "river", "offset", "-1"));
        assertInvalid("limit", params("q", "river", "limit", "0"));
        assertInvalid("limit", params("q", "river", "limit", "101"));
    }

    @Test
    void validationComesBeforeTheIndex() {
        // No version loaded: a bad request is still a 400, not a 503.
        assertInvalid("q", params("q", "the"));
        assertEquals("book_id", assertThrows(InvalidQueryException.class, () -> search.book("0084")).field());
    }

    @Test
    void theFirstValueOfARepeatedParameterCounts() {
        publishAll();
        Map<String, List<String>> params = new HashMap<>(params("q", "river"));
        params.put("language", List.of("fr", "en"));
        assertEquals(List.of(17489), ids(search.search(params)));
    }

    // ---------------------------------------------------------------- books and filters

    @Test
    void bookReturnsTheMetadataOfThePublishedBook() {
        publishAll();
        SearchBooks.BookResult result = search.book("84");
        assertEquals("Frankenstein", result.book().title());
        assertEquals(YearSource.RELEASE_DATE, result.book().yearSource());
        assertEquals(1, result.snapshot().version());
    }

    @Test
    void bookIdMustBeCanonical() {
        publishAll();
        for (String bad : List.of("0", "+84", "0084", "abc", "-1", "1000000000")) {
            assertEquals("book_id", assertThrows(InvalidQueryException.class, () -> search.book(bad)).field(), bad);
        }
    }

    @Test
    void filtersCountLanguagesMostFrequentFirstAndTheYearRange() {
        publishAll();
        SearchBooks.FilterValues filters = search.filters();
        assertEquals(5, filters.books());
        assertEquals(List.of(new SearchBooks.LanguageCount("en", 3), new SearchBooks.LanguageCount("fr", 1)),
                filters.languages());
        assertEquals(1993, filters.minYear());
        assertEquals(2006, filters.maxYear());
    }

    @Test
    void filtersOfAVersionWithoutYearsAreNull() {
        publish(1, UNKNOWN);
        assertNull(search.filters().minYear());
        assertEquals(List.of(), search.filters().languages());
    }

    // ---------------------------------------------------------------- snapshot and errors

    @Test
    void nothingLoadedIsIndexNotReady() {
        assertThrows(IndexNotReadyException.class, () -> search.search(params("q", "river")));
        assertThrows(IndexNotReadyException.class, () -> search.book("84"));
        assertThrows(IndexNotReadyException.class, () -> search.filters());
    }

    @Test
    void theMetadataOfAVersionIsReadOncePerVersion() {
        publishAll();
        CountingReader counting = new CountingReader(reader);
        SearchBooks cachedSearch = new SearchBooks(counting, TOKENIZER);
        for (int i = 0; i < 5; i++) {
            cachedSearch.search(params("q", "river"));
            cachedSearch.filters();
            cachedSearch.book("84");
        }
        assertEquals(1, counting.booksCalls.get());
        publish(2, FRANKENSTEIN);
        cachedSearch.search(params("q", "river"));
        assertEquals(2, counting.booksCalls.get());
    }

    @Test
    void aSnapshotTheReaderCannotReadIsPropagated() {
        IndexReader broken = new IndexReader() {
            @Override
            public Optional<IndexSnapshot> current() {
                return Optional.of(new IndexSnapshot(3, Manifest.digestOf(List.of()), 0));
            }

            @Override
            public Map<String, List<BookId>> postings(IndexSnapshot snapshot, Set<String> terms) {
                throw new IndexUnavailableException("partition lost");
            }

            @Override
            public Map<BookId, BookMetadata> books(IndexSnapshot snapshot) {
                throw new IndexUnavailableException("partition lost");
            }
        };
        assertThrows(IndexUnavailableException.class,
                () -> new SearchBooks(broken, TOKENIZER).search(params("q", "river")));
    }

    // ---------------------------------------------------------------- helpers

    static IndexedBook book(int id, String title, String author, String language, int year, String... terms) {
        return new IndexedBook(new BookMetadata(new BookId(id), title, author, language, year,
                YearSource.RELEASE_DATE, "January 1, " + year), Set.of(terms));
    }

    static Map<String, List<String>> params(String... keyValues) {
        Map<String, List<String>> params = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            params.put(keyValues[i], List.of(keyValues[i + 1]));
        }
        return params;
    }

    static List<Integer> ids(SearchBooks.SearchResult result) {
        return result.page().stream().map(b -> b.id().value()).toList();
    }

    void assertInvalid(String field, Map<String, List<String>> params) {
        InvalidQueryException e = assertThrows(InvalidQueryException.class, () -> search.search(params),
                params.toString());
        assertEquals(InvalidQueryException.Reason.INVALID, e.reason(), params.toString());
        assertEquals(field, e.field(), params.toString());
    }

    static final class CountingReader implements IndexReader {
        final IndexReader delegate;
        final AtomicInteger booksCalls = new AtomicInteger();

        CountingReader(IndexReader delegate) {
            this.delegate = delegate;
        }

        @Override
        public Optional<IndexSnapshot> current() {
            return delegate.current();
        }

        @Override
        public Map<String, List<BookId>> postings(IndexSnapshot snapshot, Set<String> terms) {
            return delegate.postings(snapshot, terms);
        }

        @Override
        public Map<BookId, BookMetadata> books(IndexSnapshot snapshot) {
            booksCalls.incrementAndGet();
            return delegate.books(snapshot);
        }
    }
}
