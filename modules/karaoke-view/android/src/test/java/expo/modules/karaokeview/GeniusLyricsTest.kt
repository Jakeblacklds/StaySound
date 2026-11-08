package expo.modules.karaokeview

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The same golden src-tauri/src/genius.rs is tested against, so the phone and the Mac line translations up alike. */
class GeniusLyricsTest {
    private val golden = JSONObject(listOf(File("../genius-translation-golden.json"), File("genius-translation-golden.json"),
        File("modules/karaoke-view/genius-translation-golden.json")).first { it.exists() }.readText())

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun JSONArray.nullableStrings() = (0 until length()).map { if (isNull(it)) null else getString(it) }

    @Test fun readsLyricLinesOutOfThePage() {
        assertEquals(golden.getJSONArray("lines").strings(), GeniusLyrics.lyricLines(golden.getString("html")))
    }

    @Test fun similarityMatchesGolden() {
        val cases = golden.getJSONArray("similarity")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            assertEquals(case.toString(), case.getDouble("expected"), GeniusLyrics.similarity(case.getString("a"), case.getString("b")), 1e-12)
        }
    }

    @Test fun alignsTranslationsLikeGolden() {
        val cases = golden.getJSONArray("align")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val result = GeniusLyrics.align(
                case.getJSONArray("synced").strings(), case.getJSONArray("original").strings(), case.getJSONArray("translated").strings(),
            )
            assertEquals(case.getString("name"), case.getJSONArray("expected").nullableStrings(), result)
        }
    }

    @Test fun picksTheSongLikeGolden() {
        val cases = golden.getJSONArray("pick")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val hits = case.getJSONArray("hits").let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it) }.map { GeniusLyrics.Hit(it.getLong("id"), it.getString("title"), it.getString("artist")) }
            }
            val expected = if (case.isNull("expected")) null else case.getLong("expected")
            assertEquals(case.toString(), expected, GeniusLyrics.pickSong(hits, case.getString("title"), case.getString("artist")))
        }
    }
}
