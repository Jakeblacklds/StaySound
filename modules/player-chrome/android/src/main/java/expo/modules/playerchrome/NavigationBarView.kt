package expo.modules.playerchrome

import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.LinearInterpolator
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
            tab.onPress = { amount -> pressPreview(key, tab, amount) }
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
    private fun pressPreview(key: String, tab: NativeTab, amount: Float) {
        if (tab.button.width == 0) return
        surface.press(row.left + tab.button.left + tab.button.width / 2f,
            row.top + tab.button.top + tab.indicatorCenterY(), amount, key == activeKey)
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
    /** Where something dropped into [key]'s tab should land, in window pixels. */
    internal fun landing(key: String): android.graphics.PointF? {
        val tab = tabs[key]?.takeIf { it.button.width > 0 } ?: return null
        val at = IntArray(2); tab.button.getLocationInWindow(at)
        return android.graphics.PointF(at[0] + tab.button.width / 2f, at[1] + tab.indicatorCenterY())
    }
    /** The tab takes what fell into it: it dips, springs back and the dock blooms under it. */
    internal fun receive(key: String) { if (motionEnabled) tabs[key]?.receive() }
    override fun onDetachedFromWindow() { StayFlight.dock(null); surface.stop(); tabs.values.forEach { it.dispose() }; super.onDetachedFromWindow() }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        StayFlight.dock(this)
        tabs.forEach { (key, tab) -> tab.select(key == activeKey, false) }
    }
}

/**
 * The selection pill as a liquid: its two ends ride separate springs. The end facing the new tab
 * is stiff and leaves first, the far end is soft and catches up, so the pill stretches thin
 * while it travels and gathers back on arrival, where a short glow marks the landing.
 * Pure, so the shape is unit tested and mirrored by docs/previews/navbar-motion.html.
 */
internal object DockPill {
    const val LEAD_STIFFNESS = 620f
    const val LEAD_DAMPING = 39.8f   // ζ≈.80
    const val TRAIL_STIFFNESS = 230f
    const val TRAIL_DAMPING = 24.9f  // ζ≈.82
    const val CROSS_STIFFNESS = 400f
    const val CROSS_DAMPING = 34f    // ζ≈.85
    const val LANDING_MS = 640L
    /** Half extents in dp along the bar and across it, for a horizontal dock. */
    const val HALF_LONG = 27f
    const val HALF_SHORT = 16f
    /** How far apart (dp) the two ends must be for the pill to reach its thinnest. */
    const val STRETCH_SPAN = 72f
    const val THIN = .2f

    /** 0 at rest, 1 once the ends are [STRETCH_SPAN] apart. */
    fun stretch(lo: Float, hi: Float, density: Float) = (kotlin.math.abs(hi - lo) / (STRETCH_SPAN * density)).coerceIn(0f, 1f)
    /** The pill thins while stretched, like a drop pulled along: the factor on its short half extent. */
    fun thinning(lo: Float, hi: Float, density: Float) = 1f - THIN * stretch(lo, hi, density)
    /** Landing glow over the [LANDING_MS] pulse: 0 at both ends, peaking as the far end lands. */
    fun glow(pulse: Float) = TabBeats.hop(pulse, .18f, .62f)
}

private class DockSurface(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val indicatorBounds = RectF()
    // Two ends along the bar's axis and one centre across it, so the same pill flows across the dock or down the rail.
    private val lo = ChromeMotion(0f) { invalidate() }
    private val hi = ChromeMotion(0f) { invalidate() }
    private val cross = ChromeMotion(0f) { invalidate() }
    private val pulse = ChromeMotion(1f) { invalidate() }
    private var indicatorReady = false
    // A finger on a tab: where, and how far in (the tab's own press spring, overshoot included).
    private var pressMain = 0f
    private var pressCross = 0f
    private var pressAmount = 0f
    private var pressOnActive = false
    private val glowShader = RadialGradient(0f, 0f, 1f, intArrayOf(Color.WHITE, Color.WHITE, Color.TRANSPARENT), floatArrayOf(0f, .35f, 1f), Shader.TileMode.CLAMP)
    private val glowMatrix = Matrix()
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = glowShader }
    var accent = Color.WHITE
        set(value) { field = value; invalidate() }
    fun select(x: Float, y: Float, animate: Boolean) {
        val main = if (vertical) y else x
        val across = if (vertical) x else y
        if (animate && indicatorReady) {
            val centre = (lo.value + hi.value) / 2f
            val forward = main >= centre
            val lead = if (forward) hi else lo
            val trail = if (forward) lo else hi
            lead.spring(main, DockPill.LEAD_DAMPING, DockPill.LEAD_STIFFNESS, 1f, retune = true)
            trail.spring(main, DockPill.TRAIL_DAMPING, DockPill.TRAIL_STIFFNESS, 1f, retune = true)
            cross.spring(across, DockPill.CROSS_DAMPING, DockPill.CROSS_STIFFNESS, 1f, retune = true)
            pulse.snap(0f); pulse.curve(1f, DockPill.LANDING_MS, LinearInterpolator())
        } else { lo.snap(main); hi.snap(main); cross.snap(across); pulse.snap(1f) }
        indicatorReady = true
        invalidate()
    }
    fun press(x: Float, y: Float, amount: Float, onActive: Boolean) {
        pressMain = if (vertical) y else x; pressCross = if (vertical) x else y
        pressAmount = amount; pressOnActive = onActive
        invalidate()
    }
    fun resetIndicator() { indicatorReady = false; stop(); invalidate() }
    fun stop() { lo.cancel(); hi.cancel(); cross.cancel(); pulse.snap(1f) }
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
    /** A soft accent bloom of [radius] around ([main], [across]). */
    private fun bloom(canvas: Canvas, main: Float, across: Float, radius: Float, alpha: Int) {
        if (alpha <= 0) return
        val cx = if (vertical) across else main; val cy = if (vertical) main else across
        glowMatrix.setScale(radius, radius * .72f); glowMatrix.postTranslate(cx, cy)
        glowShader.setLocalMatrix(glowMatrix)
        glowPaint.colorFilter = PorterDuffColorFilter(accent, PorterDuff.Mode.SRC_IN)
        glowPaint.alpha = alpha.coerceAtMost(255)
        canvas.drawCircle(cx, cy, radius, glowPaint)
    }
    /** The pill spanning [a]..[b] along the bar, centred on [across], [short] thick. */
    private fun pill(canvas: Canvas, a: Float, b: Float, across: Float, long: Float, short: Float, alpha: Int) {
        val lo = minOf(a, b) - long; val hi = maxOf(a, b) + long
        if (vertical) indicatorBounds.set(across - short, lo, across + short, hi)
        else indicatorBounds.set(lo, across - short, hi, across + short)
        paint.color = ColorUtils.setAlphaComponent(accent, alpha.coerceIn(0, 255))
        val radius = minOf(indicatorBounds.width(), indicatorBounds.height()) / 2f
        canvas.drawRoundRect(indicatorBounds, radius, radius, paint)
    }
    override fun onDraw(canvas: Canvas) {
        val dockRadius = if (vertical) dp(28f) else bounds.height() / 2f
        paint.shader = null; paint.color = ink
        canvas.drawRoundRect(bounds, dockRadius, dockRadius, paint)
        if (shade != null) {
            paint.shader = shade; paint.alpha = (255 * shadeOpacity.coerceIn(0f, 1f)).toInt()
            canvas.drawRoundRect(bounds, dockRadius, dockRadius, paint)
        }
        paint.shader = null
        if (!dark && ink != Color.TRANSPARENT) {
            val strokeW = dp(1f)
            strokePaint.strokeWidth = strokeW
            strokePaint.color = 0x1A000000
            borderBounds.set(strokeW * 0.5f, strokeW * 0.5f, bounds.width() - strokeW * 0.5f, bounds.height() - strokeW * 0.5f)
            canvas.drawRoundRect(borderBounds, dockRadius, dockRadius, strokePaint)
        }
        val density = resources.displayMetrics.density
        val long = (if (vertical) DockPill.HALF_SHORT else DockPill.HALF_LONG) * density
        val shortRest = (if (vertical) DockPill.HALF_LONG else DockPill.HALF_SHORT) * density
        val held = pressAmount.coerceIn(0f, 1f)
        // A finger on another tab previews the pill there: a faint ghost growing in under it.
        if (held > .01f && !pressOnActive) {
            val grow = .82f + .18f * held
            bloom(canvas, pressMain, pressCross, dp(34f), (46 * held).toInt())
            pill(canvas, pressMain, pressMain, pressCross, long * grow, shortRest * grow, ((if (dark) 22 else 18) * held).toInt())
        }
        if (indicatorReady) {
            val glow = DockPill.glow(pulse.value) + (if (pressOnActive) .6f * held else 0f)
            val centre = (lo.value + hi.value) / 2f
            bloom(canvas, centre, cross.value, dp(40f), ((if (dark) 30 else 18) + 70 * glow).toInt())
            pill(canvas, lo.value, hi.value, cross.value, long, shortRest * DockPill.thinning(lo.value, hi.value, density), (if (dark) 38 else 30) + (34 * glow).toInt())
        }
    }
}

private class NativeTab(context: Context, name: String, label: String) {
    private val kind = when (name) { "home", "index" -> "tab-home"; "library" -> "tab-library"; "search", "tidal" -> "tab-search"; else -> "tab-playlists" }
    private val icon = FrameLayout(context).apply { clipChildren = false; clipToPadding = false }
    private val glyph = TabGlyph(context, name)
    private val text = context.chromeText(12f, 600).apply {
        this.text = label; gravity = Gravity.CENTER; letterSpacing = 0f
    }
    private var muted = Color.WHITE
    private var accent = Color.WHITE
    private val selected = ChromeMotion(0f) { update() }
    // The arrival: StayIcons beats layered on the held pose while the screen opens (0 → 1, linear).
    private val arrival = ChromeMotion(1f) { glyph.flourish = it }
    private val startPose = Runnable { selected.spring(1f, 19f, 300f, 1f, retune = true) }
    var motionEnabled = true
    /** Tells the bar how far the finger is in, so the dock can preview the pill and bloom under it. */
    var onPress: ((Float) -> Unit)? = null
    // Held: lift and light up quickly. Released: an underdamped spring (ζ≈.38) dips past rest,
    // which is what makes the icon land instead of just sinking back.
    private val press = ChromeMotion(0f) { glyph.press = it; update(); onPress?.invoke(it) }
    val button = ChromeButton(context) { held ->
        when {
            !motionEnabled -> press.snap(0f)
            held -> press.curve(1f, 120L, PathInterpolator(.33f, 1f, .68f, 1f))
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
     * Arriving plays the icon's arrival beats and starts the pose spring (ζ≈.55) once the
     * anticipation has read; leaving settles straight home (ζ≈.9) and lets any beat finish.
     */
    fun select(value: Boolean, animate: Boolean) {
        button.isSelected = value
        button.removeCallbacks(startPose)
        val target = if (value) 1f else 0f
        if (!animate || !motionEnabled) { selected.snap(target); arrival.snap(1f); press.snap(0f); return }
        if (value) {
            if (kind in StayIcons.ARRIVES) {
                arrival.snap(0f); arrival.curve(1f, StayIcons.ARRIVAL_MS, LinearInterpolator())
                button.postDelayed(startPose, StayIcons.ARRIVAL_DELAY_MS)
            } else startPose.run()
        } else {
            arrival.snap(1f)
            selected.spring(0f, 27f, 300f, 1f, retune = true)
        }
    }
    fun receive() {
        button.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (kind in StayIcons.ARRIVES) { arrival.snap(0f); arrival.curve(1f, StayIcons.ARRIVAL_MS, LinearInterpolator()) }
        press.curve(1f, 90L, PathInterpolator(.33f, 1f, .68f, 1f)) { press.spring(0f, 13f, 420f, 1f) }
    }
    private fun update() {
        val s = selected.value
        val p = press.value
        // Lift on press (the dip on release comes from the spring's overshoot), and a half-step rise once selected.
        icon.translationY = -button.dp(.5f) * s - button.dp(2.5f) * p
        text.translationY = -button.dp(1f) * s.coerceIn(0f, 1.2f)
        glyph.selection = s
        text.setTextColor(ColorUtils.blendARGB(muted, accent, (s + .3f * p.coerceAtLeast(0f)).coerceIn(0f, 1f)))
    }
    fun indicatorCenterY() = (icon.parent as View).top + icon.top + icon.height / 2f
    fun dispose() { button.removeCallbacks(startPose); selected.cancel(); arrival.snap(1f); press.snap(0f) }
}

private const val RAIL_TAB_HEIGHT = 76
