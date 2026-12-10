package es.ulpgc.bigdata.core.domain.metadata;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage 2's LanguageCodesTest, migrated. */
class LanguageCodesTest {

    @Test
    void gutenbergNameToIsoCode() {
        assertEquals("en", LanguageCodes.toIso("English"));
        assertEquals("el", LanguageCodes.toIso("Greek"));
        assertEquals("eo", LanguageCodes.toIso("  Esperanto  "));
    }

    @Test
    void nullGivesNull() {
        assertNull(LanguageCodes.toIso(null));
    }

    @Test
    void aSeparatorWithNoLanguageBeforeGivesNull() {
        assertNull(LanguageCodes.toIso(", English"));
    }

    @Test
    void theFifteenSupportedCodesSorted() {
        assertEquals(15, LanguageCodes.supportedCodes().size());
        assertEquals("da", LanguageCodes.supportedCodes().first());
        assertTrue(LanguageCodes.supportedCodes().contains("en"));
    }

    @Test
    void theSupportedListCannotBeModified() {
        assertThrows(UnsupportedOperationException.class, () -> LanguageCodes.supportedCodes().add("xx"));
    }
}
