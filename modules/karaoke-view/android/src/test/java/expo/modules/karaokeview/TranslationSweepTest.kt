package expo.modules.karaokeview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The translation is swept by the voice. Also writes build/theme-previews/translation-sweep.png:
 * one line at a series of moments, the original swept by word, the translation by [TranslationSweep].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TranslationSweepTest {
    private val width = 720
    private val margin = 56f
    private val main = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f; typeface = Typeface.DEFAULT_BOLD }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 31f }
    private val config = LyricsLayoutConfig(
        width = width, marginLeft = margin, marginRight = margin, lineHeight = 64f, lineSpacing = 28f,
        spaceWidth = main.measureText(" "), backgroundLineHeight = 40f,
        backgroundSpaceWidth = small.measureText(" "), backgroundGap = 8f,
    )

    private fun word(text: String, s: Double, e: Double, last: Boolean = false, extra: Map<String, Any> = emptyMap()) =
        mapOf("w" to text, "s" to s, "e" to e, "n" to last, "sp" to !last) + extra

    /** Four quick words, a breath, then a held note. */
    private fun line(): LyricLine = LyricsParser().parse(listOf(
        word("Questions", 0.0, 0.5, extra = mapOf("t" to "Las cuestiones de ciencia, ciencia y progreso no hablan tan fuerte como mi corazón")),
        word("of", 0.5, 0.7), word("science,", 0.7, 1.3),
        word("science", 1.8, 2.3), word("and", 2.3, 2.5), word("progress", 2.5, 4.5, last = true),
    )).first()

    @Test fun `nothing is lit before the voice and everything once it is sung`() {
        val line = line()
        assertEquals(0f, TranslationSweep.progress(line, -500.0), 0f)
        assertEquals(0f, TranslationSweep.progress(line, TranslationSweep.ECHO_LAG_MS), 0f)
        assertEquals(1f, TranslationSweep.progress(line, 4600.0 + TranslationSweep.ECHO_LAG_MS), 0f)
    }

    @Test fun `the sweep holds still while the singer breathes`() {
        val line = line()
        val lag = TranslationSweep.ECHO_LAG_MS
        assertEquals(TranslationSweep.progress(line, 1350.0 + lag), TranslationSweep.progress(line, 1750.0 + lag), 1e-6f)
        assertTrue(TranslationSweep.progress(line, 2000.0 + lag) > TranslationSweep.progress(line, 1750.0 + lag))
    }

    @Test fun `it follows the letters sung, not the clock`() {
        val line = line()
        // "Questions of science," is 18 of the line's 36 letters, sung in the first 1.3 s of 4.5.
        val sung = TranslationSweep.voiceProgress(line, 1300.0)
        assertEquals(18f / 36f, sung, 1e-4f)
    }

    @Test fun `the head burns while the voice moves and cools on a held note`() {
        val line = line()
        val lag = TranslationSweep.ECHO_LAG_MS
        assertTrue(TranslationSweep.glow(line, 600.0 + lag) > 0.6f)
        assertTrue(TranslationSweep.glow(line, 1600.0 + lag) < 0.05f)
        assertTrue(TranslationSweep.glow(line, 4000.0 + lag) < TranslationSweep.glow(line, 600.0 + lag) * 0.5f)
        assertEquals(0f, TranslationSweep.glow(line, 5000.0), 0f)
    }

    @Test fun `render a preview`() {
        AgslProgram.bakeUniformsForPreview = true
        try {
            val line = line()
            LyricsLayoutEngine().layout(listOf(line), main, small, config, displayMode = "translate")
            val moments = listOf(-200.0, 300.0, 700.0, 1100.0, 1600.0, 2100.0, 2700.0, 3600.0, 4700.0, 5300.0)
            val frame = line.totalHeight + 46f
            val bitmap = Bitmap.createBitmap(width, (frame * moments.size + 20).toInt(), Bitmap.Config.ARGB_8888)
            val canvas = object : Canvas(bitmap) {
                override fun isHardwareAccelerated() = true
            }
            canvas.drawColor(Color.rgb(10, 10, 12))
            val ink = Color.rgb(255, 178, 122)
            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f; color = Color.argb(120, 255, 255, 255) }
            val text = Paint(main)
            for ((i, t) in moments.withIndex()) {
                canvas.save()
                canvas.translate(0f, 24f + i * frame - line.y)
                canvas.drawText("${t.toInt()} ms", width - margin - 70f, line.y + 14f, label)
                // The original, swept word by word at the same moment for reference.
                for (w in line.words) {
                    val p = ((t - w.startMs) / (w.endMs - w.startMs).coerceAtLeast(1L)).toFloat().coerceIn(0f, 1f)
                    val x = margin + w.xOffset
                    text.shader = KaraokeWipeShader.echo(x + w.width * p - 20f * (1 - p), 20f, Color.argb(90, 255, 178, 122), ink, ink, 0f)
                    canvas.drawText(w.text, x, line.y + w.yOffset + config.lineHeight * 0.78f, text)
                }
                small.color = ink; small.alpha = 255
                LyricsTranslationManager.drawTranslationSweep(
                    canvas, line, small, margin, config.backgroundLineHeight, alignEnd = false, maxWidth = width - 2 * margin,
                    progress = TranslationSweep.progress(line, t), glow = TranslationSweep.glow(line, t),
                    dimColor = Color.argb((255 * 0.34f).toInt(), 255, 178, 122),
                    litColor = Color.argb((255 * 0.92f).toInt(), 255, 178, 122),
                    hotColor = KaraokeWipeShader.mixColors(ink, Color.WHITE, 0.62f),
                )
                canvas.restore()
            }
            val out = File("build/theme-previews").apply { mkdirs() }
            File(out, "translation-sweep.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            AgslProgram.bakeUniformsForPreview = false
        }
    }
}
