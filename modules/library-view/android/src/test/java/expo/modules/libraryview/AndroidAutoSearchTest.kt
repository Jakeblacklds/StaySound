package expo.modules.libraryview

import com.doublesymmetry.trackplayer.auto.AutoSearch
import org.junit.Assert.*
import org.junit.Test

class AndroidAutoSearchTest {
    @Test fun accentsPunctuationAndWhitespaceAreNormalized() {
        assertEquals("zoe", AutoSearch.normalize("  Zoé  "))
        assertEquals("ac dc", AutoSearch.normalize("AC/DC"))
        assertEquals(100, AutoSearch.score("Zoe", "Zoé"))
    }
    @Test fun wordsCanAppearInAnyOrderAcrossMetadata() {
        assertTrue(AutoSearch.score("zoe luna", "Luna", "Zoé", "Reptilectric") > 0)
        assertTrue(AutoSearch.score("noche viaje", "Viaje de noche") > 0)
    }
    @Test fun incompleteAndUnknownWordsNeverMatch() {
        assertEquals(0, AutoSearch.score("lu", "Luna"))
        assertEquals(0, AutoSearch.score("Luna desconocida", "Luna", "Zoé"))
        assertEquals(0, AutoSearch.score("", "Luna"))
    }
    @Test fun exactNamesRankAheadOfBroaderMatches() {
        assertTrue(AutoSearch.score("Luna", "Luna") > AutoSearch.score("Luna", "Luna roja"))
    }
    @Test fun nonLatinMusicIsSearchable() {
        assertEquals(100, AutoSearch.score("東京", "東京"))
        assertEquals(100, AutoSearch.score("한국", "한국"))
    }
}
