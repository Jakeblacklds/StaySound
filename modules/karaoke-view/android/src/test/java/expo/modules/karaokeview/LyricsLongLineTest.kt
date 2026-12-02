package expo.modules.karaokeview

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Line-timed lyrics arrive one fragment per line; a long one must wrap inside the measure, never run off it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsLongLineTest {
    private val width = 720
    private val margin = 56f
    private val measure = width - 2 * margin
    private val main = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f; isFakeBoldText = true }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f }
    private val config = LyricsLayoutConfig(
        width = width, marginLeft = margin, marginRight = margin, lineHeight = 64f, lineSpacing = 28f,
        spaceWidth = main.measureText(" "), backgroundLineHeight = 38f,
        backgroundSpaceWidth = small.measureText(" "), backgroundGap = 6f,
    )

    /** The shape lrclibLinesToKaraoke sends for a line-timed line: the whole line, with source spacing. */
    private fun line(text: String, s: Double, e: Double) = mapOf("w" to text, "s" to s, "e" to e, "n" to true, "sp" to false)

    private fun assertInside(lines: List<LyricLine>) {
        for (word in lines.flatMap { it.words }) assertTrue("'${word.text}' ends at ${word.xOffset + word.width}", word.xOffset + word.width <= measure + 0.5f)
    }

    @Test fun `a long spaced line wraps into rows inside the measure and keeps its timing`() {
        val text = "Y aunque la noche se apagó sin avisarnos tu voz quedó guardada para siempre en mi corazón"
        val lines = LyricsParser().parse(listOf(line(text, 10.0, 16.0)))
        LyricsLayoutEngine().layout(lines, main, small, config)
        val words = lines.single().words
        assertTrue(words.size > 1)
        assertTrue("wrapped onto several rows", words.map { it.yOffset }.distinct().size > 1)
        assertInside(lines)
        assertEquals(10_000L, words.first().startMs); assertEquals(16_000L, words.last().endMs)
        assertEquals(text, words.joinToString(" ") { it.text })
    }

    @Test fun `a long line with no spaces is cut at break opportunities`() {
        val text = "君の声が聞こえるまで私はずっとこの場所で待ち続けているよ夜が明けるまで"
        val lines = LyricsParser().parse(listOf(line(text, 2.0, 8.0)))
        LyricsLayoutEngine().layout(lines, main, small, config)
        val words = lines.single().words
        assertTrue(words.size > 1)
        assertInside(lines)
        assertEquals(text, words.joinToString("") { it.text })
        assertEquals(2_000L, words.first().startMs); assertEquals(8_000L, words.last().endMs)
    }

    @Test fun `a short line stays one row`() {
        val lines = LyricsParser().parse(listOf(line("Luna de papel", 0.0, 3.0)))
        LyricsLayoutEngine().layout(lines, main, small, config)
        assertEquals(1, lines.single().words.map { it.yOffset }.distinct().size)
    }
}
