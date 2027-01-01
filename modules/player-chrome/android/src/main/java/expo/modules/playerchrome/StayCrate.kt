package expo.modules.playerchrome

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A crate of records. Flick and the front sleeve drops away to show the next one; the sleeve in
 * front has its record half out. Tap the front to open it, tap one behind to bring it forward.
 */
class StayCrate(context: Context, private val onOpen: (String, StaySleeveView) -> Unit) : ViewGroup(context) {
    data class Item(val id: String, val title: String, val line: String, val artwork: String, val thumbnail: String, val seed: String)
    private val sleeves = ArrayList<StaySleeveView>()
    private var items = emptyList<Item>()
    private var palette: StayPalette? = null
    private val title = StaySungText(context).apply { typeface = context.playerText(20f, 700).typeface; textSize = 24f; includeFontPadding = false; maxLines = 1; letterSpacing = -.03f; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val line = context.playerText(14.5f, 500)
    private val flip = ChromeMotion(0f) { pose() }
    private var front = 0
    private val depth get() = if (width > dp(600f)) 6 else 4
    private var side = 0
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f; private var downY = 0f; private var startAt = 0f; private var dragging = false
    private var tracker: VelocityTracker? = null
    private var dealt = false

    init { clipChildren = false; clipToPadding = false; isFocusable = true; addView(title); addView(line) }

    fun bind(value: List<Item>, p: StayPalette) {
        palette = p; title.setTextColor(p.ink); line.setTextColor(p.muted)
        if (items != value) {
            val same = items.map { it.id } == value.map { it.id }
            items = value
            if (!same) {
                sleeves.forEach { removeView(it) }; sleeves.clear()
                value.forEach { _ -> StaySleeveView(context).also { sleeves += it; addView(it) } }
                front = 0; flip.snap(0f); name(false)
            }
        }
        sleeves.forEachIndexed { i, sleeve ->
            sleeve.surface = p.surface; sleeve.ink = p.ink; sleeve.accent = p.accent; sleeve.motionAllowed = p.motion; sleeve.hairline = if (p.dark) 0x1FFFFFFF else 0x1F000000
            sleeve.bind(items[i].id, items[i].artwork, items[i].thumbnail, items[i].seed)
        }
        requestLayout(); pose()
    }
    private fun name(sing: Boolean) {
        val item = items.getOrNull(front) ?: return
        if (title.text.toString() == item.title && line.text.toString() == item.line) return
        title.text = item.title; line.text = item.line; contentDescription = "${item.title}, ${item.line}"
        if (sing && palette?.motion == true) { title.sing(); stayArrive(line, 6f) }
    }
    /** The crate fills from the back the first time it is seen. */
    fun deal() { if (dealt || palette?.motion != true || items.size < 2) return; dealt = true; flip.snap((-1.6f)); flip.curve(0f, 900L, STAY_SETTLE); title.sing() }

    private fun pose() {
        val w = width.toFloat(); if (w == 0f || side == 0) return
        val at = flip.value
        sleeves.forEachIndexed { i, sleeve ->
            val d = i - at
            if (d < -1.05f || d > depth + .5f) { sleeve.visibility = INVISIBLE; return@forEachIndexed }
            sleeve.visibility = VISIBLE
            sleeve.pivotX = 0f; sleeve.pivotY = side.toFloat()
            if (d >= 0f) {
                val scale = .885f.pow(d); val step = (width - paddingLeft - paddingRight - side) * .36f * (1f - .74f.pow(d)) / .26f
                sleeve.translationX = step + side * (1f - scale) * .46f; sleeve.translationY = -dp(6f) * d
                sleeve.scaleX = scale; sleeve.scaleY = scale; sleeve.rotation = 0f
                sleeve.alpha = (depth + .5f - d).coerceIn(0f, 1f)
                shade[i.coerceAtMost(shade.lastIndex)] = (d * .13f).coerceIn(0f, .5f)
                sleeve.rest = if (d < .5f) .62f else 0f
            } else {
                // Tipped out of the crate, along the cut.
                sleeve.translationX = d * side * .95f; sleeve.translationY = -d * dp(46f); sleeve.rotation = d * 22f
                sleeve.scaleX = 1f; sleeve.scaleY = 1f; sleeve.alpha = (1f + d * 1.05f).coerceIn(0f, 1f); shade[i.coerceAtMost(shade.lastIndex)] = 0f
                sleeve.rest = .62f
            }
        }
        invalidate()
    }
    private val shade = FloatArray(64)
    private val dim = android.graphics.Paint()
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val drawn = super.drawChild(canvas, child, drawingTime)
        val i = sleeves.indexOf(child as? StaySleeveView ?: return drawn)
        val amount = shade[i.coerceIn(0, shade.lastIndex)]
        if (amount > .01f && child.alpha > 0f) {
            // Further back in the crate gets less light.
            canvas.save(); canvas.translate(child.left + child.translationX, child.top + child.translationY); canvas.scale(child.scaleX, child.scaleY, 0f, side.toFloat())
            dim.color = Color.argb((255 * amount * child.alpha).toInt(), 0, 0, 0); canvas.drawRoundRect(0f, 0f, side.toFloat(), side.toFloat(), child.corner, child.corner, dim); canvas.restore()
        }
        return drawn
    }
    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int = childCount - 1 - drawingPosition
    init { isChildrenDrawingOrderEnabled = true }

    private fun settleTo(next: Int) {
        val target = next.coerceIn(0, items.lastIndex.coerceAtLeast(0))
        if (target != front) { front = target; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); name(true) }
        if (palette?.motion == true) flip.spring(target.toFloat(), 24f, 190f, 1f) else flip.snap(target.toFloat())
    }
    override fun onInterceptTouchEvent(event: MotionEvent) = true
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (items.isEmpty()) return false
        val reach = side * .7f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; startAt = flip.value; dragging = false; flip.cancel()
                tracker = VelocityTracker.obtain().also { it.addMovement(event) }; sleeves.getOrNull(front)?.touched(true)
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(event)
                if (!dragging && abs(event.x - downX) > slop && abs(event.x - downX) > abs(event.y - downY)) { dragging = true; parent?.requestDisallowInterceptTouchEvent(true); sleeves.getOrNull(front)?.touched(false) }
                if (dragging) {
                    var at = startAt - (event.x - downX) / reach; val max = items.lastIndex.toFloat()
                    if (at < 0f) at *= .3f else if (at > max) at = max + (at - max) * .3f
                    flip.snap(at)
                }
            }
            MotionEvent.ACTION_UP -> {
                tracker?.addMovement(event); tracker?.computeCurrentVelocity(1000); val v = tracker?.xVelocity ?: 0f
                sleeves.getOrNull(front)?.touched(false)
                if (dragging) settleTo(if (abs(v) > dp(420f)) (if (v < 0) kotlin.math.floor(flip.value).toInt() + 1 else kotlin.math.ceil(flip.value).toInt() - 1) else flip.value.roundToInt())
                else { settleTo(flip.value.roundToInt()); if (event.x < paddingLeft + side + dp(24f) || event.y > paddingTop + side) performClick() else settleTo(front + 1) }
                release()
            }
            MotionEvent.ACTION_CANCEL -> { sleeves.getOrNull(front)?.touched(false); settleTo(flip.value.roundToInt()); release() }
        }
        return true
    }
    private fun release() { tracker?.recycle(); tracker = null; dragging = false }
    override fun performClick(): Boolean { super.performClick(); items.getOrNull(front)?.let { onOpen(it.id, sleeves[front]) }; return true }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info); info.className = "android.widget.Button"; info.isClickable = true; info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD); info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { settleTo(front + 1); true }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { settleTo(front - 1); true }
        AccessibilityNodeInfo.ACTION_CLICK -> performClick()
        else -> super.performAccessibilityAction(action, arguments)
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        side = (w * .60f).coerceAtMost(dp(320f)).toInt()
        // The front record slides out over the sleeves behind it.
        sleeves.forEach { it.measure(MeasureSpec.makeMeasureSpec((side * 1.34f).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)) }
        val text = MeasureSpec.makeMeasureSpec(w - paddingLeft - paddingRight, MeasureSpec.EXACTLY); val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        title.measure(text, free); line.measure(text, free)
        setMeasuredDimension(w, paddingTop + side + px(18) + title.measuredHeight + px(6) + line.measuredHeight + paddingBottom)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = paddingLeft; val y = paddingTop
        sleeves.forEach { it.layout(x, y, x + it.measuredWidth, y + it.measuredHeight) }
        var top = y + side + px(18); title.layout(x, top, x + title.measuredWidth, top + title.measuredHeight); top += title.measuredHeight + px(6)
        line.layout(x, top, x + line.measuredWidth, top + line.measuredHeight); pose()
    }
    override fun onDetachedFromWindow() { flip.snap(front.toFloat()); release(); super.onDetachedFromWindow() }
}
