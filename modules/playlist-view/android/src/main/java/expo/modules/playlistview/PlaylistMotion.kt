package expo.modules.playlistview

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The playlist screens' motion vocabulary. Curves and the spring are pure functions of
 * progress, so a frame can be posed (and tested) without running an animator.
 */
internal object Motion {
    /** Material "emphasized decelerate": fast out, long settle. */
    val SETTLE = PathInterpolator(.05f, .7f, .1f, 1f)
    val STANDARD = PathInterpolator(.2f, 0f, 0f, 1f)
    val EXIT = PathInterpolator(.3f, 0f, .8f, .15f)
    val LINEAR = LinearInterpolator()
    const val STAGGER_MS = 32L

    fun enabled() = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()
    fun ramp(p: Float, start: Float, end: Float) = ((p - start) / (end - start)).coerceIn(0f, 1f)
    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /**
     * Step response of an underdamped spring, 0 → 1, with its settling time normalised to
     * f = 1. [damping] is the ratio ζ: .5 swings ~16% past the target, .75 barely does.
     */
    fun spring(f: Float, damping: Float = .5f): Float {
        if (f <= 0f) return 0f
        if (f >= 1f) return 1f
        val decay = 6.9f // e^-6.9 ≈ .001: at rest by the end of the run
        val k = decay * sqrt(1f - damping * damping) / damping
        return 1f - exp(-decay * f) * (cos(k * f) + decay / k * sin(k * f))
    }

    /**
     * One axis of the throw from a row to the tray. With a [rise] the path first climbs that
     * far above the higher end, like something tossed, before it falls to the target.
     */
    fun arc(t: Float, from: Float, to: Float, rise: Float = 0f): Float {
        val control = if (rise == 0f) (from + to) / 2f else min(from, to) - rise
        val u = 1f - t
        return u * u * from + 2f * u * t * control + t * t * to
    }

    fun run(duration: Long, curve: TimeInterpolator = LINEAR, delay: Long = 0L,
        end: (() -> Unit)? = null, frame: (Float) -> Unit): ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        this.duration = duration; interpolator = curve; startDelay = delay
        addUpdateListener { frame(it.animatedValue as Float) }
        if (end != null) addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) { if (!cancelled) end() }
        })
        start()
    }

    /** Surfaces lift toward the finger instead of shrinking away from it. */
    fun lift(view: View, distance: Float) {
        view.stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, -distance).setDuration(130L))
            addState(intArrayOf(), ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, 0f).apply {
                duration = 380L; interpolator = Spring(.45f)
            })
        }
    }

    /** List rows rise into place one after another; [index] is the row's place in the cascade. */
    fun enter(view: View, index: Int, distance: Float) {
        view.animate().cancel()
        view.alpha = 0f; view.translationY = distance
        view.animate().alpha(1f).translationY(0f).setStartDelay(index * STAGGER_MS)
            .setDuration(420L).setInterpolator(SETTLE).start()
    }
    fun rest(view: View) { view.animate().cancel(); view.alpha = 1f; view.translationY = 0f; view.translationX = 0f }
}

internal class Spring(private val damping: Float = .5f) : TimeInterpolator {
    override fun getInterpolation(input: Float) = Motion.spring(input, damping)
}

/**
 * Add / added. The plus turns a quarter and sinks while an accent disc swells out from the
 * centre past its rest size; the check then draws itself and a ring with six sparks leaves
 * the button. Removing folds it back without ceremony.
 */
internal class AddStateButton(private val style: PlaylistStyle) : View(style.context) {
    private val density = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val check = Path()
    private val partial = Path()
    private val measure = PathMeasure()
    private var key = ""
    var added = false; private set
    private var morph = 0f // 0 plus → 1 check; the spring carries it past 1
    private var burst = 1f // 0 → 1 while the ring leaves
    private var lift = 0f
    private var morphAnimator: ValueAnimator? = null
    private var burstAnimator: ValueAnimator? = null
    private var liftAnimator: ValueAnimator? = null

    init { isClickable = true; isFocusable = true }

    /** [nextKey] names the song: a recycled view snaps to its state instead of replaying another row's. */
    fun bind(nextKey: String, next: Boolean) {
        val animate = nextKey == key && isAttachedToWindow && Motion.enabled() && !style.lightweight
        key = nextKey
        if (next == added) {
            if (!animate) { cancel(); morph = if (added) 1f else 0f; burst = 1f }
            invalidate(); return
        }
        added = next; cancel()
        if (!animate) { morph = if (next) 1f else 0f; burst = 1f; invalidate(); return }
        val from = morph
        if (next) {
            morphAnimator = Motion.run(560L, Spring(.5f)) { morph = Motion.lerp(from, 1f, it); invalidate() }
            burst = 0f
            burstAnimator = Motion.run(700L, Motion.SETTLE, delay = 90L) { burst = it; invalidate() }
            performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        } else {
            burst = 1f
            morphAnimator = Motion.run(240L, Motion.STANDARD) { morph = Motion.lerp(from, 0f, it); invalidate() }
        }
    }

    /** Poses one frame of the transition without animators, for off-device previews. */
    fun pose(morph: Float, burst: Float = 1f, lift: Float = 0f) {
        cancel(); added = morph >= .5f; this.morph = morph; this.burst = burst; this.lift = lift; invalidate()
    }

    private fun cancel() { morphAnimator?.cancel(); burstAnimator?.cancel() }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        val target = if (isPressed && isEnabled) 1f else 0f
        if (target == lift) return
        liftAnimator?.cancel()
        if (!Motion.enabled()) { lift = target; translationY = -2f * density * lift; invalidate(); return }
        val from = lift
        liftAnimator = Motion.run(if (target > from) 120L else 340L, if (target > from) Motion.STANDARD else Spring(.45f)) {
            lift = Motion.lerp(from, target, it); translationY = -2f * density * lift; invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val accent = style.primary
        val r = 14.5f * density
        val settled = morph.coerceIn(0f, 1f)

        if (lift > .01f) {
            glow.shader = RadialGradient(cx, cy, 24f * density,
                intArrayOf(style.alpha(accent, (70 * lift).toInt()), 0), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, 24f * density, glow)
        }
        // Rest: a quiet ring. It hands over to the disc as the disc grows through it.
        stroke.strokeWidth = 1.5f * density
        stroke.color = style.alpha(style.ink, (96 * (1f - settled)).toInt())
        canvas.drawCircle(cx, cy, r, stroke)
        if (morph > .01f) {
            fill.color = style.alpha(accent, (255 * min(1f, settled * 1.7f)).toInt())
            canvas.drawCircle(cx, cy, r * morph, fill)
        }
        if (burst > .001f && burst < .999f) {
            val fade = 1f - burst
            stroke.strokeWidth = 2f * density * fade
            stroke.color = style.alpha(accent, (210 * fade).toInt())
            canvas.drawCircle(cx, cy, r + 9f * density * burst, stroke)
            // Six sparks leave with the ring: they appear a beat after it and shorten as they fly.
            stroke.strokeWidth = 1.6f * density
            stroke.color = style.alpha(accent, (230 * fade * Motion.ramp(burst, 0f, .1f)).toInt())
            for (i in 0 until 6) {
                val angle = Math.toRadians(30.0 + 60.0 * i)
                val near = r + (4f + 10f * burst) * density
                val far = near + 3.6f * density * fade
                canvas.drawLine(cx + cos(angle).toFloat() * near, cy + sin(angle).toFloat() * near,
                    cx + cos(angle).toFloat() * far, cy + sin(angle).toFloat() * far, stroke)
            }
        }
        val plus = 1f - Motion.ramp(settled, 0f, .45f)
        if (plus > .01f) {
            val arm = 5.5f * density * (1f - .4f * settled)
            stroke.strokeWidth = 2f * density
            stroke.color = style.alpha(style.ink, (255 * plus).toInt())
            canvas.save(); canvas.rotate(90f * settled, cx, cy)
            canvas.drawLine(cx - arm, cy, cx + arm, cy, stroke)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, stroke)
            canvas.restore()
        }
        val drawn = Motion.ramp(settled, .35f, .9f)
        if (drawn > .01f) {
            check.rewind()
            check.moveTo(cx - 5.2f * density, cy + .4f * density)
            check.lineTo(cx - 1.6f * density, cy + 4f * density)
            check.lineTo(cx + 5.4f * density, cy - 3.6f * density)
            stroke.strokeWidth = 2.2f * density
            stroke.color = style.onPrimary
            canvas.save(); canvas.scale(max(morph, .8f), max(morph, .8f), cx, cy)
            if (drawn >= 1f) canvas.drawPath(check, stroke) else {
                partial.rewind(); measure.setPath(check, false)
                measure.getSegment(0f, measure.length * drawn, partial, true)
                canvas.drawPath(partial, stroke)
            }
            canvas.restore()
        }
    }

    override fun onDetachedFromWindow() {
        cancel(); liftAnimator?.cancel(); lift = 0f; translationY = 0f
        morph = if (added) 1f else 0f; burst = 1f
        super.onDetachedFromWindow()
    }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info); info.className = Button::class.java.name
    }
}

/** Placeholder song row: a disc and two bars under one light sweep, in sync across rows. */
internal class SkeletonRow(private val style: PlaylistStyle) : View(style.context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    var index = 0
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (48 * density).toInt())
    }
    private fun shapes(canvas: Canvas, with: Paint) {
        val art = 48f * density
        val start = art + 14f * density
        val span = width - start - 60f * density
        val bar = 11f * density
        canvas.drawCircle(art / 2f, art / 2f, art / 2f, with)
        rect.set(start, 10f * density, start + span * TITLES[index % TITLES.size], 10f * density + bar)
        canvas.drawRoundRect(rect, bar / 2, bar / 2, with)
        rect.set(start, 29f * density, start + span * SUBTITLES[index % SUBTITLES.size], 29f * density + bar)
        canvas.drawRoundRect(rect, bar / 2, bar / 2, with)
    }
    override fun onDraw(canvas: Canvas) {
        paint.color = if (style.dark) style.alpha(style.variant, 150)
            else androidx.core.graphics.ColorUtils.blendARGB(style.background, style.ink, 0.08f)
        shapes(canvas, paint)
        if (!Motion.enabled() || style.lightweight) return
        val phase = (SystemClock.uptimeMillis() % 1500L) / 1500f
        val x = -width * .6f + width * 1.6f * phase
        val shimmer = if (style.dark) style.alpha(style.ink, 24) else 0xB8FFFFFF.toInt()
        shine.shader = LinearGradient(x - 90f * density, 0f, x + 90f * density, 0f,
            intArrayOf(0, shimmer, 0), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        shapes(canvas, shine)
        if (isShown) postInvalidateOnAnimation()
    }
    private companion object {
        val TITLES = floatArrayOf(.62f, .78f, .5f, .7f, .56f, .84f, .66f)
        val SUBTITLES = floatArrayOf(.38f, .3f, .44f, .26f, .4f, .34f, .3f)
    }
}

/**
 * Filter pills with one thumb that travels between them. Its leading edge leaves first and
 * the trailing edge catches up, so it stretches across the gap; each label takes the thumb's
 * ink in proportion to how much of it the thumb covers.
 */
internal class Segmented(private val style: PlaylistStyle, private val options: List<Pair<String, String>>,
    private val onSelect: (String) -> Unit) : LinearLayout(style.context) {
    private val labels = options.map { (id, label) ->
        style.text(label, 14f, 700).apply {
            gravity = Gravity.CENTER; setPadding(style.dp(16), 0, style.dp(16), 0)
            isClickable = true; isFocusable = true
            setOnClickListener { if (select(id, true)) onSelect(id) }
        }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var selected = 0
    private var left = 0f
    private var right = 0f
    private var animator: ValueAnimator? = null
    val selectedId get() = options[selected].first

    init {
        setWillNotDraw(false); gravity = Gravity.CENTER_VERTICAL
        labels.forEach { addView(it, LayoutParams(-2, style.dp(36)).apply { marginEnd = style.dp(8) }) }
        describe()
    }
    fun select(id: String, animate: Boolean): Boolean {
        val next = options.indexOfFirst { it.first == id }
        if (next < 0 || next == selected) return false
        selected = next; describe()
        val target = labels[next]
        animator?.cancel()
        if (!animate || !Motion.enabled() || style.lightweight || !isLaidOut) { snap(); return true }
        val fromLeft = left; val fromRight = right
        val forward = target.left > fromLeft
        animator = Motion.run(420L) { t ->
            val lead = Motion.SETTLE.getInterpolation(t)
            val trail = Motion.STANDARD.getInterpolation(Motion.ramp(t, .12f, 1f))
            left = Motion.lerp(fromLeft, target.left.toFloat(), if (forward) trail else lead)
            right = Motion.lerp(fromRight, target.right.toFloat(), if (forward) lead else trail)
            tint(); invalidate()
        }
        return true
    }
    private fun describe() = labels.forEachIndexed { index, label ->
        label.isSelected = index == selected
        label.contentDescription = "Filtro ${options[index].second}" + if (index == selected) ", seleccionado" else ""
    }
    private fun snap() {
        left = labels[selected].left.toFloat(); right = labels[selected].right.toFloat(); tint(); invalidate()
    }
    /** Colours follow the theme without disturbing a thumb in flight. */
    fun repaint() { tint(); invalidate() }
    private fun tint() = labels.forEach { label ->
        val cover = ((min(right, label.right.toFloat()) - max(left, label.left.toFloat())) / label.width.coerceAtLeast(1)).coerceIn(0f, 1f)
        label.setTextColor(ColorUtils.blendARGB(style.ink, style.background, cover))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (animator?.isRunning != true) snap()
    }
    override fun onDraw(canvas: Canvas) {
        val radius = height / 2f
        paint.color = style.variant
        labels.forEach {
            rect.set(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
        paint.color = style.ink
        val child = labels[selected]
        rect.set(left, child.top.toFloat(), right, child.bottom.toFloat())
        canvas.drawRoundRect(rect, radius, radius, paint)
    }
    override fun onDetachedFromWindow() { animator?.cancel(); super.onDetachedFromWindow() }
}

/** Now-playing mark for a row: three bars that move while the song does and rest when it pauses. */
internal class PlayingBars(private val style: PlaylistStyle) : View(style.context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    var playing = false
        set(value) { field = value; invalidate() }
    /** Fixed clock for preview frames; negative follows real time. */
    var frozenAt = -1L
    override fun onDraw(canvas: Canvas) {
        paint.color = style.primary
        val bar = 3f * density; val gap = 2.5f * density
        val total = bar * 3 + gap * 2
        val base = height / 2f + 7f * density
        val now = if (frozenAt >= 0) frozenAt else SystemClock.uptimeMillis()
        val moving = playing && Motion.enabled() && !style.lightweight
        for (i in 0 until 3) {
            val level = if (moving || frozenAt >= 0) .35f + .65f * (.5f + .5f * sin(now / PERIODS[i] + i * 1.7).toFloat()) else RESTING[i]
            val x = (width - total) / 2f + i * (bar + gap)
            rect.set(x, base - 14f * density * level, x + bar, base)
            canvas.drawRoundRect(rect, bar / 2, bar / 2, paint)
        }
        if (moving && frozenAt < 0 && isShown) postInvalidateOnAnimation()
    }
    private companion object {
        val PERIODS = doubleArrayOf(170.0, 130.0, 210.0)
        val RESTING = floatArrayOf(.45f, .8f, .6f)
    }
}

/** A number that rolls: the old figure leaves upward (or downward) as the new one arrives behind it. */
internal class RollingCount(private val style: PlaylistStyle, size: Float, weight: Int) : FrameLayout(style.context) {
    private val current = style.text("", size, weight)
    private val leaving = style.text("", size, weight).apply { alpha = 0f }
    private var value = Int.MIN_VALUE
    init {
        addView(leaving, LayoutParams(-2, -2, Gravity.CENTER)); addView(current, LayoutParams(-2, -2, Gravity.CENTER))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    fun tint(color: Int) { current.setTextColor(color); leaving.setTextColor(color) }
    fun set(next: Int) {
        if (next == value) return
        val up = next > value
        val animate = value != Int.MIN_VALUE && isAttachedToWindow && Motion.enabled() && !style.lightweight
        leaving.text = current.text; current.text = next.toString(); value = next
        leaving.animate().cancel(); current.animate().cancel()
        if (!animate) { leaving.alpha = 0f; current.alpha = 1f; current.translationY = 0f; return }
        val travel = current.textSize * .9f * if (up) 1f else -1f
        leaving.alpha = 1f; leaving.translationY = 0f
        leaving.animate().alpha(0f).translationY(-travel).setDuration(200L).setInterpolator(Motion.EXIT).start()
        current.alpha = 0f; current.translationY = travel
        current.animate().alpha(1f).translationY(0f).setDuration(460L).setInterpolator(Spring(.55f)).start()
    }
}

/**
 * A pill with an icon and a label. It can carry a progress fill (the batch download), which
 * is drawn under the content and clipped to the pill.
 */
internal class PillButton(private val style: PlaylistStyle, icon: String, private val filled: Boolean = false) : LinearLayout(style.context) {
    private val glyph = PlaylistGlyph(style, icon)
    private val label: TextView = style.text("", 14f, 700)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val rect = RectF()
    private var shown = 0f
    private var target = 0f
    private var animator: ValueAnimator? = null
    var text: CharSequence
        get() = label.text
        set(value) { if (label.text.toString() != value.toString()) label.text = value; contentDescription = value }
    var icon = icon
        set(value) { if (field != value) { field = value; glyph.name = value } }

    init {
        gravity = Gravity.CENTER; minimumHeight = style.dp(48)
        setPadding(style.dp(18), 0, style.dp(22), 0)
        setWillNotDraw(false); isClickable = true; isFocusable = true
        addView(glyph, LayoutParams(style.dp(20), style.dp(20)).apply { marginEnd = style.dp(8) })
        addView(label, LayoutParams(-2, -2))
        label.maxLines = 1
        Motion.lift(this, style.dp(3).toFloat())
        paint()
    }
    fun paint() {
        val ink = if (filled) style.onPrimary else style.ink
        background = if (filled) style.shape(style.primary, 999)
            else if (style.dark) style.shape(style.alpha(style.ink, 26), 999)
            else style.shape(style.variant, 999, style.outlineVariant)
        foreground = style.ripple(999, onDark = if (filled) !style.dark else style.dark)
        glyph.ink = ink; label.setTextColor(ink); invalidate()
    }
    /** 0 hides the fill. Changes ease so a finished song advances the pill instead of jumping it. */
    fun progress(value: Float, animate: Boolean = true) {
        val next = value.coerceIn(0f, 1f)
        if (next == target) return
        target = next; animator?.cancel()
        if (!animate || !isAttachedToWindow || !Motion.enabled() || style.lightweight) { shown = next; invalidate(); return }
        val from = shown
        animator = Motion.run(480L, Motion.STANDARD) { shown = Motion.lerp(from, next, it); invalidate() }
    }
    override fun onDraw(canvas: Canvas) {
        if (shown <= 0f) return
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.rewind(); clip.addRoundRect(rect, height / 2f, height / 2f, Path.Direction.CW)
        canvas.save(); canvas.clipPath(clip)
        paint.color = style.alpha(style.primary, if (style.dark) 110 else 44)
        canvas.drawRect(0f, 0f, width * shown, height.toFloat(), paint)
        canvas.restore()
    }
    override fun onDetachedFromWindow() { animator?.cancel(); shown = target; super.onDetachedFromWindow() }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info); info.className = Button::class.java.name
    }
}
