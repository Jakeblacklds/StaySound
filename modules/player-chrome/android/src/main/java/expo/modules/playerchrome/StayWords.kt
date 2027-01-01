package expo.modules.playerchrome

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.tan

private val LEAN = 1f / tan(40.0 / 180 * PI).toFloat()

/** The karaoke wipe as a clip: everything left of an edge cut at the logo's 40°. */
private fun Path.wipe(left: Float, top: Float, bottom: Float, edge: Float) {
    val h = bottom - top; val lean = h * LEAN
    reset(); moveTo(left - lean, top); lineTo(edge + lean, top); lineTo(edge, bottom); lineTo(left - lean, bottom); close()
}

/**
 * A page's sections as its title. The chosen word is the heading, the others wait beside it small
 * and dim; moving between them sweeps the ink across the next word the way a lyric is sung.
 */
class StayWords(context: Context, private val onPick: (Int) -> Unit) : ViewGroup(context) {
    var ink = Color.WHITE
        set(value) { field = value; invalidate() }
    var muted = Color.GRAY
        set(value) { field = value; invalidate() }
    var motion = true
    private var words = emptyList<String>()
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.playerText(34f, 700).typeface; letterSpacing = -.035f }
    private val path = Path()
    private val spots = ArrayList<View>()
    private val slide = ChromeMotion(0f) { place() }
    private var index = 0
    val position get() = slide.value
    init { setWillNotDraw(false); clipChildren = false }

    fun setWords(value: List<String>) {
        if (words == value) return
        words = value; removeAllViews(); spots.clear()
        value.forEachIndexed { i, word ->
            spots += View(context).apply {
                isClickable = true; isFocusable = true; contentDescription = word
                setOnClickListener { if (i != index) onPick(i) }
                accessibilityDelegate = object : AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info); info.className = "android.widget.Button"; info.isSelected = i == index
                        if (android.os.Build.VERSION.SDK_INT >= 28) info.isHeading = i == index
                    }
                }
            }.also(::addView)
        }
        requestLayout(); invalidate()
    }
    fun select(next: Int, animate: Boolean = true) {
        index = next
        if (animate && motion && isAttachedToWindow) slide.spring(next.toFloat(), 27f, 210f, 1f) else slide.snap(next.toFloat())
    }
    /** Follows a finger dragging the page; [select] takes over when it lets go. */
    fun drag(at: Float) = slide.snap(at.coerceIn(0f, (words.size - 1).coerceAtLeast(0).toFloat()))

    private val scaled get() = resources.displayMetrics.scaledDensity
    private fun size(i: Int): Float { val near = (1f - abs(slide.value - i)).coerceIn(0f, 1f); return SMALL + (BIG - SMALL) * near }
    private val lefts = FloatArray(8); private val widths = FloatArray(8); private var fit = 1f
    private fun measureWords() {
        // One factor for all, from the widest pose, so nothing wobbles while the words trade sizes.
        // Measured large and scaled down: at 1 sp the glyph advances round to nothing useful.
        big.textSize = 200f
        val unit = words.map { big.measureText(it) / 200f * scaled }
        val gap = dp(GAP)
        val widest = (words.indices.maxOfOrNull { chosen -> unit.withIndex().sumOf { (i, w) -> (w * if (i == chosen) BIG else SMALL).toDouble() } } ?: 0.0).toFloat() + gap * (words.size - 1).coerceAtLeast(0)
        fit = if (widest > 0f && width > 0) ((width - paddingLeft - paddingRight) / widest).coerceAtMost(1f) else 1f
        var x = paddingLeft.toFloat()
        words.indices.forEach { i -> lefts[i] = x; widths[i] = unit[i] * size(i) * fit; x += widths[i] + gap * fit }
    }
    private fun place() {
        measureWords()
        spots.forEachIndexed { i, spot -> val l = lefts[i] - dp(GAP) / 2f; spot.layout(l.toInt(), 0, (lefts[i] + widths[i] + dp(GAP) / 2f).toInt(), height) }
        invalidate()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (BIG * scaled * 1.5f).toInt().coerceAtLeast(px(52)))
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()
    override fun onDraw(canvas: Canvas) {
        val base = height * .68f
        words.forEachIndexed { i, word ->
            val near = (1f - abs(slide.value - i)).coerceIn(0f, 1f)
            big.textSize = size(i) * fit * scaled
            val top = base + big.ascent(); val bottom = base + big.descent(); val lean = (bottom - top) * LEAN
            big.color = muted; canvas.drawText(word, lefts[i], base, big)
            if (near <= 0f) return@forEachIndexed
            canvas.save()
            path.wipe(lefts[i], top, bottom, lefts[i] - lean + (widths[i] + lean) * near); canvas.clipPath(path)
            big.color = ink; canvas.drawText(word, lefts[i], base, big); canvas.restore()
        }
    }
    override fun onDetachedFromWindow() { slide.snap(index.toFloat()); super.onDetachedFromWindow() }
    private companion object { const val BIG = 34f; const val SMALL = 18f; const val GAP = 15f }
}

/** A heading that is sung in, line by line, with the karaoke wipe. */
class StaySungText(context: Context) : androidx.appcompat.widget.AppCompatTextView(context) {
    private val path = Path()
    private val sing = ChromeMotion(1f) { invalidate() }
    fun hush() = sing.snap(0f)
    fun sing(motion: Boolean = true) { if (motion && stayMotionEnabled()) { sing.snap(0f); sing.curve(1f, 380L + 200L * lineCount.coerceIn(1, 3), STAY_STANDARD) } else sing.snap(1f) }
    override fun onDraw(canvas: Canvas) {
        val t = sing.value; val lines = layout
        if (t >= 1f || lines == null) { super.onDraw(canvas); return }
        val dim = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (46 * (t * 5f).coerceAtMost(1f)).toInt())
        super.onDraw(canvas); canvas.restoreToCount(dim)
        val count = lines.lineCount.coerceAtLeast(1)
        for (i in 0 until count) {
            // Each line starts before the previous one ends, like a phrase.
            val part = ((t * (count + .6f) - i * 1f) / 1.6f).coerceIn(0f, 1f)
            if (part <= 0f) continue
            val top = totalPaddingTop + lines.getLineTop(i).toFloat(); val bottom = totalPaddingTop + lines.getLineBottom(i).toFloat()
            val left = totalPaddingLeft + lines.getLineLeft(i); val lean = (bottom - top) * LEAN
            canvas.save(); path.wipe(left, top, bottom, left - lean + (lines.getLineWidth(i) + lean * 1.2f) * part); canvas.clipPath(path)
            super.onDraw(canvas); canvas.restore()
        }
    }
    override fun onDetachedFromWindow() { sing.snap(1f); super.onDetachedFromWindow() }
}

/**
 * The alphabet down the edge of a long list. Sliding a finger over it jumps there and shows the
 * letter on a record beside the finger.
 */
class StayIndexRail(context: Context, private val onLetter: (String) -> Unit) : View(context) {
    var ink = Color.WHITE
        set(value) { field = value; invalidate() }
    var muted = Color.GRAY
        set(value) { field = value; invalidate() }
    var fill = Color.DKGRAY
    private var letters = emptyList<String>()
    private var held = -1
    private val open = ChromeMotion(0f) { invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = context.playerText(11f, 700).typeface }
    private val exclusion = listOf(Rect())
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    fun setLetters(value: List<String>) { if (letters != value) { letters = value; visibility = if (value.size > 4) VISIBLE else GONE; invalidate() } }
    private val step get() = (height.toFloat() / letters.size.coerceAtLeast(1)).coerceAtMost(dp(18f))
    private val first get() = (height - step * letters.size) / 2f
    private val column get() = width - dp(13f)
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                if (event.x < width - dp(26f) || letters.isEmpty()) return false
                parent?.requestDisallowInterceptTouchEvent(true); open.curve(1f, 160L, STAY_SETTLE); pick(event.y)
            }
            android.view.MotionEvent.ACTION_MOVE -> pick(event.y)
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> open.curve(0f, 260L, STAY_SETTLE) { held = -1 }
        }
        return true
    }
    private fun pick(y: Float) {
        val next = ((y - first) / step).toInt().coerceIn(0, letters.lastIndex)
        if (next == held) return
        held = next; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); onLetter(letters[next]); invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        val o = open.value
        letters.forEachIndexed { i, letter ->
            val y = first + step * (i + .5f)
            // The letters lean out of the way of the finger.
            val near = if (held < 0) 0f else (1f - abs(i - held) / 3.2f).coerceIn(0f, 1f) * o
            paint.textSize = (step * .66f).coerceAtMost(11f * resources.displayMetrics.scaledDensity) * (1f + .35f * near)
            paint.color = ColorUtils.blendARGB(muted, ink, near)
            canvas.drawText(letter, column - dp(16f) * near, y - (paint.ascent() + paint.descent()) / 2f, paint)
        }
        if (held >= 0 && o > .01f) {
            val r = dp(34f) * o; val x = width - dp(92f); val y = (first + step * (held + .5f)).coerceIn(r, height - r)
            paint.color = fill; canvas.drawCircle(x, y, r, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1f); paint.color = ColorUtils.setAlphaComponent(ink, 40)
            canvas.drawCircle(x, y, r * .86f, paint); canvas.drawCircle(x, y, r * .74f, paint); paint.style = Paint.Style.FILL
            paint.color = ink; paint.textSize = dp(28f) * o; canvas.drawText(letters[held], x, y - (paint.ascent() + paint.descent()) / 2f, paint)
        }
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The system's back gesture starts on this same edge.
        if (android.os.Build.VERSION.SDK_INT >= 29) { exclusion[0].set(width - px(26), (height / 2 - px(100)).coerceAtLeast(0), width, height / 2 + px(100)); systemGestureExclusionRects = exclusion }
    }
}
