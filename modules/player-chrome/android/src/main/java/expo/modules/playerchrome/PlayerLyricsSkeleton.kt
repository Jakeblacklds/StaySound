package expo.modules.playerchrome

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils

/**
 * The lyrics that are on their way: a still layout of word blocks on KaraokeView's
 * grid, with the focus phrase being "sung" by the same left-to-right fill the real
 * words get. One thing moves, and it is the thing this screen is about.
 */
internal class PlayerLyricsSkeleton(context: Context) : View(context) {
    private val base = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 11f * resources.displayMetrics.scaledDensity
    }
    private val matrix = Matrix()
    private val rect = RectF()
    private var start = SystemClock.uptimeMillis()
    private var ink = Color.WHITE
    private var accent = Color.WHITE
    private var dark = true
    private var active = false
    private var contentTop = 24f
    private var captionBottom = 20f
    private var rows = emptyList<Row>()
    private var feather = 0f
    private val density get() = resources.displayMetrics.density
    private class Row(val y: Float, val height: Float, val focus: Boolean, val words: List<Pair<Float, Float>>)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Buscando letras"
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    fun colors(ink: Int, accent: Int, dark: Boolean) {
        if (this.ink == ink && this.accent == accent && this.dark == dark) return
        this.ink = ink; this.accent = accent; this.dark = dark
        buildFill(); invalidate()
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        if (value) start = SystemClock.uptimeMillis()
        invalidate()
    }

    /** Keep the placeholder below the artwork/metadata even on short screens. */
    fun setContentInsets(top: Float, bottom: Float = 20f) {
        if (contentTop == top && captionBottom == bottom) return
        contentTop = top; captionBottom = bottom
        layoutRows(); invalidate()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown) invalidate()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutRows(); buildFill()
    }

    private fun layoutRows() {
        val stage = height / density
        val available = width / density - 56f // The lyrics pane's 28dp side margins.
        if (available <= 0f) { rows = emptyList(); return }
        val font = (width / density * .07f).coerceIn(28f, 37.6f)
        val leading = font * 1.18f
        val barHeight = font * .68f
        val gap = font * .28f
        val out = mutableListOf<Row>()
        // The focus center stays on KaraokeView's 38% scroll anchor. The label
        // has its own space at the bottom; placeholders never run beneath it.
        val bottom = stage - captionBottom - 34f
        val focusTop = maxOf(contentTop, stage * .38f - leading)
        fun phrase(widths: FloatArray, top: Float, focus: Boolean): Float {
            var y = top; var x = 0f
            var words = mutableListOf<Pair<Float, Float>>()
            fun finish() {
                if (words.isNotEmpty() && y >= contentTop && y + barHeight <= bottom) {
                    out += Row(y, barHeight, focus, words)
                }
                words = mutableListOf(); x = 0f
            }
            for (em in widths) {
                val word = minOf(em * font, available)
                if (x > 0f && x + word > available) { finish(); y += leading }
                words += x to word; x += word + gap
            }
            finish()
            return y + leading + 10f
        }
        phrase(floatArrayOf(2.4f, 1.5f, 2.8f), focusTop - leading - 18f, false)
        var next = phrase(floatArrayOf(3.6f, 2.1f, 3.0f, 1.8f), focusTop, true)
        for (widths in arrayOf(floatArrayOf(2.9f, 1.7f, 3.5f), floatArrayOf(1.9f, 3.8f), floatArrayOf(3.1f, 2.2f, 1.6f))) {
            next = phrase(widths, next, false)
        }
        rows = out
    }

    private fun buildFill() {
        // Lit behind the head, nothing ahead of it, with the karaoke wipe's soft edge.
        feather = dp(30f)
        val color = alphaColor(ColorUtils.blendARGB(ink, accent, .42f), if (dark) .62f else .58f)
        lit.shader = LinearGradient(0f, 0f, feather, 0f, color, alphaColor(color, 0f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val animate = active && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())
        // The fill crosses the phrase, rests on it, lets go, and waits a breath.
        val now = if (animate) ((SystemClock.uptimeMillis() - start) % CYCLE_MS).toFloat() else -1f
        val t = (now / SWEEP_MS).coerceIn(0f, 1f)
        val travel = t * t * (3f - 2f * t)
        val glow = if (now < 0f) 0f else 1f - ((now - SWEEP_MS - HOLD_MS) / RELEASE_MS).coerceIn(0f, 1f)

        var sung = 0f
        for (row in rows) if (row.focus) sung += row.words.last().let { it.first + it.second }
        val head = travel * (sung + feather / density)

        val focusInk = ColorUtils.blendARGB(ink, accent, .18f)
        val stage = height / density
        val radius = dp(4f)
        var passed = 0f
        for (row in rows) {
            // Rows thin out toward the caption, the way lyrics fade at the pane's edge.
            val edge = ((stage - captionBottom - 34f - row.y) / 72f).coerceIn(0f, 1f)
            base.color = alphaColor(if (row.focus) focusInk else ink,
                (if (row.focus) .17f else if (dark) .085f else .10f) * edge)
            for ((x, width) in row.words) {
                rect.set(dp(28f + x), dp(row.y), dp(28f + x + width), dp(row.y + row.height))
                canvas.drawRoundRect(rect, radius, radius, base)
            }
            if (!row.focus || glow <= 0f) continue
            matrix.setTranslate(dp(28f + head - passed) - feather, 0f)
            lit.shader?.setLocalMatrix(matrix)
            lit.alpha = (255f * glow * edge).toInt()
            for ((x, width) in row.words) {
                rect.set(dp(28f + x), dp(row.y), dp(28f + x + width), dp(row.y + row.height))
                canvas.drawRoundRect(rect, radius, radius, lit)
            }
            passed += row.words.last().let { it.first + it.second }
        }
        label.color = alphaColor(ink, if (dark) .62f else .65f)
        val caption = "Buscando letras"
        canvas.drawText(caption, (width - label.measureText(caption)) / 2f, height - dp(captionBottom), label)
        if (animate && isAttachedToWindow && isShown && windowVisibility == VISIBLE) postInvalidateOnAnimation()
    }

    private companion object {
        const val SWEEP_MS = 1900f
        const val HOLD_MS = 350f
        const val RELEASE_MS = 650f
        const val CYCLE_MS = 3300L
    }
}
