package expo.modules.playerchrome

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.tan

/**
 * "Portadas StaySound": the cover drawn when something has no artwork (and for mixes and
 * playlists). Deterministic — the same name always gives the same cover — and built from the
 * brand's grammar: records, bands sliced at the logo's 40° and warm palettes with ink.
 *
 * Mirrors the approved preview (docs/previews/staysound-style.html): same FNV-1a hash,
 * same mulberry32 stream, same palettes and layouts, so web and Android agree.
 */
class StayCoverDrawable(
    seed: String,
    /** Corner radius in pixels; Glide placeholders don't get the image's transform, so clip here. */
    private val radius: Float = 0f,
    private val round: Boolean = false,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val clip = Path()
    private val oval = RectF()
    private val spec = StayCover.spec(seed)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        canvas.save()
        if (round || radius > 0f) {
            clip.reset(); oval.set(b)
            if (round) clip.addOval(oval, Path.Direction.CW) else clip.addRoundRect(oval, radius, radius, Path.Direction.CW)
            canvas.clipPath(clip)
        }
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.scale(b.width() / 100f, b.height() / 100f)
        canvas.clipRect(0f, 0f, 100f, 100f)
        StayCover.paint(canvas, spec, paint, path, oval)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

object StayCover {
    private val PALETTES = arrayOf(
        intArrayOf(0xFFD9472B.toInt(), 0xFFF2C14E.toInt(), 0xFF1C1C1C.toInt(), 0xFFF3EBDD.toInt()),
        intArrayOf(0xFF1F3B5A.toInt(), 0xFFE8DCC4.toInt(), 0xFFC8553D.toInt(), 0xFF0E1A26.toInt()),
        intArrayOf(0xFF2F4A3A.toInt(), 0xFF9BC4A5.toInt(), 0xFFF2E8CF.toInt(), 0xFF141A16.toInt()),
        intArrayOf(0xFF6B2D5C.toInt(), 0xFFF4B6C2.toInt(), 0xFFF0E3A0.toInt(), 0xFF1E0F1B.toInt()),
        intArrayOf(0xFFE9E4D8.toInt(), 0xFF1C1C1C.toInt(), 0xFFD9472B.toInt(), 0xFFB9B2A2.toInt()),
        intArrayOf(0xFF3C5BD8.toInt(), 0xFF84D2F6.toInt(), 0xFFF5F1E8.toInt(), 0xFF101A3D.toInt()),
        intArrayOf(0xFFE9A23B.toInt(), 0xFFB5452E.toInt(), 0xFFF0E3A0.toInt(), 0xFF2A1A12.toInt()),
        intArrayOf(0xFF0B0B0C.toInt(), 0xFFF4F4F5.toInt(), 0xFF8A8A8F.toInt(), 0xFF2A2A2D.toInt()),
    )
    private val K = tan(Math.toRadians(40.0)).toFloat()

    class Spec(val bg: Int, val a: Int, val b: Int, val c: Int, val layout: Int, val r: FloatArray)

    /** FNV-1a over UTF-16 code points, as in the preview. */
    fun hash(text: String): Int {
        var h = 0x811C9DC5.toInt()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            h = (h xor cp) * 16777619
            i += Character.charCount(cp)
        }
        return h
    }

    /** mulberry32, producing the first [n] draws. */
    private fun stream(seed: Int, n: Int): FloatArray {
        var a = if (seed == 0) 1 else seed
        return FloatArray(n) {
            a += 0x6D2B79F5
            var t = (a xor (a ushr 15)) * (1 or a)
            t = (t + ((t xor (t ushr 7)) * (61 or t))) xor t
            ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL).toFloat() / 4294967296f
        }
    }

    fun spec(seed: String): Spec {
        val r = stream(hash(seed), 24)
        val p = PALETTES[(r[0] * PALETTES.size).toInt().coerceIn(0, PALETTES.size - 1)]
        val flip = r[1] < .5f
        val bg = if (flip) p[0] else p[3]; val a = p[1]; val b = p[2]; val c = if (flip) p[3] else p[0]
        val layout = (r[2] * 5).toInt().coerceIn(0, 4)
        return Spec(bg, a, b, c, layout, r.copyOfRange(3, r.size))
    }

    internal fun paint(canvas: Canvas, s: Spec, paint: Paint, path: Path, oval: RectF) {
        var i = 0
        fun next() = s.r[(i++).coerceAtMost(s.r.size - 1)]
        paint.style = Paint.Style.FILL
        paint.color = s.bg; canvas.drawRect(0f, 0f, 100f, 100f, paint)

        fun slab(y: Float, h: Float, fill: Int) {
            val d = h / K
            path.reset(); path.moveTo(-20f, y + h); path.lineTo(-20f + d, y); path.lineTo(120f, y); path.lineTo(120f - d, y + h); path.close()
            paint.style = Paint.Style.FILL; paint.color = fill; canvas.drawPath(path, paint)
        }
        fun disc(x: Float, y: Float, rad: Float, fill: Int, groove: Int, label: Int) {
            paint.style = Paint.Style.FILL; paint.color = fill; canvas.drawCircle(x, y, rad, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
            paint.color = (groove and 0x00FFFFFF) or (0x38 shl 24)
            for (k in 1..3) canvas.drawCircle(x, y, rad * (.4f + k * .17f), paint)
            paint.style = Paint.Style.FILL; paint.color = label; canvas.drawCircle(x, y, rad * .3f, paint)
        }

        when (s.layout) {
            0 -> {
                slab(62f + next() * 18f, 14f, s.a)
                disc(30f + next() * 40f, 30f + next() * 30f, 30f + next() * 10f, s.b, s.bg, s.a)
            }
            1 -> {
                val n = 3 + (next() * 2).toInt()
                val colors = intArrayOf(s.a, s.b, s.c)
                for (k in 0 until n) slab(10f + k * (80f / n) + next() * 4f, 80f / n - 6f, colors[k % 3])
            }
            2 -> {
                paint.style = Paint.Style.FILL
                paint.color = s.a; canvas.drawCircle(50f, 50f, 34f, paint)
                canvas.save()
                path.reset(); path.moveTo(0f, 100f); path.lineTo(100f / K * .9f, 0f); path.lineTo(100f, 0f); path.lineTo(100f, 100f); path.close()
                canvas.clipPath(path)
                paint.color = s.b; canvas.drawCircle(50f, 50f, 34f, paint)
                canvas.restore()
            }
            3 -> {
                // The preview draws a fresh accent pick per record; keep that stream order.
                arrayOf(28f to 28f, 72f to 28f, 28f to 72f, 72f to 72f).forEachIndexed { k, (x, y) ->
                    val accent = (next() * 4).toInt()
                    disc(x, y, 18f, if (k == accent) s.a else s.b, s.bg, if (k % 2 == 1) s.c else s.a)
                }
            }
            else -> {
                paint.style = Paint.Style.FILL
                paint.color = s.a
                oval.set(-70f, 30f, 70f, 170f); canvas.drawArc(oval, 270f, 90f, true, paint)
                paint.color = s.b
                oval.set(54f, -46f, 146f, 46f); canvas.drawArc(oval, 90f, 90f, true, paint)
                slab(44f, 10f, s.c)
            }
        }
        // The signature: a small 40°-cut mark in the corner.
        path.reset(); path.moveTo(78f, 92f); path.lineTo(78f + 8f / K, 84f); path.lineTo(96f, 84f); path.lineTo(96f - 8f / K, 92f); path.close()
        paint.style = Paint.Style.FILL; paint.color = (s.c and 0x00FFFFFF) or (0xE6 shl 24); canvas.drawPath(path, paint)
    }

    /** Seed for a track/album/playlist: title and artist together, so namesakes differ. */
    fun seed(title: String, artist: String = "") = title + artist
}
