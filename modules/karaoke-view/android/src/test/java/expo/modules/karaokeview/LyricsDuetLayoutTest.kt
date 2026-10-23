package expo.modules.karaokeview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Duets and translations as am-lyrics shows them: the second voice hangs on the right edge,
 * and a line's translation sits under it on the same side. Also writes
 * build/theme-previews/duet-layout.png to judge the result without a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsDuetLayoutTest {
    private val width = 720
    private val margin = 56f
    private val main = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f; isFakeBoldText = true }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f }
    private val config = LyricsLayoutConfig(
        width = width, marginLeft = margin, marginRight = margin, lineHeight = 64f, lineSpacing = 28f,
        spaceWidth = main.measureText(" "), backgroundLineHeight = 38f,
        backgroundSpaceWidth = small.measureText(" "), backgroundGap = 6f,
    )

    private fun word(text: String, s: Double, last: Boolean = false, extra: Map<String, Any> = emptyMap()) =
        mapOf("w" to text, "s" to s, "e" to s + 0.4, "n" to last, "sp" to !last) + extra

    private fun duet(): List<LyricLine> = LyricsParser().parse(listOf(
        word("I", 0.0, extra = mapOf("t" to "Te esperé toda la noche")), word("waited", 0.4), word("all", 0.8), word("night", 1.2, last = true),
        word("I", 2.0, extra = mapOf("op" to true, "t" to "Llegué tan rápido como pude")), word("came", 2.4), word("as", 2.8), word("fast", 3.2),
        word("as", 3.6), word("I", 4.0), word("could", 4.4, last = true),
        word("Together", 5.0, extra = mapOf("t" to "Juntos")), word("now", 5.4, last = true),
    ))

    @Test fun `the parser keeps each line's voice and translation`() {
        val lines = duet()
        assertEquals(listOf(false, true, false), lines.map { it.oppositeTurn })
        assertEquals("Llegué tan rápido como pude", lines[1].translatedText)
    }

    @Test fun `the second voice ends on the right edge and the lead starts on the left`() {
        val lines = duet()
        LyricsLayoutEngine().layout(lines, main, small, config, displayMode = "translate")
        val measure = width - 2 * margin
        val lead = lines[0].words
        assertEquals(0f, lead.first().xOffset, 0.01f)
        for ((_, row) in lines[1].words.groupBy { it.yOffset }) {
            assertEquals(measure, row.maxOf { it.xOffset + it.width }, 0.5f)
        }
        // Reading order survives the move: each word still starts after the previous one.
        val second = lines[1].words.filter { it.yOffset == lines[1].words.first().yOffset }
        assertTrue(second.zipWithNext().all { (a, b) -> b.xOffset > a.xOffset })
        // In a duet nobody fills the whole measure, so the sides always read apart.
        assertTrue(lines.all { line -> line.words.groupBy { it.yOffset }.values.all { row -> row.maxOf { it.xOffset + it.width } - row.minOf { it.xOffset } <= measure * 0.85f } })
        assertTrue(lines[1].translationRows.isNotEmpty())
    }

    @Test fun `a song without a second voice keeps the full measure`() {
        val lines = LyricsParser().parse(listOf(word("Solo", 0.0), word("line", 0.4, last = true)))
        LyricsLayoutEngine().layout(lines, main, small, config)
        assertFalse(lines[0].oppositeTurn)
        assertEquals(0f, lines[0].words.first().xOffset, 0.01f)
    }

    @Test fun `render a preview`() {
        val lines = duet()
        LyricsLayoutEngine().layout(lines, main, small, config, displayMode = "translate")
        val height = (lines.last().y + lines.last().totalHeight + 120f).toInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(12, 12, 14))
        main.color = Color.rgb(246, 238, 226); small.color = main.color
        canvas.translate(0f, 60f)
        for (line in lines) {
            for (w in line.words) canvas.drawText(w.text, margin + w.xOffset, line.y + w.yOffset + config.lineHeight * 0.78f, main)
            LyricsTranslationManager.drawTranslationBlock(canvas, line, small, margin, config.backgroundLineHeight,
                alignEnd = line.oppositeTurn, maxWidth = width - 2 * margin)
        }
        val out = File("build/theme-previews").apply { mkdirs() }
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, File(out, "duet-layout.png").outputStream())
    }
}
