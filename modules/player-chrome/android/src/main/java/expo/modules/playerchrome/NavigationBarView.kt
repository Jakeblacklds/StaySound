package expo.modules.playerchrome

import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView

/** One native surface, a travelling selection indicator and interruptible native press feedback. */
class NavigationBarView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    var nativeAction: ((String) -> Unit)? = null
    // Show the squash on touch-down instead of after the tap timeout; the bar never scrolls.
    private val row = object : LinearLayout(context) { override fun shouldDelayChildPressedState() = false }
    private val surface = DockSurface(context)
    private val tabs = linkedMapOf<String, NativeTab>()
    private var items = emptyList<Map<String, String>>()
    private var activeKey = ""
    private var appearance = emptyMap<String, String>()
    private var motionEnabled = true
    private var vertical = false
    private var iconOnly = false

    init {
        clipChildren = false; clipToPadding = false
        val frame = FrameLayout(context).apply { clipChildren = false; clipToPadding = false }
        addView(frame, LayoutParams(-1, -1))
        frame.addView(surface, FrameLayout.LayoutParams(-1, -1))
        row.setPadding(px(8), 0, px(8), 0)
        row.clipChildren = false; row.clipToPadding = false
        frame.addView(row, FrameLayout.LayoutParams(-1, -1))
    }
    fun setItems(value: List<Map<String, String>>) {
        if (items == value) return
        items = value
        tabs.values.forEach { it.dispose() }; tabs.clear(); row.removeAllViews()
        surface.resetIndicator()
        value.forEach { item ->
            val key = item["key"] ?: return@forEach
            val tab = NativeTab(context, item["name"].orEmpty(), item["label"].orEmpty())
            tab.button.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                // Navigation owns selection. Do not optimistically select a prevented tabPress.
                // The icon's selected pose follows that selection; there is no per-tap beat.
                nativeAction?.invoke(key) ?: onAction(mapOf("action" to "press", "key" to key))
            }
            tab.button.setOnLongClickListener {
                if (nativeAction == null) onAction(mapOf("action" to "longPress", "key" to key)); true
            }
            tabs[key] = tab
            tab.motionEnabled = motionEnabled
            tab.setColors(color(appearance["muted"]), color(appearance["accent"]))
            tab.select(key == activeKey, false)
            tab.showLabel(!iconOnly)
        }
        orderTabs()
        row.post { if (isAttachedToWindow) moveIndicator(false) }
    }
    /** The strip stacks the tabs bottom-up, so the first tab (Home) rests in the corner under the thumb. */
    private fun orderTabs() {
        row.removeAllViews()
        val ordered = if (vertical && iconOnly) tabs.values.reversed() else tabs.values.toList()
        ordered.forEach { row.addView(it.button, tabParams()) }
    }
    fun setActiveKey(value: String) {
        if (activeKey == value) return
        val hadSelection = activeKey.isNotEmpty()
        activeKey = value
        tabs.forEach { (key, tab) -> tab.select(key == value, hadSelection) }
        moveIndicator(hadSelection)
    }
    fun setAppearance(value: Map<String, String>) {
        appearance = value
        val motionChanged = motionEnabled != (value["motion"] != "off")
        motionEnabled = value["motion"] != "off"
        val safeAccent = stayReadableAccent(color(value["accent"]), surface.ink.takeIf { it != Color.TRANSPARENT } ?: if (surface.dark) Color.BLACK else Color.WHITE, surface.dark, 3.2)
        surface.accent = safeAccent
        tabs.values.forEach {
            it.motionEnabled = motionEnabled
            it.setColors(color(value["muted"]), safeAccent)
            if (!motionEnabled) it.select(it.button.isSelected, false)
        }
        // Palette tweens call this every frame; only re-seat the indicator when motion changes.
        if (motionChanged) moveIndicator(false)
    }
    /** Stood up as a vertical strip, the same tabs stack; centred for the rail, sunk to the bottom when icon-only. */
    fun setVertical(value: Boolean) {
        if (vertical == value) return
        vertical = value
        relayoutTabs()
    }
    /** The right-edge strip: icons without labels in a capsule at the bottom corner, beside the mini player. */
    fun setIconOnly(value: Boolean) {
        if (iconOnly == value) return
        iconOnly = value
        tabs.values.forEach { it.showLabel(!value) }
        relayoutTabs()
    }
    private fun relayoutTabs() {
        surface.vertical = vertical
        row.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        row.gravity = if (vertical && iconOnly) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        val pad = if (iconOnly) px(StripGeometry.PAD.toInt()) else px(8)
        row.setPadding(if (vertical) 0 else px(8), if (vertical) pad else 0, if (vertical) 0 else px(8), if (vertical) pad else 0)
        orderTabs()
        surface.resetIndicator()
        row.post { if (isAttachedToWindow) moveIndicator(false) }
    }
    private fun tabParams() = if (vertical) LinearLayout.LayoutParams(-1, px(if (iconOnly) StripGeometry.TAB.toInt() else RAIL_TAB_HEIGHT))
        else LinearLayout.LayoutParams(0, -1, 1f)
    fun setSurfaceColor(value: Int) { surface.ink = value; if (appearance.isNotEmpty()) setAppearance(appearance) }
    fun setShadeOpacity(value: Float) { surface.shadeOpacity = value }
    fun setDark(value: Boolean) {
        surface.dark = value
        elevation = if (value) 0f else dp(4f)
        if (appearance.isNotEmpty()) setAppearance(appearance)
    }
    private fun moveIndicator(animate: Boolean) {
        val tab = tabs[activeKey] ?: run { surface.resetIndicator(); return }
        if (tab.button.width == 0) return
        surface.select(row.left + tab.button.left + tab.button.width / 2f,
            row.top + tab.button.top + tab.indicatorCenterY(), animate && motionEnabled)
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) moveIndicator(false)
    }
    override fun onDetachedFromWindow() { surface.stop(); tabs.values.forEach { it.dispose() }; super.onDetachedFromWindow() }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        tabs.forEach { (key, tab) -> tab.select(key == activeKey, false) }
    }
}

private class DockSurface(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val indicatorBounds = RectF()
    // Both axes travel, so the same pill glides across the dock or down the rail.
    private val indicatorX = ChromeMotion(0f) { invalidate() }
    private val indicatorY = ChromeMotion(0f) { invalidate() }
    private var indicatorReady = false
    var accent = Color.WHITE
        set(value) { field = value; invalidate() }
    fun select(x: Float, y: Float, animate: Boolean) {
        if (animate && indicatorReady) {
            indicatorX.curve(x, 320L, PathInterpolator(.16f, 1f, .3f, 1f)); indicatorY.curve(y, 320L, PathInterpolator(.16f, 1f, .3f, 1f))
        } else { indicatorX.snap(x); indicatorY.snap(y) }
        indicatorReady = true
        invalidate()
    }
    fun resetIndicator() { indicatorReady = false; stop(); invalidate() }
    fun stop() { indicatorX.cancel(); indicatorY.cancel() }
    private var shade: Shader? = null
    var ink = Color.TRANSPARENT
        set(value) { field = value; invalidate() }
    var shadeOpacity = 1f
        set(value) { field = value; invalidate() }
    var dark = true
        set(value) { field = value; updateShade(); invalidate() }
    /** The grounding shade belongs to the bottom dock; standing up, it would band the strip. */
    var vertical = false
        set(value) { field = value; updateShade(); invalidate() }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bounds.set(0f, 0f, w.toFloat(), h.toFloat()); updateShade()
    }
    private fun updateShade() {
        if (height <= 0) return
        if (vertical) { shade = null; return }
        shade = LinearGradient(0f, height * 0.25f, 0f, height.toFloat(),
            Color.TRANSPARENT, if (dark) 0x0F000000 else 0x08000000, Shader.TileMode.CLAMP)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val borderBounds = RectF()
    override fun onDraw(canvas: Canvas) {
        paint.shader = null; paint.color = ink
        canvas.drawRoundRect(bounds, dp(24f), dp(24f), paint)
        if (shade != null) {
            paint.shader = shade; paint.alpha = (255 * shadeOpacity.coerceIn(0f, 1f)).toInt()
            canvas.drawRoundRect(bounds, dp(24f), dp(24f), paint)
        }
        paint.shader = null
        if (!dark && ink != Color.TRANSPARENT) {
            val strokeW = dp(1f)
            strokePaint.strokeWidth = strokeW
            strokePaint.color = 0x1A000000
            borderBounds.set(strokeW * 0.5f, strokeW * 0.5f, bounds.width() - strokeW * 0.5f, bounds.height() - strokeW * 0.5f)
            canvas.drawRoundRect(borderBounds, dp(24f), dp(24f), strokePaint)
        }
        if (indicatorReady) {
            paint.color = ColorUtils.setAlphaComponent(accent, if (dark) 38 else 30)
            indicatorBounds.set(indicatorX.value - dp(27f), indicatorY.value - dp(16f),
                indicatorX.value + dp(27f), indicatorY.value + dp(16f))
            canvas.drawRoundRect(indicatorBounds, dp(16f), dp(16f), paint)
        }
    }
}

private class NativeTab(context: Context, name: String, label: String) {
    private val icon = FrameLayout(context).apply { clipChildren = false; clipToPadding = false }
    private val glyph = TabGlyph(context, name)
    private val text = context.chromeText(12f, 600).apply {
        this.text = label; gravity = Gravity.CENTER; letterSpacing = 0f
    }
    private var muted = Color.WHITE
    private var accent = Color.WHITE
    private val selected = ChromeMotion(0f) { update() }
    var motionEnabled = true
    // Held: squash in quickly. Released: an underdamped spring (ζ≈.38) overshoots past rest,
    // which is what makes the icon pop back out instead of just un-squashing.
    private val press = ChromeMotion(0f) { glyph.press = it }
    val button = ChromeButton(context) { held ->
        when {
            !motionEnabled -> press.snap(0f)
            held -> press.curve(1f, 110L, PathInterpolator(.33f, 1f, .68f, 1f))
            else -> press.spring(0f, 15.6f, 420f, 1f)
        }
    }.apply { tab = true; contentDescription = label; clipChildren = false; clipToPadding = false }
    init {
        val stack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false; clipToPadding = false
        }
        // Keep label baselines fixed while the shared selection surface travels beneath the icons.
        button.addView(stack, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        stack.addView(icon, LinearLayout.LayoutParams(button.px(26), button.px(26)))
        icon.addView(glyph, FrameLayout.LayoutParams(-1, -1))
        stack.addView(text, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = button.px(4); leftMargin = button.px(2); rightMargin = button.px(2)
        })
        update()
    }
    /** Hidden labels stay as the button's contentDescription for TalkBack. */
    fun showLabel(value: Boolean) { text.visibility = if (value) View.VISIBLE else View.GONE }
    fun setColors(muted: Int, accent: Int) {
        this.muted = muted; this.accent = accent
        glyph.muted = muted; glyph.accent = accent; update()
    }
    /**
     * The icon takes its selected pose and holds it while its screen is open (StayIcons "state" role).
     * Arriving springs a little past the pose (ζ≈.55); leaving settles straight home (ζ≈.9).
     */
    fun select(value: Boolean, animate: Boolean) {
        button.isSelected = value
        val target = if (value) 1f else 0f
        if (!animate || !motionEnabled) { selected.snap(target); press.snap(0f); return }
        if (value) selected.spring(1f, 19f, 300f, 1f) else selected.spring(0f, 31f, 300f, 1f)
    }
    private fun update() {
        val s = selected.value
        icon.translationY = -button.dp(.5f) * s
        glyph.selection = s
        text.setTextColor(ColorUtils.blendARGB(muted, accent, s.coerceIn(0f, 1f)))
    }
    fun indicatorCenterY() = (icon.parent as View).top + icon.top + icon.height / 2f
    fun dispose() { selected.cancel(); press.snap(0f) }
}

private const val RAIL_TAB_HEIGHT = 76
