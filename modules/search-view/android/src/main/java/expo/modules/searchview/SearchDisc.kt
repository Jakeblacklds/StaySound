package expo.modules.searchview

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.tan

/**
 * Six steps of a Soulseek download as slim segments whose ends are cut at the logo's 40°.
 * Filled segments ease in; the current one breathes.
 */
internal class StepBarView(context: Context, private val style: SearchStyle) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var step = 0
    private var shown = 0f
    private var animator: ValueAnimator? = null
    private val slant = 3f * density / tan(Math.toRadians(40.0)).toFloat()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun bind(value: Int, animate: Boolean) {
        if (value == step) { invalidate(); return }
        step = value
        animator?.cancel()
        if (!animate || !SearchMotion.enabled()) { shown = value.toFloat(); invalidate(); return }
        animator = ValueAnimator.ofFloat(shown, value.toFloat()).apply {
            duration = 320; interpolator = SearchMotion.SETTLE
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val gap = 3f * density
        val n = 6
        val segment = (width - gap * (n - 1)) / n
        val h = height.toFloat()
        for (i in 0 until n) {
            val x = i * (segment + gap)
            paint.color = androidx.core.graphics.ColorUtils.setAlphaComponent(style.ink(), if (style.dark) 31 else 38)
            drawSegment(canvas, x, segment, h)
            val fill = (shown - i).coerceIn(0f, 1f)
            if (fill > 0f) {
                paint.color = style.ink()
                drawSegment(canvas, x, segment * fill, h)
            }
        }
    }

    private fun drawSegment(canvas: Canvas, x: Float, w: Float, h: Float) {
        if (w <= 0f) return
        path.reset()
        path.moveTo(x + slant.coerceAtMost(w), 0f); path.lineTo(x + w, 0f)
        path.lineTo(x + (w - slant).coerceAtLeast(0f), h); path.lineTo(x, h); path.close()
        canvas.drawPath(path, paint)
    }
}
