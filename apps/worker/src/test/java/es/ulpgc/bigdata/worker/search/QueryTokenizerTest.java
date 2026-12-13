package es.ulpgc.bigdata.worker.search;

import es.ulpgc.bigdata.core.domain.text.Tokenizer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The search role tokenizes queries with the indexer's tokenizer, the one of core-domain (DR-05). */
class QueryTokenizerTest {

    @Test
    void theRulesOfTheIndexer() {
        assertEquals(Set.of("boat", "42"), SearchParts.queryTokenizer().uniqueTerms("The Boat, BOAT! x 42"));
        assertEquals(Set.of("caf", "na", "ve"), SearchParts.queryTokenizer().uniqueTerms("café naïve"));  // ASCII only
        assertEquals(Set.of(), SearchParts.queryTokenizer().uniqueTerms("the a of"));
        assertEquals(Set.of("whale"), SearchParts.queryTokenizer().uniqueTerms("whale"));
    }

    @Test
    void exactlyTheTermsTheIndexerWrites() {
        Tokenizer indexer = Tokenizer.standard();
        for (String text : List.of("It is a truth universally acknowledged", "Call me Ishmael.",
                "don’t—wait", "1813, 2... 3rd abc123def", "THE AND OF")) {
            assertEquals(indexer.uniqueTerms(text), SearchParts.queryTokenizer().uniqueTerms(text), text);
        }
    }
}
