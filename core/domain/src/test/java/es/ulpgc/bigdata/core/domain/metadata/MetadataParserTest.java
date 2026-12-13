package es.ulpgc.bigdata.core.domain.metadata;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Stage 2's MetadataParserTest, migrated (English names, same cases). The FB-1 regressions are in
 * {@link MetadataParserEmptyFieldTest}; the properties over real headers in
 * {@link MetadataParserHeadersTest}.
 */
class MetadataParserTest {

    private static final BookId ID = new BookId(1342);

    private final MetadataParser parser = new MetadataParser();

    /** This is how the Pride and Prejudice header really starts. */
    static final String FULL_HEADER = String.join("\n",
            "The Project Gutenberg eBook of Pride and Prejudice",
            "",
            "This ebook is for the use of anyone anywhere in the United States and",
            "most other parts of the world at no cost and with almost no restrictions",
            "whatsoever.",
            "",
            "Title: Pride and Prejudice",
            "",
            "Author: Jane Austen",
            "",
            "Release date: June 1, 1998 [eBook #1342]",
            "                Most recently updated: June 17, 2024",
            "",
            "Language: English",
            "",
            "Credits: Chuck Greif and the Online Distributed Proofreading Team");

    private BookMetadata parse(String header) {
        return parser.parse(ID, header);
    }

    // --- The three headers of the Stage 1 challenge -------------------------

    @Test
    void fullHeader() {
        BookMetadata m = parse(FULL_HEADER);

        assertEquals(ID, m.id());
        assertEquals("Pride and Prejudice", m.title());
        assertEquals("Jane Austen", m.author());
        assertEquals("en", m.language());
        assertEquals("June 1, 1998", m.releaseDate());
        assertEquals(1998, m.year());
        assertEquals(YearSource.RELEASE_DATE, m.yearSource());
    }

    @Test
    void noAuthorGivesNullAndTheRestStillWorks() {
        BookMetadata m = parse("Title: Beowulf\n\nRelease date: July 19, 2005 [eBook #16328]\n\nLanguage: English\n");

        assertNull(m.author());
        assertEquals("Beowulf", m.title());
        assertEquals("July 19, 2005", m.releaseDate());
        assertEquals("en", m.language());
    }

    @Test
    void dateWithBracketsLosesThem() {
        assertEquals("June 1, 1998", parse("Release date: June 1, 1998 [eBook #1342]\n").releaseDate());
    }

    // --- Contract details ---------------------------------------------------

    @Test
    void dateWithoutBracketsIsKeptWhole() {
        assertEquals("June 1, 1998", parse("Release date: June 1, 1998\n").releaseDate());
    }

    @Test
    void onlyTheFirstLineOfTheValueCounts() {
        // The "Most recently updated" line belongs to the date but is not included.
        assertEquals("June 1, 1998", parse(FULL_HEADER).releaseDate());
    }

    @Test
    void onlyTheFirstMatchCounts() {
        assertEquals("First", parse("Title: First\nTitle: Second\n").title());
    }

    @Test
    void spacesAroundTheValueAreTrimmed() {
        assertEquals("Emma", parse("Title:     Emma   \t\n").title());
    }

    @Test
    void crlfLeavesNoCarriageReturn() {
        BookMetadata m = parse("Title: Emma\r\nAuthor: Jane Austen\r\nLanguage: English\r\n");

        assertEquals("Emma", m.title());
        assertEquals("Jane Austen", m.author());
        assertEquals("en", m.language());
    }

    @Test
    void theFieldMustStartTheLine() {
        assertEquals("Emma", parse("Original Title: Something else\nTitle: Emma\n").title());
    }

    @Test
    void anEmptyHeaderThrowsNothing() {
        BookMetadata m = parse("");

        assertNull(m.title());
        assertNull(m.author());
        assertNull(m.language());
        assertNull(m.year());
        assertNull(m.yearSource());
        assertNull(m.releaseDate());
    }

    @Test
    void aFieldWithOnlyTrailingSpacesIsNull() {
        assertNull(parse("Language: English\nTitle:    ").title());
    }

    @Test
    void releaseDateWithCapitalDDoesNotMatch() {
        // The SPEC regex is case-sensitive, as in Stage 2. Some old books use "Release Date:";
        // accepting it is a team decision (it changes the expected results), not part of FB-1.
        assertNull(parse("Release Date: March 1, 1994 [EBook #84]\n").releaseDate());
    }

    // --- Stage 2: language as ISO 639-1 (contract §6.3) --------------------

    @Test
    void languageIgnoresCase() {
        assertEquals("es", parse("Language: SPANISH\n").language());
    }

    @Test
    void unknownLanguageIsNull() {
        assertNull(parse("Language: Klingon\n").language());
    }

    @Test
    void severalLanguagesKeepTheFirst() {
        assertEquals("en", parse("Language: English, French\n").language());
        assertEquals("fr", parse("Language: French; English\n").language());
        assertEquals("de", parse("Language: German and Latin\n").language());
    }

    @Test
    void anUnknownFirstLanguageGivesNullEvenIfTheSecondIsKnown() {
        assertNull(parse("Language: Klingon, English\n").language());
    }

    // --- Stage 2: year and its source (contract §6.3) ----------------------

    @Test
    void withoutOriginalPublicationTheYearIsTheEbooks() {
        BookMetadata m = parse("Release date: June 1, 1998 [eBook #1342]\n");

        assertEquals(1998, m.year());
        assertEquals(YearSource.RELEASE_DATE, m.yearSource());
    }

    @Test
    void theEbookNumberInBracketsIsNotTheYear() {
        // "#1342" is also a 4-digit number and the LAST one on the line.
        assertEquals(1998, parse("Release date: June 1, 1998 [eBook #1342]\n").year());
    }

    @Test
    void originalPublicationComesFirst() {
        // Book 67979 (The Blue Castle): e-book from 2022, novel from 1926.
        BookMetadata m = parse(String.join("\n",
                "Title: The Blue Castle: a novel",
                "Release date: May 3, 2022 [eBook #67979]",
                "                Most recently updated: May 19, 2026",
                "Language: English",
                "Original publication: United States: Frederick A. Stokes company, 1926",
                ""));

        assertEquals(1926, m.year());
        assertEquals(YearSource.ORIGINAL_PUBLICATION, m.yearSource());
        assertEquals("May 3, 2022", m.releaseDate());
    }

    @Test
    void originalPublicationWithoutYearUsesTheEbooks() {
        BookMetadata m = parse("Release date: June 1, 1998\nOriginal publication: London: Macmillan\n");

        assertEquals(1998, m.year());
        assertEquals(YearSource.RELEASE_DATE, m.yearSource());
    }

    @Test
    void withNoYearBothAreNull() {
        BookMetadata m = parse("Title: Emma\nRelease date: unknown\n");

        assertNull(m.year());
        assertNull(m.yearSource());
    }

    @Test
    void yearOfTakesTheLastFourDigitNumber() {
        assertEquals(1761, MetadataParser.yearOf("London: Griffiths, Becket, and DeHondt, 1761"));
        assertEquals(1762, MetadataParser.yearOf("1761-1762"));
        assertNull(MetadataParser.yearOf("vol. 19987"));
        assertNull(MetadataParser.yearOf(null));
    }

    // --- Stage 2: author falls back to Creator ------------------------------

    @Test
    void withoutAuthorUsesCreator() {
        // Book 55179: "Creator: James Grant" and no "Author:" line.
        assertEquals("James Grant", parse("Title: One of the Six Hundred: A Novel\nCreator: James Grant\n").author());
    }

    @Test
    void authorComesBeforeCreator() {
        assertEquals("Jane Austen", parse("Creator: Someone Else\nAuthor: Jane Austen\n").author());
    }

    @Test
    void theTranslatorIsNotTheAuthor() {
        // Book 51252: only "Translator: Sir Richard Francis Burton".
        assertNull(parse("Title: The Book of the Thousand Nights and a Night\n"
                + "Translator: Sir Richard Francis Burton\n").author());
    }
}
