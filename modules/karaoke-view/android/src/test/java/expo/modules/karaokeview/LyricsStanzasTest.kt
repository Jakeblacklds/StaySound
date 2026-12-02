package expo.modules.karaokeview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsStanzasTest {
    private fun line(startMs: Long, endMs: Long, gap: Boolean = false) =
        LyricLine(words = mutableListOf(LyricWord("x", startMs, endMs)), startMs = startMs, endMs = endMs).apply { isGap = gap }

    private fun even(count: Int, from: Long = 0, step: Long = 3000) =
        (0 until count).map { line(from + it * step, from + (it + 1) * step) }

    @Test fun `a long pause between verses starts a new stanza`() {
        val first = even(4)
        val second = even(4, from = 12_000 + 8_000)
        val stanzas = LyricsStanzas.build(first + second)
        assertEquals(2, stanzas.stanzas.size)
        assertEquals(0, stanzas.stanzaOf[3])
        assertEquals(1, stanzas.stanzaOf[4])
    }

    @Test fun `a continuous run is split into balanced parts of at most four lines`() {
        val stanzas = LyricsStanzas.build(even(10))
        assertTrue(stanzas.stanzas.all { it.lineCount <= LyricsStanzas.MAX_LINES })
        assertEquals(listOf(4, 3, 3), stanzas.stanzas.map { it.lineCount })
    }

    @Test fun `gap rows are never part of a stanza and always separate them`() {
        val lines = even(3) + line(9_000, 16_000, gap = true) + even(3, from = 16_000)
        val stanzas = LyricsStanzas.build(lines)
        assertEquals(-1, stanzas.stanzaOf[3])
        assertEquals(2, stanzas.stanzas.size)
    }

    @Test fun `current stanza follows time and the scroll anchor leads it`() {
        val stanzas = LyricsStanzas.build(even(4) + even(4, from = 20_000))
        assertEquals(0, stanzas.currentStanza(5_000))
        assertEquals(1, stanzas.currentStanza(20_000))
        assertEquals(0, stanzas.anchorStanza(20_000 - LyricsStanzas.SCROLL_LEAD_MS - 50))
        assertEquals(1, stanzas.anchorStanza(20_000 - LyricsStanzas.SCROLL_LEAD_MS + 50))
    }

    @Test fun `lines of the same stanza arrive staggered and then leave together`() {
        val stanzas = LyricsStanzas.build(even(4))
        val a = StanzaFrame(); val b = StanzaFrame()
        val t = 300L
        stanzas.frame(0, t, 0, a); stanzas.frame(3, t, 0, b)
        assertTrue(a.presence > b.presence)
        stanzas.frame(0, 20_000, 0, a); stanzas.frame(3, 20_000, 0, b)
        assertEquals(1f, a.exit, 0.001f)
        assertEquals(1f, b.exit, 0.001f)
    }
}
