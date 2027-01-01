package expo.modules.playerchrome

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import kotlin.math.roundToInt

/**
 * StaySound's own controls. Every native screen uses these instead of Material's stock switch,
 * button, text field and progress wheel, so a dialog opened from Settings and one opened from a
 * playlist are made of the same parts.
 */
class StayPalette(
    val surface: Int,
    val ink: Int,
    val muted: Int,
    accent: Int,
    val dark: Boolean,
    error: Int = if (dark) 0xffffb4ab.toInt() else 0xffba1a1a.toInt(),
    motion: Boolean = true,
) {
    val accent = stayReadableAccent(accent, surface, dark)
    val onAccent = stayContrastInk(this.accent)
    val error = stayReadableAccent(error, surface, dark)
    /** One step up from the surface: fields, unselected controls, grouped rows. */
    val fill = ColorUtils.blendARGB(surface, ink, if (dark) .08f else .05f)
    val raised = ColorUtils.blendARGB(surface, ink, if (dark) .16f else .10f)
    val hairline = stayHairline(ink, dark)
    private val wantsMotion = motion
    /** False in lightweight mode and when the system turned animations off. */
    val motion get() = wantsMotion && stayMotionEnabled()
}

fun stayMotionEnabled() = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

internal val STAY_SETTLE = PathInterpolator(.16f, 1f, .3f, 1f)
internal val STAY_STANDARD = PathInterpolator(.2f, 0f, 0f, 1f)

/** StaySound text at [size] sp; wraps, and is read by TalkBack. */
fun Context.stayText(value: CharSequence, size: Float, weight: Int = 500, color: Int = Color.WHITE): TextView =
    playerText(size, weight).apply { setSingleLine(false); ellipsize = null; text = value; setTextColor(color) }

/** Technical values (Hz, ms, versions) are set in mono. */
fun Context.stayMono(value: CharSequence, size: Float, color: Int = Color.WHITE): TextView = stayText(value, size, 400, color).apply {
    runCatching { com.facebook.react.common.assets.ReactFontManager.getInstance().getTypeface("SpaceMono", 400, false, context.assets) }
        .getOrNull()?.let { typeface = it }
}

/** The finger lifts a control a touch toward itself; the ripple lights it. */
fun stayLift(view: View, distanceDp: Float = 2f) {
    val rise = -distanceDp * view.resources.displayMetrics.density
    view.stateListAnimator = android.animation.StateListAnimator().apply {
        addState(intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled),
            android.animation.ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, rise).setDuration(120L).apply { interpolator = STAY_STANDARD })
        addState(intArrayOf(), android.animation.ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, 0f).setDuration(260L).apply { interpolator = STAY_SETTLE })
    }
}

/** A small record turning: the one sign that StaySound is working on something. */
class StaySpinner(context: Context, ink: Int = Color.WHITE) : View(context) {
    var ink = ink
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()
    private var turn = .12f
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100L; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { turn = it.animatedValue as Float; invalidate() }
    }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private fun update() {
        val run = isAttachedToWindow && isShown && stayMotionEnabled()
        if (run && !clock.isStarted) clock.start() else if (!run && clock.isStarted) clock.cancel()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); update() }
    override fun onDetachedFromWindow() { clock.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); update() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); update() }
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val line = (minOf(width, height) * .09f).coerceAtLeast(dp(1.5f))
        val r = minOf(width, height) / 2f - line / 2f
        paint.style = Paint.Style.STROKE; paint.strokeWidth = line
        paint.color = alphaColor(ink, .2f); canvas.drawCircle(cx, cy, r, paint)
        paint.color = ink; oval.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(oval, turn * 360f - 90f, 84f, false, paint)
        paint.style = Paint.Style.FILL; canvas.drawCircle(cx, cy, r * .26f, paint)
    }
}

/**
 * On/off as a record sliding along its groove. It never takes touches: the whole row toggles it,
 * and the row's pressed state stretches the thumb toward where it will go.
 */
class StaySwitch(context: Context, private var palette: StayPalette, checked: Boolean) : View(context) {
    var checked = checked
        private set
    private val slide = ChromeMotion(if (checked) 1f else 0f) { invalidate() }
    private val squeeze = ChromeMotion(0f) { invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    fun paint(next: StayPalette) { palette = next; invalidate() }
    fun set(value: Boolean, animate: Boolean = true) {
        if (value == checked) return
        checked = value
        val target = if (value) 1f else 0f
        if (animate && palette.motion && isAttachedToWindow) slide.spring(target, 26f, 340f, 1f) else slide.snap(target)
    }
    override fun setPressed(pressed: Boolean) {
        if (pressed != isPressed) { if (palette.motion) squeeze.curve(if (pressed) 1f else 0f, if (pressed) 120L else 240L, STAY_SETTLE) else squeeze.snap(0f) }
        super.setPressed(pressed)
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(px(50), px(30))
    override fun onDraw(canvas: Canvas) {
        val t = slide.value.coerceIn(0f, 1f)
        val h = height.toFloat(); val w = width.toFloat()
        rect.set(0f, 0f, w, h)
        paint.style = Paint.Style.FILL
        paint.color = gammaColor(palette.raised, palette.accent, t)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        val pad = dp(3f); val size = h - pad * 2f
        val long = size + dp(5f) * squeeze.value
        val left = pad + (w - pad * 2f - long) * slide.value.coerceIn(-.04f, 1.04f)
        val rest = if (palette.dark) ColorUtils.blendARGB(palette.surface, palette.ink, .78f) else Color.WHITE
        paint.color = gammaColor(rest, palette.onAccent, t)
        rect.set(left, pad, left + long, pad + size)
        canvas.drawRoundRect(rect, size / 2f, size / 2f, paint)
        // The spindle hole: the thumb is a record, not a plain knob.
        paint.color = gammaColor(palette.raised, palette.accent, t)
        canvas.drawCircle(rect.centerX(), rect.centerY(), dp(2.6f), paint)
    }
    override fun onDetachedFromWindow() { slide.snap(if (checked) 1f else 0f); squeeze.snap(0f); super.onDetachedFromWindow() }
}

/** The app's pill button. [busy] swaps the label for the record without changing its size. */
class StayButton(context: Context, private var palette: StayPalette, label: String, private val kind: Kind = Kind.PRIMARY,
    icon: String = "", action: () -> Unit) : FrameLayout(context) {
    enum class Kind { PRIMARY, TONAL, PLAIN, DANGER }
    private val content = LinearLayout(context).apply { gravity = Gravity.CENTER }
    private val text = context.playerText(15.5f, 700).apply { this.text = label }
    private val mark = if (icon.isEmpty()) null else StayIconView(context, icon)
    private val spinner = StaySpinner(context).apply { alpha = 0f; visibility = GONE }
    private val lift = palette.motion && kind != Kind.PLAIN
    var label: CharSequence
        get() = text.text
        set(value) { if (text.text.toString() != value.toString()) { text.text = value; contentDescription = value } }
    var busy = false
        set(value) {
            if (field == value) return
            field = value; isEnabled = !value
            spinner.visibility = VISIBLE
            val time = if (palette.motion) 180L else 0L
            content.animate().alpha(if (value) 0f else 1f).setDuration(time).start()
            spinner.animate().alpha(if (value) 1f else 0f).setDuration(time).withEndAction { if (!busy) spinner.visibility = GONE }.start()
        }
    init {
        minimumHeight = px(52); setPadding(px(22), 0, px(22), 0)
        mark?.let { content.addView(it, LinearLayout.LayoutParams(px(20), px(20)).apply { rightMargin = px(8) }) }
        content.addView(text)
        addView(content, LayoutParams(-2, -2, Gravity.CENTER))
        addView(spinner, LayoutParams(px(22), px(22), Gravity.CENTER))
        contentDescription = label; text.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = true; isFocusable = true
        paint(palette)
        if (lift) stayLift(this)
        setOnClickListener { action() }
    }
    /** For buttons that live in a page whose palette changes with the song. */
    fun paint(next: StayPalette) {
        palette = next
        val tint = when (kind) {
            Kind.PRIMARY -> next.onAccent; Kind.TONAL -> next.ink; Kind.PLAIN -> next.muted; Kind.DANGER -> stayContrastInk(next.error)
        }
        val fill = when (kind) {
            Kind.PRIMARY -> next.accent; Kind.TONAL -> next.fill; Kind.PLAIN -> Color.TRANSPARENT; Kind.DANGER -> next.error
        }
        val radius = dp(26f)
        text.setTextColor(tint); spinner.ink = tint; mark?.ink = tint; mark?.motion?.enabled = next.motion
        background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(tint, 40)), roundSurface(fill, radius), roundSurface(Color.WHITE, radius))
    }
    override fun setEnabled(enabled: Boolean) { super.setEnabled(enabled); alpha = if (enabled || busy) 1f else .45f }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info); info.className = "android.widget.Button"
    }
}

/** What a list shows when it has nothing to show: a short name for it and, when there is one, the way out. */
class StayEmpty(context: Context) : LinearLayout(context) {
    private val title = context.stayText("", 20f, 700).apply { gravity = Gravity.CENTER; letterSpacing = -.015f; ViewCompat.setAccessibilityHeading(this, true) }
    private val detail = context.stayText("", 14.5f, 400).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }
    private var button: StayButton? = null
    private var run: () -> Unit = {}
    init {
        orientation = VERTICAL; gravity = Gravity.CENTER; setPadding(px(32), px(24), px(32), px(24))
        addView(title, LayoutParams(-1, -2)); addView(detail, LayoutParams(-1, -2).apply { topMargin = px(8) })
    }
    fun show(palette: StayPalette, heading: String, text: String = "", action: String = "", busy: Boolean = false, onAction: () -> Unit = {}) {
        run = onAction
        title.text = heading; title.setTextColor(palette.ink)
        detail.text = text; detail.setTextColor(palette.muted); detail.visibility = if (text.isBlank()) GONE else VISIBLE
        if (action.isNotEmpty() && button == null) button = StayButton(context, palette, action) { run() }.also {
            addView(it, LayoutParams(-2, px(52)).apply { topMargin = px(24) })
        }
        button?.let {
            it.visibility = if (action.isEmpty()) GONE else VISIBLE
            it.paint(palette); if (action.isNotEmpty()) it.label = action; it.busy = busy
        }
    }
}

/** Brings [view] in from [distanceDp] below (or above, when negative) where another view just stepped aside. */
fun stayArrive(view: View, distanceDp: Float = 8f, motion: Boolean = true) {
    view.animate().cancel()
    if (!motion || !stayMotionEnabled() || !view.isAttachedToWindow) { view.alpha = 1f; view.translationY = 0f; return }
    view.alpha = 0f; view.translationY = distanceDp * view.resources.displayMetrics.density
    view.animate().alpha(1f).translationY(0f).setDuration(280L).setInterpolator(STAY_SETTLE).start()
}

/** A filled text field with its name above it; the outline lights up with focus and turns to the error. */
class StayField(context: Context, private var palette: StayPalette, label: String, value: String = "",
    secret: Boolean = false, multiline: Boolean = false, showLabel: String = "Ver", hideLabel: String = "Ocultar") : LinearLayout(context) {
    private val box = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val surface = GradientDrawable().apply { setColor(palette.fill); cornerRadius = dp(16f) }
    private val heading = context.stayText(label, 13f, 600, palette.muted).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val problem = context.stayText("", 13f, 500, palette.error).apply { visibility = GONE; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val ring = ChromeMotion(0f) { drawRing() }
    val input = EditText(context)
    var text: String
        get() = input.text.toString()
        set(value) { if (value != text) input.setText(value) }
    var error = ""
        set(value) {
            field = value; problem.text = value
            problem.visibility = if (value.isEmpty()) GONE else VISIBLE
            drawRing()
        }
    init {
        orientation = VERTICAL
        if (label.isNotEmpty()) addView(heading, LayoutParams(-1, -2).apply { leftMargin = px(4); bottomMargin = px(8) })
        box.background = surface
        val plain = InputType.TYPE_CLASS_TEXT or when {
            secret -> InputType.TYPE_TEXT_VARIATION_PASSWORD
            multiline -> InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            else -> InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        input.apply {
            background = null; inputType = plain
            setSingleLine(!multiline); if (multiline) { maxLines = 4; minLines = 2; gravity = Gravity.TOP }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); typeface = context.playerText(16f, 500).typeface
            setTextColor(palette.ink); setHintTextColor(ColorUtils.setAlphaComponent(palette.muted, 150))
            highlightColor = ColorUtils.setAlphaComponent(palette.accent, 70)
            if (Build.VERSION.SDK_INT >= 29) textCursorDrawable = GradientDrawable().apply { setColor(palette.accent); setSize(px(2), 0) }
            minimumHeight = px(54); setPadding(px(16), px(15), px(16), px(15)); includeFontPadding = false
            contentDescription = label; setText(value); setSelection(text.length)
            setOnFocusChangeListener { _, focused -> ring.curve(if (focused) 1f else 0f, 180L, STAY_STANDARD) }
            doAfterTextChanged { if (error.isNotEmpty()) error = "" }
        }
        box.addView(input, LayoutParams(0, -2, 1f))
        if (secret) box.addView(context.stayText(showLabel, 13f, 700, palette.muted).apply {
            gravity = Gravity.CENTER; minimumHeight = px(48); setPadding(px(14), 0, px(16), 0); isFocusable = true
            var shown = false
            setOnClickListener {
                shown = !shown; text = if (shown) hideLabel else showLabel
                val cursor = input.selectionStart; val face = input.typeface
                input.inputType = InputType.TYPE_CLASS_TEXT or if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
                input.typeface = face; input.setSelection(cursor.coerceIn(0, input.length()))
            }
        })
        // Switching the input type resets the font; keep ours.
        input.typeface = context.playerText(16f, 500).typeface
        addView(box, LayoutParams(-1, -2))
        addView(problem, LayoutParams(-1, -2).apply { leftMargin = px(4); topMargin = px(8) })
        drawRing()
    }
    fun paint(next: StayPalette) {
        palette = next
        surface.setColor(next.fill); heading.setTextColor(next.muted); problem.setTextColor(next.error)
        input.setTextColor(next.ink); input.setHintTextColor(ColorUtils.setAlphaComponent(next.muted, 150))
        drawRing()
    }
    private fun drawRing(): Unit {
        val color = if (error.isNotEmpty()) palette.error else ColorUtils.blendARGB(palette.hairline, palette.accent, ring.value)
        surface.setStroke(dp(1f + .5f * if (error.isNotEmpty()) 1f else ring.value).roundToInt().coerceAtLeast(1), color)
    }
    fun onDone(action: () -> Unit) {
        input.imeOptions = EditorInfo.IME_ACTION_DONE
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { action(); true } else false }
    }
    override fun setEnabled(enabled: Boolean) { super.setEnabled(enabled); input.isEnabled = enabled; alpha = if (enabled) 1f else .6f }
    override fun onDetachedFromWindow() { ring.cancel(); super.onDetachedFromWindow() }
}

/** Two to four short options side by side; the lit pill slides to the one you pick. */
class StaySegments(context: Context, private var palette: StayPalette, labels: List<String>, selected: Int, private val onPick: (Int) -> Unit) : LinearLayout(context) {
    private var index = selected
    private val slide: ChromeMotion = ChromeMotion(selected.toFloat()) { tintLabels(); invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val cells = labels.mapIndexed { i, label ->
        context.playerText(14f, 600).apply {
            text = label; gravity = Gravity.CENTER; isClickable = true; isFocusable = true
            setOnClickListener {
                if (i == index) return@setOnClickListener
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                select(i); onPick(i)
            }
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.RadioButton"; info.isCheckable = true; info.isChecked = i == index
                }
            }
        }
    }
    init {
        setWillNotDraw(false)
        val pad = px(3); setPadding(pad, pad, pad, pad)
        cells.forEach { addView(it, LayoutParams(0, px(38), 1f)) }
        tintLabels()
    }
    fun paint(next: StayPalette) { palette = next; tintLabels(); invalidate() }
    fun select(next: Int, animate: Boolean = true) {
        if (next == index) return
        index = next
        if (animate && palette.motion && isAttachedToWindow) slide.spring(next.toFloat(), 30f, 380f, 1f) else slide.snap(next.toFloat())
    }
    private fun tintLabels(): Unit = cells.forEachIndexed { i, cell ->
        val near = (1f - kotlin.math.abs(slide.value - i)).coerceIn(0f, 1f)
        cell.setTextColor(ColorUtils.blendARGB(palette.muted, palette.onAccent, near))
    }
    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat(); val pad = paddingLeft.toFloat()
        paint.color = palette.raised; rect.set(0f, 0f, width.toFloat(), h); canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        val cell = (width - pad * 2f) / cells.size
        val x = pad + cell * slide.value
        paint.color = palette.accent; rect.set(x, pad, x + cell, h - pad)
        canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, paint)
        super.onDraw(canvas)
    }
    override fun onDetachedFromWindow() { slide.snap(index.toFloat()); super.onDetachedFromWindow() }
}

/** A plain value slider: thin groove, record thumb, and a tick under the finger on every step. */
class StaySlider(context: Context, private var palette: StayPalette, private val max: Int, private val step: Int, initial: Int,
    private val describe: (Int) -> String, private val onChange: (Int, Boolean) -> Unit) : View(context) {
    var value: Int = initial.coerceIn(0, max)
        private set
    private var held = false
    private val grow = ChromeMotion(0f) { invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    init { isFocusable = true; contentDescription = describe(this.value) }
    fun paint(next: StayPalette) { palette = next; invalidate() }
    fun set(next: Int) { if (!held && next != value) { value = next.coerceIn(0, max); contentDescription = describe(value); invalidate() } }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), px(44))
    private val inset get() = dp(12f)
    private fun move(x: Float) {
        val raw = ((x - inset) / (width - inset * 2f)).coerceIn(0f, 1f) * max
        val next = ((raw / step).roundToInt() * step).coerceIn(0, max)
        if (next == value) return
        value = next; contentDescription = describe(value)
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onChange(value, false); invalidate()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { held = true; parent?.requestDisallowInterceptTouchEvent(true); grow.curve(1f, 140L, STAY_SETTLE); move(event.x) }
            MotionEvent.ACTION_MOVE -> move(event.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held = false; grow.curve(0f, 260L, STAY_SETTLE); onChange(value, true) }
        }
        return true
    }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD); info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val jump = when (action) { AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> step * 5; AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -step * 5; else -> return super.performAccessibilityAction(action, arguments) }
        value = (value + jump).coerceIn(0, max); contentDescription = describe(value); invalidate(); onChange(value, true)
        return true
    }
    override fun onDraw(canvas: Canvas) {
        val y = height / 2f; val x = inset + (width - inset * 2f) * value / max
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(4f)
        paint.color = palette.raised; canvas.drawLine(inset, y, width - inset, y, paint)
        if (value > 0) { paint.color = palette.accent; canvas.drawLine(inset, y, x, y, paint) }
        paint.style = Paint.Style.FILL
        paint.color = palette.accent; canvas.drawCircle(x, y, dp(10f + 2f * grow.value), paint)
        paint.color = palette.onAccent; canvas.drawCircle(x, y, dp(2.6f), paint)
    }
    override fun onDetachedFromWindow() { grow.snap(0f); super.onDetachedFromWindow() }
}

/** Unfolds or folds [view] in a vertical list instead of popping it in and pushing the rest down at once. */
fun stayReveal(view: View, show: Boolean, motion: Boolean = true) {
    if ((view.getTag(R.id.stay_reveal) as? Boolean ?: (view.visibility == View.VISIBLE)) == show) return
    view.setTag(R.id.stay_reveal, show)
    (view.getTag(R.id.stay_reveal_animator) as? ValueAnimator)?.cancel()
    val params = view.layoutParams
    fun rest() { params.height = -2; view.layoutParams = params; view.alpha = 1f; view.visibility = if (show) View.VISIBLE else View.GONE }
    val parent = view.parent as? View
    if (!motion || !stayMotionEnabled() || parent == null || parent.width == 0 || !view.isAttachedToWindow) { rest(); return }
    val start = if (view.visibility == View.VISIBLE) view.height else 0
    view.measure(View.MeasureSpec.makeMeasureSpec(parent.width - parent.paddingLeft - parent.paddingRight, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
    val full = view.measuredHeight.coerceAtLeast(1); val end = if (show) full else 0
    params.height = start.coerceAtLeast(1); view.alpha = start / full.toFloat(); view.visibility = View.VISIBLE; view.layoutParams = params
    val animator = ValueAnimator.ofInt(start, end).apply {
        duration = if (show) 320L else 240L; interpolator = STAY_STANDARD
        addUpdateListener {
            params.height = (it.animatedValue as Int).coerceAtLeast(1); view.layoutParams = params
            view.alpha = ((it.animatedValue as Int) / full.toFloat()).coerceIn(0f, 1f)
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) { view.setTag(R.id.stay_reveal_animator, null); rest() } }
        })
    }
    view.setTag(R.id.stay_reveal_animator, animator); animator.start()
}

/** Three bars beside the song that is playing. They rest when it is paused or motion is off. */
class StayPlayingBars(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    var ink = Color.WHITE
        set(value) { if (field != value) { field = value; invalidate() } }
    var playing = false
        set(value) { if (field != value) { field = value; invalidate() } }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        paint.color = ink
        val bar = dp(3f); val gap = dp(2.5f); val total = bar * 3 + gap * 2; val base = height / 2f + dp(7f)
        val now = android.os.SystemClock.uptimeMillis(); val moving = playing && stayMotionEnabled()
        for (i in 0 until 3) {
            val level = if (moving) .35f + .65f * (.5f + .5f * kotlin.math.sin(now / PERIODS[i] + i * 1.7).toFloat()) else RESTING[i]
            val x = (width - total) / 2f + i * (bar + gap)
            rect.set(x, base - dp(14f) * level, x + bar, base)
            canvas.drawRoundRect(rect, bar / 2, bar / 2, paint)
        }
        if (moving && isShown) postInvalidateOnAnimation()
    }
    private companion object { val PERIODS = doubleArrayOf(170.0, 130.0, 210.0); val RESTING = floatArrayOf(.45f, .8f, .6f) }
}

/** A page's one solid tone: the background with a breath of its cover's color. A neutral accent leaves it alone. */
fun stayPage(base: Int, tone: Int, dark: Boolean, plain: Boolean = false): Int {
    if (plain) return base
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(tone, it) }
    if (hsl[1] < .15f) return base
    for (amount in if (dark) floatArrayOf(.10f, .06f, .03f) else floatArrayOf(.05f, .03f)) {
        val page = ColorUtils.blendARGB(base, tone, amount); val light = ColorUtils.calculateLuminance(page)
        if (if (dark) light < .02 else light > .85) return page
    }
    return base
}
