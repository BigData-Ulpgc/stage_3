package es.ulpgc.bigdata.worker.search;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QueryTermsTest {

    @Test
    void theRulesOfTheIndexer() {
        QueryTerms terms = new QueryTerms();
        assertEquals(Set.of("boat", "42"), terms.uniqueTerms("The Boat, BOAT! x 42"));
        assertEquals(Set.of("caf", "na", "ve"), terms.uniqueTerms("café naïve"));      // ASCII only
        assertEquals(Set.of(), terms.uniqueTerms("the a of"));
        assertEquals(Set.of("whale"), terms.uniqueTerms("whale"));
    }
}
