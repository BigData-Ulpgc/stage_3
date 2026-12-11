package es.ulpgc.bigdata.core.domain.text;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Stage 2's TokenizerTest (common/datamart/index), migrated: English names, the same cases. Two
 * new ones check that the copy of the stopwords in core-domain is the one Stage 2 used.
 */
class TokenizerTest {

    /** The Stage 2 copy, while the Stage 2 modules are still in the repo (-Pstage2). */
    private static final Path STAGE2_STOPWORDS = Path.of("../../common/src/main/resources/stopwords.txt");

    /** A subset of shared/stopwords.txt, enough for the tests. */
    private final Tokenizer tokenizer = new Tokenizer(Set.of("the", "and", "of", "in", "is"));

    private List<String> tokens(String text) {
        return tokenizer.tokenize(text);
    }

    // --- Challenge criteria --------------------------------------------------

    @Test
    void boatBoatGivesTwoTokensButOneTerm() {
        assertEquals(List.of("boat", "boat"), tokenizer.tokenize("Boat, BOAT!"));
        assertEquals(Set.of("boat"), tokenizer.uniqueTerms("Boat, BOAT!"));
    }

    @Test
    void accentsAndEnyeAreSeparators() {
        // é, ï, ñ are not A-Z/a-z/0-9: they cut the word in two.
        assertEquals(List.of("caf", "na", "ve", "se", "or"), tokens("café naïve señor"));
    }

    // --- The cases the mission asks for -------------------------------------

    @Test
    void upperCaseBecomesLowerCase() {
        assertEquals(List.of("hello", "world", "mixed"), tokens("Hello WORLD mIxEd"));
    }

    @Test
    void punctuationSeparates() {
        assertEquals(List.of("end", "start", "middle", "fin"), tokens("end.Start;middle,,,(fin)"));
    }

    @Test
    void apostrophesSeparateAndWhatIsLeftTooShortIsDropped() {
        // "don't" -> "don" + "t"; "Mary's" -> "mary" + "s"; "t" and "s" have length 1.
        assertEquals(List.of("don", "mary", "cat"), tokens("don't Mary's cat"));
    }

    @Test
    void gutenbergsTypographicApostropheAlsoSeparates() {
        assertEquals(List.of("don", "wait"), tokens("don’t—wait"));   // ’ and —
    }

    @Test
    void numbersAreTokensAndMixWithLetters() {
        // "2" has length 1 and is discarded; "3rd" and "abc123def" are a single token each.
        assertEquals(List.of("1813", "3rd", "abc123def"), tokens("1813, 2... 3rd abc123def"));
    }

    @Test
    void oneCharacterTokensAreDroppedAndTwoCharacterOnesKept() {
        assertEquals(List.of("ox", "yz"), tokens("a I x ox 7 yz"));
    }

    @Test
    void stopwordsAreDroppedAfterLowerCasing() {
        assertEquals(List.of("cat", "hat"), tokens("The cat AND THE hat"));
    }

    // --- Edge cases ---------------------------------------------------------

    @Test
    void emptyTextOrOnlySeparatorsGivesNoTokens() {
        assertEquals(List.of(), tokens(""));
        assertEquals(List.of(), tokens("  ,.;!? \n\t—"));
    }

    @Test
    void theLastTokenIsEmittedWithoutAFinalSeparator() {
        assertEquals(List.of("red", "boat"), tokens("red boat"));
    }

    @Test
    void nonAsciiDigitsAreSeparators() {
        // Character.isDigit('٣') is true; the contract only accepts 0-9.
        assertEquals(List.of(), tokens("٣٤"));
    }

    @Test
    void doesNotDependOnTheLocaleOfTheMachine() {
        // In Turkish, "TITLE".toLowerCase() gives "tıtle" (dotless i).
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            assertEquals(List.of("title"), tokens("TITLE"));
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void nullTextIsRejected() {
        assertThrows(NullPointerException.class, () -> tokenizer.tokenize(null));
    }

    // --- uniqueTerms --------------------------------------------------------

    @Test
    void uniqueTermsKeepsTheOrderOfFirstAppearance() {
        assertEquals(List.of("red", "boat", "sails"),
                List.copyOf(tokenizer.uniqueTerms("red boat RED sails boat")));
    }

    @Test
    void thePaperExerciseOfTheGuide() {
        assertEquals(Set.of("red", "boat", "sails"), tokenizer.uniqueTerms("red boat sails"));
        assertEquals(Set.of("blue", "boat", "sails", "fast"), tokenizer.uniqueTerms("blue boat sails fast"));
        assertEquals(Set.of("red", "island"), tokenizer.uniqueTerms("red island"));
    }

    @Test
    void theResultsCannotBeModified() {
        assertThrows(UnsupportedOperationException.class, () -> tokenizer.tokenize("red boat").add("x"));
        assertThrows(UnsupportedOperationException.class, () -> tokenizer.uniqueTerms("red boat").add("x"));
    }

    // --- Stopwords file -----------------------------------------------------

    @TempDir Path tmp;

    @Test
    void loadsStopwordsIgnoringCommentsEmptyLinesAndSpaces() throws IOException {
        Path file = tmp.resolve("stopwords.txt");
        Files.writeString(file, "# English stopwords\nthe\n\n  and  \n# comment\nof\n");

        Tokenizer t = Tokenizer.fromStopwordsFile(file);

        assertEquals(List.of("cat", "hat"), t.tokenize("The cat and the hat of"));
        assertEquals(List.of("comment"), t.tokenize("# comment"));   // it is only a comment in the file
    }

    // --- The standard tokenizer, with the stopwords packaged in core-domain --

    @Test
    void standardUsesThePackagedStopwords() {
        Tokenizer standard = Tokenizer.standard();

        // "the", "and", "of" are in shared/stopwords.txt; "do" is its last line.
        assertEquals(List.of("pride", "prejudice", "jane", "austen"),
                standard.tokenize("The Pride and Prejudice of Jane Austen, do"));
    }

    @Test
    void standardIsTheSameAsLoadingThePackagedFile() throws IOException {
        Path file = tmp.resolve("stopwords.txt");
        Files.write(file, packagedStopwords());
        String text = "it is a truth universally acknowledged that a single man in possession";

        assertEquals(Tokenizer.fromStopwordsFile(file).tokenize(text), Tokenizer.standard().tokenize(text));
    }

    @Test
    void thePackagedStopwordsAreStage2sByteForByte() throws IOException {
        // A different list would change the index and every answer: the migration must not.
        assumeTrue(Files.exists(STAGE2_STOPWORDS), "the Stage 2 module common is no longer in the repo");
        assertArrayEquals(Files.readAllBytes(STAGE2_STOPWORDS), packagedStopwords());
    }

    private static byte[] packagedStopwords() throws IOException {
        try (InputStream in = Tokenizer.class.getResourceAsStream(Tokenizer.STANDARD_STOPWORDS)) {
            assertNotNull(in, "stopwords.txt is not packaged next to Tokenizer");
            return in.readAllBytes();
        }
    }
}
