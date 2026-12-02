package expo.modules.nearbyshare

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.facebook.react.common.assets.ReactFontManager

internal fun View.dp(value: Float) = value * resources.displayMetrics.density
internal fun View.px(value: Int) = dp(value.toFloat()).toInt()
internal fun alphaColor(ink: Int, alpha: Float) = ColorUtils.setAlphaComponent(ink, (255 * alpha).toInt().coerceIn(0, 255))

internal fun Context.shareText(size: Float, weight: Int, ink: Int) = TextView(this).apply {
    textSize = size
    includeFontPadding = false
    setSingleLine(true)
    ellipsize = TextUtils.TruncateAt.END
    typeface = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, assets)
    setTextColor(ink)
}

internal fun roundSurface(ink: Int, radius: Float) = GradientDrawable().apply { setColor(ink); cornerRadius = radius }

/** Accent from the request may lack contrast on the sheet; clamp lightness for the sheet's mode. */
internal fun readableAccent(accent: Int, dark: Boolean = true): Int {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(accent, hsl)
    hsl[2] = if (dark) hsl[2].coerceIn(0.58f, 0.78f) else hsl[2].coerceIn(0.18f, 0.44f)
    return ColorUtils.HSLToColor(hsl)
}

/**
 * A record: grooves, an accent label with the person's initial, and the transfer drawn as a
 * groove of accent light running around the rim. Searching radiates rings; transferring spins.
 */
internal class DiscView(context: Context) : View(context) {
    var accent = Color.WHITE
        set(value) { field = value; invalidate() }
    var initial = ""
        set(value) { field = value; invalidate() }
    /** 0..1 fills the rim; null hides it. */
    var progress: Float? = null
        set(value) { field = value; updateMotion(); invalidate() }
    var searching = false
        set(value) { field = value; updateMotion(); invalidate() }
    var done = false
        set(value) { field = value; updateMotion(); invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = ReactFontManager.getInstance().getTypeface("StaySound", 800, false, context.assets)
    }
    private val arc = RectF()
    private var phase = 0f
    private var shown = 0f
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            // The rim eases toward the real progress instead of jumping between payload updates.
            progress?.let { target -> shown += (target - shown) * 0.18f }
            invalidate()
        }
    }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun updateMotion() {
        val moving = isAttachedToWindow && (searching || (progress != null && !done))
        if (moving && !clock.isStarted) clock.start() else if (!moving && clock.isStarted) clock.cancel()
        if (done) shown = 1f
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); updateMotion() }
    override fun onDetachedFromWindow() { clock.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val outer = minOf(width, height) / 2f - dp(if (searching) 2f else 6f)
        val disc = if (searching) outer * 0.58f else outer

        if (searching) for (i in 0 until 3) {
            val t = (phase + i / 3f) % 1f
            paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1.5f)
            paint.color = alphaColor(accent, 0.42f * (1 - t))
            canvas.drawCircle(cx, cy, disc + (outer - disc) * t, paint)
        }

        paint.style = Paint.Style.FILL; paint.color = 0xff0c0c0f.toInt()
        canvas.drawCircle(cx, cy, disc, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(0.8f)
        var groove = disc * 0.92f
        while (groove > disc * 0.48f) {
            paint.color = 0x14ffffff
            canvas.drawCircle(cx, cy, groove, paint); groove -= dp(3.2f)
        }
        // A sheen that turns with the record while it plays the transfer.
        if (progress != null && !done) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = disc * 0.4f
            paint.color = 0x10ffffff
            arc.set(cx - disc * 0.72f, cy - disc * 0.72f, cx + disc * 0.72f, cy + disc * 0.72f)
            canvas.drawArc(arc, phase * 360f, 38f, false, paint)
            canvas.drawArc(arc, phase * 360f + 180f, 38f, false, paint)
        }

        paint.style = Paint.Style.FILL; paint.color = accent
        canvas.drawCircle(cx, cy, disc * 0.4f, paint)
        if (initial.isNotEmpty()) {
            label.textSize = disc * 0.36f
            label.color = if (ColorUtils.calculateLuminance(accent) > 0.45) 0xff0c0c0f.toInt() else Color.WHITE
            canvas.drawText(initial, cx, cy - (label.descent() + label.ascent()) / 2f, label)
        } else {
            paint.color = 0xff0c0c0f.toInt(); canvas.drawCircle(cx, cy, disc * 0.06f, paint)
        }

        val value = progress ?: return
        val rim = disc + dp(4f)
        arc.set(cx - rim, cy - rim, cx + rim, cy + rim)
        paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND; paint.strokeWidth = dp(3f)
        paint.color = alphaColor(accent, 0.16f); canvas.drawCircle(cx, cy, rim, paint)
        paint.color = accent
        val sweep = if (done) 360f else (if (value <= 0f) 0f else maxOf(shown, 0.02f) * 360f)
        if (value <= 0f && !done) canvas.drawArc(arc, phase * 360f - 90f, 54f, false, paint)
        else canvas.drawArc(arc, -90f, sweep, false, paint)
    }
}

internal fun initialOf(name: String) = name.trim().firstOrNull()?.uppercaseChar()?.toString().orEmpty()
