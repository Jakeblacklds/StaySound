package expo.modules.karaokeview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders every full-player spectrum theme with real Skia (AGSL included) into
 * build/theme-previews, so a theme can be judged without a device build.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpectrumThemePreviewTest {
    private val density = 2f
    private val width = 720
    private val height = 1560
    private val bands = 28

    /** A plausible mix: kick every 500 ms, a mid chord bed, hats on the off-beat. */
    private fun synthBands(timeMs: Float, out: FloatArray) {
        val beat = (timeMs % 500f) / 500f
        val kick = exp(-beat * 7f)
        val hat = exp(-(((timeMs + 250f) % 250f) / 250f) * 9f)
        for (i in 0 until bands) {
            val f = i / (bands - 1f)
            val low = exp(-f * 9f) * (0.25f + 0.95f * kick)
            val mid = exp(-((f - 0.42f) / 0.2f).pow(2)) * (0.34f + 0.2f * sin(timeMs * 0.004f + i * 0.9f))
            val air = exp(-((f - 0.85f) / 0.14f).pow(2)) * 0.5f * hat
            out[i] = (low + mid + air).coerceIn(0f, 1.4f)
        }
    }

    /** A stand-in cover with enough edges and type to show what the glass does to it. */
    private fun coverBitmap(accent: Int, size: Int): Bitmap {
        val cover = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(cover)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val half = size / 2f
        canvas.clipPath(android.graphics.Path().apply { addCircle(half, half, half, android.graphics.Path.Direction.CW) })
        paint.shader = RadialGradient(
            half * 0.7f, half * 0.65f, size * 0.75f,
            intArrayOf(Color.rgb(226, 92, 40), Color.rgb(120, 26, 30), Color.rgb(24, 20, 60)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        paint.shader = null
        canvas.save()
        canvas.rotate(-24f, half, half)
        paint.color = Color.rgb(20, 18, 52)
        for (i in 0 until 5) canvas.drawRect(size * 0.2f, size * (0.24f + i * 0.09f), size * 1.1f, size * (0.29f + i * 0.09f), paint)
        paint.color = Color.WHITE
        paint.isFakeBoldText = true
        paint.textSize = size * 0.085f
        canvas.drawText("ARMIN VAN BUUREN", size * 0.30f, size * 0.80f, paint)
        canvas.restore()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.4f * density
        paint.color = Color.argb(150, Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawCircle(half, half, half * 0.976f - paint.strokeWidth / 2, paint)
        paint.strokeWidth = 1.2f * density
        paint.color = Color.argb(60, 255, 255, 255)
        canvas.drawCircle(half, half, half * 0.72f, paint)
        canvas.drawCircle(half, half, half * 0.29f, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(170, 40, 40, 60)
        canvas.drawCircle(half, half, half * 0.14f, paint)
        return cover
    }

    private fun drawChrome(
        canvas: Canvas,
        accent: Int,
        discRadius: Float,
        focusY: Float,
        lens: ((Float, Float, Float) -> android.graphics.RuntimeShader?)? = null,
    ) {
        val cx = width / 2f
        val cy = height * focusY
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val cover = coverBitmap(accent, (discRadius * 2f).toInt())
        val coverShader = android.graphics.BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        coverShader.setLocalMatrix(android.graphics.Matrix().apply { setTranslate(cx - discRadius, cy - discRadius) })
        val glass = lens?.invoke(cx, cy, discRadius)
        if (glass != null) {
            glass.setInputShader("content", coverShader)
            paint.shader = glass
        } else {
            paint.shader = coverShader
        }
        canvas.drawCircle(cx, cy, discRadius, paint)
        paint.shader = null

        paint.color = Color.WHITE
        paint.textSize = 30f * density
        paint.isFakeBoldText = true
        val left = 38f * density
        val textTop = cy + discRadius + 62f * density
        canvas.drawText("Another You", left, textTop, paint)
        paint.color = accent
        paint.isFakeBoldText = false
        paint.textSize = 18f * density
        canvas.drawText("Armin van Buuren", left, textTop + 28f * density, paint)
        paint.textSize = 19f * density
        paint.isFakeBoldText = true
        canvas.drawText("Just looking for another you", left + 20f * density, textTop + 110f * density, paint)
        paint.color = Color.argb(70, 255, 255, 255)
        canvas.drawRect(left, textTop + 200f * density, width - left, textTop + 202f * density, paint)
        paint.color = accent
        canvas.drawCircle(cx, textTop + 262f * density, 33f * density, paint)
    }

    private fun render(
        theme: KaraokeSpectrumRenderer.Theme,
        name: String,
        accent: Int,
        background: Int,
        glass: Boolean = false,
    ) {
        AgslProgram.bakeUniformsForPreview = true
        val renderer = KaraokeSpectrumRenderer(density, bands)
        val focusY = 0.33f
        val discRadius = width * 0.40f
        renderer.setAnchorMode(KaraokeSpectrumRenderer.AnchorMode.ARTWORK)
        renderer.setTheme(theme)
        renderer.setGlowColor(accent)
        renderer.setFocusY(focusY)
        renderer.setArtworkSize(discRadius * 2f)
        renderer.setParticleIntensity(0.62f)

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // Skia's raster backend runs AGSL fine; only the framework's software-canvas
        // guard refuses it, so present this canvas as accelerated.
        val canvas = object : Canvas(bitmap) {
            override fun isHardwareAccelerated() = true
        }
        val levels = FloatArray(bands)
        val outDir = File("build/theme-previews").apply { mkdirs() }
        // Frames: on the kick, between kicks, and paused.
        val captures = mapOf(4060 to "hit", 4300 to "rest", 4760 to "wake")
        var time = 0
        while (time <= 4760) {
            synthBands(time.toFloat(), levels)
            canvas.drawColor(background)
            renderer.draw(canvas, levels, width, height, time.toLong(), true, 1f)
            captures[time]?.let { label ->
                // The player lays a scrim over the spectrum before the artwork and text.
                canvas.drawColor(Color.argb((0.46f * 255).toInt(), 5, 4, 11))
                val beat = FloatArray(4)
                renderer.readBeat(beat)
                drawChrome(canvas, accent, discRadius, focusY, if (!glass) null else { x, y, radius ->
                    KaraokeLensShader.build(
                        centerX = x, centerY = y, radius = radius, amount = 1f, timeSec = time / 1000f,
                        rippleAge = beat[0], rippleSeconds = KaraokeSpectrumRenderer.LENS_RIPPLE_SECONDS,
                        rippleStrength = beat[1], breath = beat[2],
                        hot = luminousTint(accent, lift = 0.78f, satBoost = 0.04f),
                    )
                })
                File(outDir, "$name-$label.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            // Coarse steps while the envelopes settle, fine ones around the captures.
            time += if (time < 3600) 40 else 20
        }
        assertTrue(File(outDir, "$name-hit.png").length() > 0)
    }

    /** The lyrics screen: a 96dp disc in the header, the words in the middle, transport below. */
    private fun renderLyrics(theme: KaraokeSpectrumRenderer.Theme, name: String, accent: Int, background: Int) {
        AgslProgram.bakeUniformsForPreview = true
        val renderer = KaraokeSpectrumRenderer(density, bands)
        val top = 34f * density
        val discRadius = 48f * density
        val discX = 28f * density + discRadius
        val discY = top + 84f * density + discRadius
        renderer.setAnchorMode(KaraokeSpectrumRenderer.AnchorMode.ARTWORK)
        renderer.setCompact(true)
        renderer.setTheme(theme)
        renderer.setGlowColor(accent)
        renderer.setFocusX(discX / width)
        renderer.setFocusY(discY / height)
        renderer.setArtworkSize(discRadius * 2f)
        renderer.setParticleIntensity(0.42f)

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = object : Canvas(bitmap) {
            override fun isHardwareAccelerated() = true
        }
        val levels = FloatArray(bands)
        val outDir = File("build/theme-previews").apply { mkdirs() }
        val captures = mapOf(4060 to "hit", 4300 to "rest", 4760 to "wake")
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var time = 0
        while (time <= 4760) {
            synthBands(time.toFloat(), levels)
            canvas.drawColor(background)
            renderer.draw(canvas, levels, width, height, time.toLong(), true, 1f)
            captures[time]?.let { label ->
                // PlayerLyricsPane's layers above the spectrum: scrim, then the two fades.
                canvas.drawColor(0x42000000)
                paint.shader = LinearGradient(
                    0f, 0f, 0f, 252f * density,
                    intArrayOf(withAlpha(background, 0.78f), withAlpha(background, 0.52f), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, width.toFloat(), 252f * density, paint)
                paint.shader = LinearGradient(
                    0f, height - 300f * density, 0f, height.toFloat(),
                    Color.TRANSPARENT, 0x6b000000, Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, height - 300f * density, width.toFloat(), height.toFloat(), paint)
                paint.shader = null

                val beat = FloatArray(4)
                renderer.readBeat(beat)
                val cover = coverBitmap(accent, (discRadius * 2f).toInt())
                val coverShader = android.graphics.BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                coverShader.setLocalMatrix(android.graphics.Matrix().apply { setTranslate(discX - discRadius, discY - discRadius) })
                val glass = if (theme != KaraokeSpectrumRenderer.Theme.REFRACTION_VEIL) null else KaraokeLensShader.build(
                    centerX = discX, centerY = discY, radius = discRadius, amount = 1f, timeSec = time / 1000f,
                    rippleAge = beat[0], rippleSeconds = KaraokeSpectrumRenderer.LENS_RIPPLE_SECONDS,
                    rippleStrength = beat[1], breath = beat[2],
                    hot = luminousTint(accent, lift = 0.78f, satBoost = 0.04f),
                )
                glass?.setInputShader("content", coverShader)
                paint.shader = glass ?: coverShader
                canvas.drawCircle(discX, discY, discRadius, paint)
                paint.shader = null

                val textLeft = 144f * density
                paint.color = Color.WHITE
                paint.isFakeBoldText = true
                paint.textSize = 24f * density
                canvas.drawText("Another You", textLeft, top + 122f * density, paint)
                paint.isFakeBoldText = false
                paint.color = Color.argb(190, 255, 255, 255)
                paint.textSize = 19f * density
                canvas.drawText("Armin van Buuren", textLeft, top + 152f * density, paint)

                paint.isFakeBoldText = true
                paint.textSize = 26f * density
                val lines = listOf(
                    "I don't wanna waste", "another minute", "Just looking for", "another you",
                    "Every face I see", "is a stranger", "Calling out your name", "in the dark",
                )
                lines.forEachIndexed { index, line ->
                    paint.color = when (index) {
                        2 -> Color.WHITE
                        else -> Color.argb(96, 255, 255, 255)
                    }
                    canvas.drawText(line, 28f * density, 250f * density + index * 46f * density, paint)
                }
                paint.color = Color.argb(70, 255, 255, 255)
                canvas.drawRect(28f * density, height - 150f * density, width - 28f * density, height - 148f * density, paint)
                paint.color = accent
                canvas.drawCircle(width / 2f, height - 66f * density, 31f * density, paint)

                File(outDir, "$name-$label.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            time += if (time < 3600) 40 else 20
        }
        assertTrue(File(outDir, "$name-hit.png").length() > 0)
    }

    private fun withAlpha(color: Int, alpha: Float) =
        Color.argb((alpha * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    /** The dot matrix across one bar, full size, so its blobs and its reaction can be judged. */
    private fun renderMatrix(name: String, w: Int, h: Int, dens: Float, accent: Int, background: Int, scrim: Float) {
        AgslProgram.bakeUniformsForPreview = true
        val renderer = KaraokeSpectrumRenderer(dens, bands)
        renderer.setAnchorMode(KaraokeSpectrumRenderer.AnchorMode.ARTWORK)
        renderer.setTheme(KaraokeSpectrumRenderer.Theme.AURORA)
        renderer.setGlowColor(accent)
        renderer.setFocusY(0.33f)
        renderer.setParticleIntensity(0.42f)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = object : Canvas(bitmap) {
            override fun isHardwareAccelerated() = true
        }
        val levels = FloatArray(bands)
        val outDir = File("build/theme-previews").apply { mkdirs() }
        // 6000 is a kick; then the same kick 60, 140, 260 and 420 ms later, and a bar on.
        val captures = mapOf(5980 to "a-antes", 6060 to "b-60ms", 6140 to "c-140ms", 6260 to "d-260ms", 6420 to "e-420ms", 8240 to "f-otro-compas")
        var previous: IntArray? = null
        val report = StringBuilder()
        var time = 0
        while (time <= 8240) {
            synthBands(time.toFloat(), levels)
            val capture = captures[time]
            // Frame-to-frame change is measured through the whole bar starting at 6000.
            val measured = time in 5980..6500
            canvas.save()
            if (capture == null && !measured) canvas.clipRect(0, 0, 2, 2)
            canvas.drawColor(background)
            renderer.draw(canvas, levels, w, h, time.toLong(), true, 1f)
            canvas.restore()
            if (measured) {
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                previous?.let { before ->
                    var sum = 0L
                    for (i in pixels.indices step 7) sum += kotlin.math.abs(Color.green(pixels[i]) - Color.green(before[i]))
                    val beat = FloatArray(4)
                    renderer.readMatrixBeat(beat)
                    report.append(time).append(" ms  cambio=").append("%.3f".format(sum * 7f / pixels.size))
                        .append("  pulso=").append("%.2f".format(beat[0])).append('\n')
                }
                previous = pixels
            }
            if (capture != null) {
                val shot = bitmap.copy(Bitmap.Config.ARGB_8888, true)
                Canvas(shot).drawColor(Color.argb((scrim * 255).toInt(), 5, 4, 11))
                File(outDir, "$name-$capture.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            time += 20
        }
        File(outDir, "$name-cambio.txt").writeText(report.toString())
        assertTrue(File(outDir, "$name-a-antes.png").length() > 0)
    }

    /**
     * A minute of the dot matrix at quarter size, one frame every six seconds, plus how
     * much of the screen is lit each second: blobs should come and go, never flood or vanish.
     */
    @Test
    fun `renders a minute of the dot matrix`() {
        AgslProgram.bakeUniformsForPreview = true
        val w = 270
        val h = 585
        val renderer = KaraokeSpectrumRenderer(0.75f, bands)
        renderer.setAnchorMode(KaraokeSpectrumRenderer.AnchorMode.ARTWORK)
        renderer.setTheme(KaraokeSpectrumRenderer.Theme.AURORA)
        renderer.setGlowColor(Color.rgb(240, 150, 48))
        renderer.setFocusY(0.33f)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = object : Canvas(bitmap) {
            override fun isHardwareAccelerated() = true
        }
        val levels = FloatArray(bands)
        val lit = StringBuilder()
        val strip = Bitmap.createBitmap(w * 12, h, Bitmap.Config.ARGB_8888)
        val stripCanvas = Canvas(strip)
        var time = 0
        while (time <= 72000) {
            synthBands(time.toFloat(), levels)
            val shot = time % 1000 == 0 && time > 0
            canvas.save()
            if (!shot) canvas.clipRect(0, 0, 2, 2)
            canvas.drawColor(Color.BLACK)
            renderer.draw(canvas, levels, w, h, time.toLong(), true, 1f)
            canvas.restore()
            if (shot) {
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                var sum = 0L
                for (pixel in pixels) sum += Color.red(pixel)
                lit.append(time / 1000).append(':').append("%.1f".format(sum.toFloat() / pixels.size)).append(' ')
                if (time % 6000 == 0) stripCanvas.drawBitmap(bitmap, (w * (time / 6000 - 1)).toFloat(), 0f, null)
            }
            time += 20
        }
        val outDir = File("build/theme-previews").apply { mkdirs() }
        File(outDir, "matriz-minuto.txt").writeText(lit.toString())
        File(outDir, "matriz-minuto.png").outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(File(outDir, "matriz-minuto.png").length() > 0)
    }


    @Test
    fun `renders the dot matrix on a phone`() =
        renderMatrix("matriz-android", 1080, 2340, 3f, Color.rgb(240, 150, 48), Color.rgb(13, 12, 30), 0.5f)

    @Test
    fun `renders the dot matrix on the lyrics screen`() =
        renderLyrics(KaraokeSpectrumRenderer.Theme.AURORA, "letras-psicodelia", Color.rgb(240, 150, 48), Color.rgb(13, 12, 30))

    @Test
    fun `renders the stage theme on the lyrics screen`() =
        renderLyrics(KaraokeSpectrumRenderer.Theme.COLUMNS, "letras-escenario", Color.rgb(240, 150, 48), Color.rgb(13, 12, 30))

    @Test
    fun `renders the waveform theme on the lyrics screen`() =
        renderLyrics(KaraokeSpectrumRenderer.Theme.WAVEFORM_ARC, "letras-waveform", Color.rgb(240, 150, 48), Color.rgb(13, 12, 30))

    @Test
    fun `renders the refraction theme on the lyrics screen`() =
        renderLyrics(KaraokeSpectrumRenderer.Theme.REFRACTION_VEIL, "letras-refraccion", Color.rgb(240, 150, 48), Color.rgb(13, 12, 30))

    @Test
    fun `renders the stage theme`() =
        render(KaraokeSpectrumRenderer.Theme.COLUMNS, "escenario", Color.rgb(240, 150, 48), Color.rgb(13, 12, 30))

    @Test
    fun `renders the waveform theme`() =
        render(KaraokeSpectrumRenderer.Theme.WAVEFORM_ARC, "waveform", Color.rgb(240, 150, 48), Color.rgb(13, 12, 30))

    @Test
    fun `renders the refraction ambience`() =
        render(
            KaraokeSpectrumRenderer.Theme.REFRACTION_VEIL, "refraccion",
            Color.rgb(240, 150, 48), Color.rgb(13, 12, 30), glass = true,
        )
}
