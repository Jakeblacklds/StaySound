package expo.modules.searchview

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import kotlin.math.tan

/**
 * A song's artwork that becomes a record while it is being fetched from Soulseek: the square
 * cover rounds into a disc, grows grooves and a label hole, and spins — slowly while we look
 * for someone who has it, faster once bytes arrive. The outer ring is the real progress.
 * When the file is ready the disc lands back into a cover with one settling turn.
 */
internal class DiscArtworkView(context: Context, private val style: SearchStyle) : ImageView(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val rect = RectF()

    /** 0 = square cover, 1 = spinning record. */
    private var disc = 0f
    private var angle = 0f
    private var speed = 0f          // degrees per second, eased toward [targetSpeed]
    private var targetSpeed = 0f
    private var progress = 0f
    private var shownProgress = 0f
    private var settleBoost = 0f    // overshoot scale while landing
    private var busy = false
    private var lastFrame = 0L
    private var morph: ValueAnimator? = null
    private var ticking = false
    private var boundKey = ""

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1e9f).coerceAtMost(.05f)
            lastFrame = now
            speed += (targetSpeed - speed) * (1f - kotlin.math.exp(-dt * 4f))
            angle = (angle + speed * dt) % 360f
            shownProgress += (progress - shownProgress) * (1f - kotlin.math.exp(-dt * 8f))
            invalidate()
            if (busy || morph?.isRunning == true) Choreographer.getInstance().postFrameCallback(this) else { ticking = false; lastFrame = 0L }
        }
    }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /**
     * [status] idle/downloading/done/error, [step] 1–6, [percent] 0–100. Rebinding the same row
     * for a different song snaps without animating.
     */
    fun bind(key: String, status: String, step: Int, percent: Int) {
        val nowBusy = status == "downloading"
        val sameSong = key == boundKey
        boundKey = key
        progress = (percent / 100f).coerceIn(0f, 1f)
        // Slow while looking/asking, fast while bytes stream in, gentle while finishing.
        targetSpeed = when {
            !nowBusy -> 0f
            step <= 2 -> 110f
            step == 3 -> 150f
            step == 4 -> 330f
            else -> 200f
        }
        if (!sameSong) {
            morph?.cancel(); busy = nowBusy; disc = if (nowBusy) 1f else 0f
            angle = 0f; speed = targetSpeed; shownProgress = progress; settleBoost = 0f
            if (busy) startTicking()
            invalidate(); return
        }
        if (nowBusy == busy) { if (busy) startTicking(); return }
        busy = nowBusy
        if (busy) becomeRecord() else land(status == "done")
    }

    private fun becomeRecord() {
        morph?.cancel()
        if (!SearchMotion.enabled()) { disc = 1f; startTicking(); return }
        morph = ValueAnimator.ofFloat(disc, 1f).apply {
            duration = 420; interpolator = SearchMotion.SETTLE
            addUpdateListener { disc = it.animatedValue as Float }
            start()
        }
        startTicking()
    }

    /** One settling turn back into the square cover; a light tick when it's ready. */
    private fun land(ready: Boolean) {
        morph?.cancel()
        if (!SearchMotion.enabled()) { disc = 0f; angle = 0f; invalidate(); return }
        val startAngle = angle
        val endAngle = (if (ready) 360f else 0f) + (360f - startAngle % 360f) % 360f + startAngle
        morph = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (ready) 720 else 320
            interpolator = LAND
            addUpdateListener {
                val u = it.animatedValue as Float
                disc = 1f - u
                angle = startAngle + (endAngle - startAngle) * u
                settleBoost = if (ready) kotlin.math.sin(u * Math.PI).toFloat() * .07f else 0f
                speed = 0f
            }
            start()
        }
        if (ready) performHapticFeedback(HapticFeedbackConstants.CONFIRM.takeIf { android.os.Build.VERSION.SDK_INT >= 30 } ?: HapticFeedbackConstants.KEYBOARD_TAP)
        startTicking()
    }

    private fun startTicking() {
        if (ticking) return
        ticking = true; lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frame); ticking = false
        morph?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2f; val cy = h / 2f
        val scale = 1f - .14f * disc + settleBoost
        val corner = 12f * density + (w / 2f - 12f * density) * disc

        canvas.save()
        canvas.scale(scale, scale, cx, cy)
        canvas.rotate(angle, cx, cy)
        clip.reset(); rect.set(0f, 0f, w, h)
        clip.addRoundRect(rect, corner, corner, Path.Direction.CW)
        canvas.clipPath(clip)
        super.onDraw(canvas)
        if (disc > 0f) {
            // grooves and the label hole of a record (paired dark + light rim so it reads on bright covers too)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = density
            paint.color = android.graphics.Color.argb((64 * disc).toInt(), 0, 0, 0)
            canvas.drawCircle(cx, cy, w * .25f + density * 0.5f, paint)
            paint.color = android.graphics.Color.argb((110 * disc).toInt(), 255, 255, 255)
            canvas.drawCircle(cx, cy, w * .25f, paint)
            paint.color = android.graphics.Color.argb((70 * disc).toInt(), 255, 255, 255)
            canvas.drawCircle(cx, cy, w * .35f, paint)
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(style.color("background"), disc)
            canvas.drawCircle(cx, cy, w * .1f, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = density * 0.75f
            paint.color = withAlpha(androidx.core.graphics.ColorUtils.setAlphaComponent(style.ink(), 64), disc)
            canvas.drawCircle(cx, cy, w * .1f, paint)
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(style.ink(), disc)
            canvas.drawCircle(cx, cy, w * .03f, paint)
        }
        canvas.restore()

        if (disc > 0f) {
            // progress ring just outside the shrunken disc
            val r = w / 2f - 1.5f * density
            rect.set(cx - r, cy - r, cx + r, cy + r)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f * density; paint.strokeCap = Paint.Cap.ROUND
            paint.color = withAlpha(androidx.core.graphics.ColorUtils.setAlphaComponent(style.ink(), 40), disc)
            canvas.drawCircle(cx, cy, r, paint)
            paint.color = withAlpha(style.ink(), disc)
            canvas.drawArc(rect, -90f, 360f * shownProgress.coerceIn(.02f, 1f), false, paint)
        }
    }

    private fun withAlpha(color: Int, amount: Float) =
        androidx.core.graphics.ColorUtils.setAlphaComponent(color, (android.graphics.Color.alpha(color) * amount).toInt())

    companion object { private val LAND = PathInterpolator(.2f, .9f, .2f, 1f) }
}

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
