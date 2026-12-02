package expo.modules.karaokeview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsVisualWordsTest {
    @Test
    fun `keeps adjacent syllable fragments attached without inserting spaces`() {
        val words = listOf(
            LyricWord(text = "a", startMs = 0, endMs = 180, trailingSpace = false),
            LyricWord(text = "live", startMs = 180, endMs = 720, trailingSpace = false),
        )

        assertFalse(LyricsVisualWords.shouldInsertSpacing(words[0], words[1]))
        assertEquals(0..1, LyricsVisualWords.findVisualWordRange(words, 1))
    }

    @Test
    fun `preserves explicit word boundaries from source spacing`() {
        val words = listOf(
            LyricWord(text = "hello", startMs = 0, endMs = 300, trailingSpace = true),
            LyricWord(text = "world", startMs = 300, endMs = 700, trailingSpace = false),
        )

        assertTrue(LyricsVisualWords.shouldInsertSpacing(words[0], words[1]))
        assertEquals(1..1, LyricsVisualWords.findVisualWordRange(words, 1))
    }

    @Test
    fun `matches the desktop growable gate for held visual words`() {
        assertTrue(LyricsVisualWords.isGrowableVisualWord("alive", 0, 1800))
        assertTrue(LyricsVisualWords.isGrowableVisualWord("愛", 0, 1800))
        assertFalse(LyricsVisualWords.isGrowableVisualWord("beautiful", 0, 1800))
        // Five letters need at least 5 * 190 ms.
        assertFalse(LyricsVisualWords.isGrowableVisualWord("alive", 0, 900))
        // Two and three letter words only glow on a properly held note.
        assertFalse(LyricsVisualWords.isGrowableVisualWord("oh", 0, 1200))
        assertTrue(LyricsVisualWords.isGrowableVisualWord("oh", 0, 1400))
        assertFalse(LyricsVisualWords.isGrowableVisualWord("سلام", 0, 1800))
        assertFalse(LyricsVisualWords.isGrowableVisualWord("uh-oh", 0, 1800))
    }

    @Test
    fun `gives long and tiny held words a staggered rise instead of a glow`() {
        assertEquals(WordMotionKind.CHAR_RISE, LyricsWordMotion.classify("beautiful", 1800))
        assertEquals(WordMotionKind.PLAIN, LyricsWordMotion.classify("beautiful", 600))
        assertEquals(WordMotionKind.CHAR_DRAG, LyricsWordMotion.classify("oh", 900))
        assertEquals(WordMotionKind.PLAIN, LyricsWordMotion.classify("oh", 400))
    }

    @Test
    fun `resolves every Tauri font with calibrated sweep and lift metrics`() {
        val ids = listOf("newsreader", "classic", "syne", "grotesk", "fraunces", "nunito")

        assertEquals(ids, ids.map { LyricsTypography.from(it).id })
        assertTrue(ids.map { LyricsTypography.from(it).wipeWidthEm }.distinct().size > 1)
        assertTrue(ids.map { LyricsTypography.from(it).foregroundLiftRatio }.distinct().size > 1)
        assertEquals(LyricsTypography.CLASSIC, LyricsTypography.from("unknown"))
    }
}
