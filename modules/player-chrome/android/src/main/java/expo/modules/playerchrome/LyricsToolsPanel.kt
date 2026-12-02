package expo.modules.playerchrome

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.json.JSONObject
import kotlin.math.abs

/**
 * The lyrics tools as one card that grows out of its button: the animation style on a strip whose
 * marker slides between choices, three tiles for font / translation / alternative lyrics, and the
 * timing stepper. Built once; state changes animate in place instead of rebuilding the views.
 */
internal class LyricsToolsPanel(
    context: Context,
    private val send: (String, Map<String, Any>) -> Unit,
    private val openChoices: () -> Unit,
) : LinearLayout(context) {
    private val styleTitle = caption("ESTILO")
    private val styleName = SwapText(context, 12f, 700, Gravity.END)
    private val strip = StyleStrip(context) { send("lyricsMotion", mapOf("id" to it)) }
    private val fontTile = ToolTile(context, "font", null, "Fuente") { send("lyricsFont", emptyMap()) }
    private val translateTile = ToolTile(context, null, "A文", "Traducción") { send("lyricsTranslate", emptyMap()) }
    private val choicesTile = ToolTile(context, "layers-outline", null, "Letras") { openChoices() }
    private val tiles = LinearLayout(context)
    private val syncTitle = caption("SINCRONÍA")
    private val minus = stepper("−", "Mostrar la letra 50 milisegundos antes", -50)
    private val plus = stepper("+", "Mostrar la letra 50 milisegundos después", 50)
    private val offsetValue = SwapText(context, 14f, 700, Gravity.CENTER).apply {
        isClickable = true; isFocusable = true; contentDescription = "Restablecer sincronía"
        setOnClickListener { send("lyricsReset", emptyMap()) }
    }
    private val rows: List<View>
    private var text = Color.WHITE
    private var secondary = Color.WHITE
    private var accent = Color.WHITE

    init {
        orientation = VERTICAL
        setPadding(px(14), px(14), px(14), px(12))
        clipChildren = false; clipToPadding = false
        elevation = dp(18f)

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(4), 0, px(4), 0) }
        header.addView(styleTitle, LayoutParams(0, -2, 1f))
        header.addView(styleName, LayoutParams(px(140), px(18)))
        addView(header, LayoutParams(-1, -2))
        addView(strip, LayoutParams(-1, px(52)).apply { topMargin = px(6) })

        tiles.addView(fontTile, LayoutParams(0, px(76), 1f))
        tiles.addView(translateTile, LayoutParams(0, px(76), 1f).apply { leftMargin = px(8) })
        tiles.addView(choicesTile, LayoutParams(0, px(76), 1f).apply { leftMargin = px(8) })
        addView(tiles, LayoutParams(-1, -2).apply { topMargin = px(12) })

        val sync = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(4), 0, 0, 0) }
        sync.addView(syncTitle, LayoutParams(0, -2, 1f))
        sync.addView(minus, LayoutParams(px(40), px(40)))
        sync.addView(offsetValue, LayoutParams(px(84), px(40)))
        sync.addView(plus, LayoutParams(px(40), px(40)))
        addView(sync, LayoutParams(-1, -2).apply { topMargin = px(10) })
        rows = listOf(header, strip, tiles, sync)
    }

    private fun caption(value: String) = context.playerText(10f, 800).apply { text = value; letterSpacing = 0.14f }

    private fun stepper(glyph: String, label: String, step: Int) = context.playerText(18f, 600).apply {
        text = glyph; gravity = Gravity.CENTER; contentDescription = label; isClickable = true; isFocusable = true
        setOnClickListener { send("lyricsOffset", mapOf("step" to step)) }
    }

    fun colors(text: Int, secondary: Int, accent: Int, surface: Int, border: Int) {
        this.text = text; this.secondary = secondary; this.accent = accent
        // Opaque enough to read over the words it covers, tinted by the song.
        val card = ColorUtils.compositeColors(alphaColor(text, 0.07f), ColorUtils.setAlphaComponent(surface, 245))
        background = roundSurface(card, dp(26f)).apply { setStroke(px(1), border) }
        styleTitle.setTextColor(alphaColor(secondary, 0.8f)); syncTitle.setTextColor(alphaColor(secondary, 0.8f))
        styleName.setColor(accent); offsetValue.setColor(text)
        listOf(minus, plus).forEach {
            it.setTextColor(text); it.background = roundSurface(alphaColor(text, 0.06f), dp(20f)).apply { setStroke(px(1), alphaColor(text, 0.12f)) }
        }
        strip.colors(alphaColor(text, 0.62f), accent)
        listOf(fontTile, translateTile, choicesTile).forEach { it.colors(text, secondary, accent) }
    }

    fun bind(state: JSONObject) {
        val motion = state.optString("motionId")
        strip.select(motion)
        styleName.set(STYLE_NAMES[motion] ?: "")
        fontTile.setValue(state.optString("fontLabel", "Clásica"))
        val translating = state.optBoolean("translate")
        translateTile.setActive(translating)
        translateTile.setValue(if (translating) "Activada" else "Apagada")
        translateTile.contentDescription = if (translating) "Ocultar traducción" else "Mostrar traducción"
        val choices = state.optJSONArray("choices")?.length() ?: 0
        // Only lyrics with an alternative earn the third tile; the other two share the row.
        choicesTile.visibility = if (choices > 0) VISIBLE else GONE
        choicesTile.setValue(if (choices == 1) "1 opción" else "$choices opciones")
        val offset = state.optLong("offset")
        offsetValue.set(if (offset == 0L) "0 ms" else "${if (offset > 0) "+" else "−"}${abs(offset)} ms")
    }

    /** 0 folded into the button, 1 open: the card scales out of the corner, its rows follow one by one. */
    fun reveal(p: Float) {
        val card = FullPlayerMotion.range(p, 0f, 0.42f)
        alpha = card
        pivotX = width.toFloat(); pivotY = height.toFloat()
        scaleX = 0.86f + 0.14f * FullPlayerMotion.decelerated.getInterpolation(card); scaleY = scaleX
        for ((index, row) in rows.withIndex()) {
            val r = FullPlayerMotion.decelerated.getInterpolation(FullPlayerMotion.range(p, 0.1f + index * 0.08f, 0.62f + index * 0.08f))
            row.alpha = r; row.translationY = dp(10f) * (1f - r)
        }
    }

    companion object {
        val STYLES = listOf(
            "stardust" to "star-four-points", "aurora" to "aurora", "neon" to "cricket", "ember" to "candle", "silk" to "water",
        )
        val STYLE_NAMES = mapOf(
            "stardust" to "Polvo de estrellas", "aurora" to "Aurora", "neon" to "Neón", "ember" to "Brasa", "silk" to "Seda",
        )
    }
}

/** Five styles in a row; a soft marker slides to the chosen one and stretches as it travels. */
private class StyleStrip(context: Context, private val pick: (String) -> Unit) : FrameLayout(context) {
    private val marker = View(context)
    private val buttons = LyricsToolsPanel.STYLES.map { (id, icon) ->
        PlayerControl(context, icon, 21f, "Estilo ${LyricsToolsPanel.STYLE_NAMES[id]}") { pick(id) }.apply { lyricsControl = true }
    }
    private var selected = -1
    private val slide = ChromeMotion(0f) { place() }
    private var accent = Color.WHITE

    init {
        clipChildren = false
        addView(marker)
        buttons.forEach { addView(it) }
    }

    fun colors(ink: Int, accent: Int) {
        this.accent = accent
        buttons.forEach { it.colors(ink, accent) }
        marker.background = roundSurface(alphaColor(accent, 0.16f), dp(22f)).apply { setStroke(px(1), alphaColor(accent, 0.42f)) }
    }

    fun select(id: String) {
        val index = LyricsToolsPanel.STYLES.indexOfFirst { it.first == id }
        if (index == selected) return
        val first = selected < 0
        selected = index
        buttons.forEachIndexed { i, b -> b.selected(i == index) }
        marker.visibility = if (index < 0) INVISIBLE else VISIBLE
        if (index < 0) return
        if (first || width == 0) slide.snap(index.toFloat()) else slide.spring(index.toFloat(), 20f, 260f, 0.72f)
    }

    private fun place() {
        if (width == 0) return
        val cell = width / buttons.size.toFloat()
        val size = dp(44f)
        // Travelling, the marker stretches toward where it is going, like a drop being pulled.
        val stretch = abs(slide.value - selected).coerceAtMost(1f) * cell * 0.45f
        val w = size + stretch
        marker.measure(MeasureSpec.makeMeasureSpec(w.toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size.toInt(), MeasureSpec.EXACTLY))
        val cx = cell * (slide.value + 0.5f)
        val top = ((height - size) / 2f).toInt()
        marker.layout((cx - w / 2f).toInt(), top, (cx + w / 2f).toInt(), top + size.toInt())
    }

    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, h)
        val size = px(48)
        buttons.forEach { it.measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)) }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cell = width / buttons.size.toFloat()
        buttons.forEachIndexed { i, button ->
            val x = (cell * (i + 0.5f) - button.measuredWidth / 2f).toInt(); val y = (height - button.measuredHeight) / 2
            button.layout(x, y, x + button.measuredWidth, y + button.measuredHeight)
        }
        place()
    }

    override fun onDetachedFromWindow() { slide.cancel(); super.onDetachedFromWindow() }
}

/** A square-ish tile: a mark, a name and its current value. Pressing lifts it and lights it up. */
private class ToolTile(context: Context, icon: String?, glyph: String?, title: String, action: () -> Unit) : LinearLayout(context) {
    private val mark: View = if (icon != null) PlayerIcon(context, icon, 20f)
        else context.playerText(15f, 800).apply { text = glyph; gravity = Gravity.CENTER; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val name = context.playerText(11f, 700).apply { text = title; gravity = Gravity.CENTER; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val value = SwapText(context, 10f, 500, Gravity.CENTER)
    private val press = ChromeMotion(0f) { paint() }
    private val on = ChromeMotion(0f) { paint() }
    private var active = false
    private var first = true
    private var text = Color.WHITE
    private var secondary = Color.WHITE
    private var accent = Color.WHITE

    init {
        orientation = VERTICAL; gravity = Gravity.CENTER; isClickable = true; isFocusable = true
        contentDescription = title
        addView(mark, LayoutParams(if (mark is TextView) -2 else px(24), px(24)))
        addView(name, LayoutParams(-1, -2).apply { topMargin = px(5) })
        addView(value, LayoutParams(-1, px(14)).apply { topMargin = px(2) })
        setOnClickListener { action() }
    }

    fun colors(text: Int, secondary: Int, accent: Int) { this.text = text; this.secondary = secondary; this.accent = accent; paint() }
    fun setValue(next: String) { value.set(next) }
    fun setActive(value: Boolean) {
        if (value == active && !first) return
        active = value
        if (first) on.snap(if (value) 1f else 0f) else on.spring(if (value) 1f else 0f, 18f, 260f, 0.8f)
        first = false
    }

    override fun setPressed(pressed: Boolean) {
        if (pressed != isPressed) { if (pressed) press.timing(1f, 90) else press.spring(0f, 16f, 320f, 0.55f) }
        super.setPressed(pressed)
    }

    private fun paint() {
        val o = on.value.coerceIn(0f, 1f); val p = press.value
        val fill = ColorUtils.blendARGB(alphaColor(text, 0.05f + p * 0.05f), alphaColor(accent, 0.18f + p * 0.06f), o)
        val stroke = ColorUtils.blendARGB(alphaColor(text, 0.1f + p * 0.12f), alphaColor(accent, 0.55f), o)
        background = roundSurface(fill, dp(18f)).apply { setStroke(px(1), stroke) }
        translationY = -dp(2f) * p
        val ink = ColorUtils.blendARGB(text, accent, o)
        when (mark) { is PlayerIcon -> mark.ink = ink; is TextView -> mark.setTextColor(ink) }
        name.setTextColor(ink)
        value.setColor(ColorUtils.blendARGB(alphaColor(secondary, 0.78f), alphaColor(accent, 0.9f), o))
    }

    override fun onDetachedFromWindow() { press.cancel(); on.cancel(); super.onDetachedFromWindow() }
}

/** A label whose new value rises in as the old one lifts away, so a change is seen, not missed. */
internal class SwapText(context: Context, size: Float, weight: Int, private val align: Int) : FrameLayout(context) {
    private val a = context.playerText(size, weight).apply { gravity = align or Gravity.CENTER_VERTICAL }
    private val b = context.playerText(size, weight).apply { gravity = align or Gravity.CENTER_VERTICAL; alpha = 0f }
    private var front = a
    private var current: String? = null

    init {
        clipChildren = true
        addView(a, LayoutParams(-1, -1)); addView(b, LayoutParams(-1, -1))
    }

    fun setColor(color: Int) { a.setTextColor(color); b.setTextColor(color) }

    fun set(value: String) {
        if (value == current) return
        val firstValue = current == null
        current = value
        contentDescription = value
        if (firstValue || !isAttachedToWindow || height == 0) { front.text = value; return }
        val leaving = front
        val arriving = if (front === a) b else a
        front = arriving
        val rise = dp(8f)
        leaving.animate().cancel(); arriving.animate().cancel()
        arriving.text = value; arriving.alpha = 0f; arriving.translationY = rise
        leaving.animate().alpha(0f).translationY(-rise).setStartDelay(0).setDuration(160).setInterpolator(FullPlayerMotion.accelerated).start()
        arriving.animate().alpha(1f).translationY(0f).setStartDelay(60).setDuration(300).setInterpolator(FullPlayerMotion.decelerated).start()
    }
}
