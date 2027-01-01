package expo.modules.equalizerview

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One equalizer band as drawn; [level] is in millibels. */
internal class EqBand(val index: Int, val hz: Double, val min: Float, val max: Float, var level: Float) {
    val label: String = if (hz >= 1000) String.format(Locale.US, "%.1fk", hz / 1000).replace(".0k", "k") else "${hz.roundToInt()}"
}

/**
 * The curve: a column per band, dragged vertically, joined by one smooth line. Drawn by hand
 * so a drag only repaints this view instead of rebuilding a list of sliders.
 */
internal class EqualizerBandsView(context: Context) : View(context) {
    var bands: List<EqBand> = emptyList()
        set(value) {
            val from = shown
            field = value
            shown = FloatArray(value.size) { i -> value[i].level }
            glide?.cancel(); glide = null
            // A preset moves the whole curve: let it travel there instead of jumping.
            if (dragging < 0 && motion && from.size == shown.size && !from.contentEquals(shown) && isAttachedToWindow) {
                val to = shown
                shown = from.copyOf()
                glide = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 420L; interpolator = PathInterpolator(.2f, .9f, .25f, 1f)
                    addUpdateListener { a -> val t = a.animatedValue as Float; for (i in shown.indices) shown[i] = from[i] + (to[i] - from[i]) * t; invalidate() }
                    start()
                }
            }
            invalidate()
        }
    var motion = true
    /** Levels as drawn; they lag behind [bands] while the curve travels. */
    private var shown = FloatArray(0)
    private var glide: ValueAnimator? = null
    private var halo = 0f
    private var haloAnimator: ValueAnimator? = null
    private var haloBand = -1
    var accent = 0xFFFFA31A.toInt()
    var ink = 0xFFFFFFFF.toInt()
    var muted = 0xFF9A9A9A.toInt()
    var dark = true
    var typeface: Typeface? = null
    /** Called on every step of a drag, and once more with `done` when the finger lifts. */
    var onLevel: ((band: EqBand, done: Boolean) -> Unit)? = null
    /** The band under the finger; incoming snapshots must not move it. */
    var dragging = -1
        private set

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val curve = Path()
    private val top get() = paddingTop + 34 * density
    private val bottom get() = height - paddingBottom - 30 * density
    private fun columnX(position: Int) = paddingLeft + (width - paddingLeft - paddingRight) * (position + 0.5f) / bands.size
    private fun levelY(position: Int, band: EqBand) = bottom - ((shown.getOrNull(position) ?: band.level) - band.min) / (band.max - band.min) * (bottom - top)

    override fun onDraw(canvas: Canvas) {
        if (bands.isEmpty()) return
        text.typeface = typeface
        val middle = (top + bottom) / 2f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        paint.color = ColorUtils.setAlphaComponent(muted, if (dark) 70 else 120)
        canvas.drawLine(paddingLeft.toFloat(), middle, (width - paddingRight).toFloat(), middle, paint)

        curve.reset()
        bands.forEachIndexed { position, band ->
            val x = columnX(position); val y = levelY(position, band)
            if (position == 0) curve.moveTo(x, y) else {
                val previousX = columnX(position - 1); val previousY = levelY(position - 1, bands[position - 1])
                val bend = (x - previousX) / 2f
                curve.cubicTo(previousX + bend, previousY, x - bend, y, x, y)
            }
        }
        paint.strokeWidth = 2f * density
        paint.color = ColorUtils.setAlphaComponent(accent, if (dark) 150 else 180)
        canvas.drawPath(curve, paint)

        bands.forEachIndexed { position, band ->
            val x = columnX(position); val y = levelY(position, band)
            val active = position == dragging
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = ColorUtils.setAlphaComponent(muted, if (dark) 60 else 105)
            canvas.drawLine(x, top, x, bottom, paint)
            paint.strokeWidth = 4f * density
            paint.color = accent
            canvas.drawLine(x, middle, x, y, paint)
            paint.style = Paint.Style.FILL
            val lift = if (position == haloBand) halo else 0f
            if (lift > 0f) {
                paint.color = ColorUtils.setAlphaComponent(accent, (56 * lift.coerceAtMost(1f)).toInt())
                canvas.drawCircle(x, y, (10f + 11f * lift) * density, paint)
            }
            paint.color = accent
            canvas.drawCircle(x, y, (9f + 2f * lift) * density, paint)

            text.textSize = 12f * density
            text.color = if (active) accent else ink
            canvas.drawText(readout(band.level), x, top - 16f * density, text)
            text.color = muted
            canvas.drawText(band.label, x, bottom + 24f * density, text)
        }
    }

    private fun readout(level: Float) = if (abs(level) < 5f) "0" else String.format(Locale.US, "%+.1f", level / 100f).removeSuffix(".0")
    private fun light(on: Boolean) {
        haloAnimator?.cancel()
        haloAnimator = ValueAnimator.ofFloat(halo, if (on) 1f else 0f).apply {
            duration = if (!motion) 0L else if (on) 160L else 260L; interpolator = PathInterpolator(.2f, .9f, .25f, 1f)
            addUpdateListener { halo = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        glide?.cancel(); glide = null; haloAnimator?.cancel(); halo = 0f
        shown = FloatArray(bands.size) { bands[it].level }
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bands.isEmpty() || !isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The page scrolls vertically; a band drag must win that gesture.
                parent?.requestDisallowInterceptTouchEvent(true)
                val column = (width - paddingLeft - paddingRight).toFloat() / bands.size
                dragging = ((event.x - paddingLeft) / column).toInt().coerceIn(0, bands.size - 1)
                glide?.cancel(); glide = null; shown = FloatArray(bands.size) { bands[it].level }
                haloBand = dragging; light(true)
                move(event.y, false)
            }
            MotionEvent.ACTION_MOVE -> if (dragging >= 0) move(event.y, false)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging >= 0) {
                val band = bands[dragging]
                dragging = -1; light(false)
                invalidate()
                onLevel?.invoke(band, true)
            }
        }
        return true
    }

    private fun move(y: Float, done: Boolean) {
        val band = bands[dragging]
        val fraction = ((bottom - y) / (bottom - top)).coerceIn(0f, 1f)
        // Half-decibel steps, with a small detent at zero so "flat" is easy to hit.
        var level = ((band.min + fraction * (band.max - band.min)) / 50f).roundToInt() * 50f
        if (abs(level) < 75f) level = 0f
        level = level.coerceIn(band.min, band.max)
        if (level == band.level && !done) { invalidate(); return }
        // The finger feels the centre line go by.
        if (level == 0f && band.level != 0f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        band.level = level; shown.let { if (dragging in it.indices) it[dragging] = level }
        invalidate()
        onLevel?.invoke(band, done)
    }
}
