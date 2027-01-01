package expo.modules.equalizerview

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.facebook.react.common.assets.ReactFontManager
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.playerchrome.StayButton
import expo.modules.playerchrome.StayIconView
import expo.modules.playerchrome.StayPalette
import expo.modules.playerchrome.StaySegments
import expo.modules.playerchrome.stayReveal
import org.json.JSONArray
import org.json.JSONObject

/**
 * The equalizer screen. Built once and updated in place: a new snapshot only restyles what
 * changed, so dragging a band never tears the screen down under the finger.
 */
class EqualizerView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private var snapshot = JSONObject()
    private var appearance = emptyMap<String, String>()
    private var presetSignature = ""

    private val scroll = ScrollView(context)
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val backIcon = StayIconView(context, "back")
    private val back = FrameLayout(context).apply {
        isClickable = true; isFocusable = true
        addView(backIcon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        setOnClickListener { emit("back") }
    }
    private val title = expo.modules.playerchrome.StaySungText(context).apply { textSize = 34f; typeface = label(34f, 700).typeface; includeFontPadding = false; letterSpacing = -.035f; androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) }
    private val status = label(14f, 500)
    private var segments: StaySegments? = null
    private var segmentNames = emptyList<String>()
    private val modes = FrameLayout(context)
    private val curve = EqualizerBandsView(context)
    private val presetsTitle = label(20f, 700).apply { letterSpacing = -.015f; androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) }
    private val presetScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
    private val presets = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val systemPanel by lazy { StayButton(context, palette, "") { emit("systemPanel") } }

    init {
        orientation = VERTICAL
        body.setPadding(dp(20), dp(8), dp(20), dp(28))
        body.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        body.addView(title, margins(top = 16))
        body.addView(status, margins(top = 10))
        body.addView(modes, margins(top = 22))
        body.addView(curve, LinearLayout.LayoutParams(-1, dp(300)).apply { topMargin = dp(20) })
        body.addView(presetsTitle, margins(top = 24))
        presetScroll.addView(presets)
        // Presets run to both edges of the screen while they scroll.
        presetScroll.setPadding(dp(20), 0, dp(12), 0); body.clipToPadding = false
        body.addView(presetScroll, margins(top = 14).apply { marginStart = dp(-20); marginEnd = dp(-20) })
        body.addView(systemPanel, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(24) })
        scroll.isFillViewport = true
        scroll.addView(body)
        addView(scroll, LayoutParams(-1, -1))

        curve.onLevel = { band, done ->
            // The ear gets the change straight from the engine while the finger moves;
            // JS hears about it once, on release, to persist it.
            val level = band.level.toInt()
            EqualizerEngine.io.execute { EqualizerEngine.setBandLevel(context.applicationContext, band.index, level) }
            if (done) emit("band", level.toString(), band.index.toString())
        }
        update()
    }

    fun setSnapshot(value: String) { snapshot = runCatching { JSONObject(value) }.getOrDefault(JSONObject()); update() }
    fun setAppearance(value: Map<String, String>) { appearance = value; presetSignature = ""; update() }
    fun setTopInset(value: Double) { body.setPadding(dp(20), dp(value.toInt()) + dp(8), dp(20), body.paddingBottom) }
    fun setBottomInset(value: Double) { body.setPadding(dp(20), body.paddingTop, dp(20), dp(value.toInt()) + dp(28)) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun margins(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun color(key: String, fallback: Int) = runCatching {
        val raw = appearance[key]
        if (raw.isNullOrBlank()) fallback else Color.parseColor(raw)
    }.getOrDefault(fallback)
    private val background get() = color("background", if (expo.modules.playerchrome.staySystemIsDark(context)) Color.BLACK else Color.WHITE)
    private val isDark get() = expo.modules.playerchrome.stayIsDark(appearance, background)
    private val primary get() = expo.modules.playerchrome.stayReadableAccent(color("primary", if (isDark) 0xFFFFA31A.toInt() else Color.rgb(17, 17, 19)), background, isDark)
    private val ink get() = color("onSurface", if (isDark) Color.WHITE else Color.rgb(11, 11, 12))
    private val muted get() = color("onSurfaceVariant", if (isDark) 0xFF9A9A9A.toInt() else Color.rgb(94, 94, 100))
    private val surfaceVariant get() = color("surfaceVariant", if (isDark) Color.rgb(28, 28, 32) else Color.rgb(242, 242, 243))
    private val outlineVariant get() = color("outlineVariant", expo.modules.playerchrome.stayHairline(ink, isDark))
    private val onPrimary: Int get() = expo.modules.playerchrome.stayContrastInk(primary)
    private val motion get() = appearance["motion"] != "off"
    private val palette get() = StayPalette(background, ink, muted, primary, isDark, motion = motion)
    private fun face(weight: Int) = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
    private fun label(size: Float, weight: Int) = TextView(context).apply {
        textSize = size; includeFontPadding = false; typeface = face(weight)
    }
    private fun chip(action: () -> Unit) = label(14.5f, 600).apply {
        gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(18), 0, dp(18), 0)
        isClickable = true; isFocusable = true; setOnClickListener { action() }
    }
    private fun styleChip(view: TextView, selected: Boolean) {
        view.isSelected = selected
        view.setTextColor(if (selected) onPrimary else ink)
        view.background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(if (selected) primary else palette.fill) }
        view.foreground = expo.modules.playerchrome.stayRipple(primary, dp(24).toFloat(), onDark = if (selected) !isDark else isDark)
    }
    private fun english() = snapshot.optString("language") == "en"
    private fun text(es: String, en: String) = if (english()) en else es
    private fun emit(action: String, value: String = "", id: String = "") { onAction(mapOf("action" to action, "value" to value, "id" to id)) }

    private fun update() {
        setBackgroundColor(background)
        val mode = EqualizerPolicy.mode(snapshot.optString("mode"))
        val attached = snapshot.optBoolean("attached")
        val available = snapshot.optBoolean("available")

        backIcon.ink = ink
        back.background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(palette.fill) }
        back.foreground = expo.modules.playerchrome.stayRipple(primary, dp(24).toFloat(), isDark)
        back.contentDescription = text("Volver a Ajustes", "Back to Settings")
        title.text = text("Ecualizador", "Equalizer"); title.setTextColor(ink)
        status.setTextColor(muted)
        // Only what can't be seen on the page itself is worth a line.
        status.text = if (available) "" else text("Este dispositivo no tiene ecualizador", "This device has no equalizer")
        status.visibility = if (available) View.GONE else View.VISIBLE

        val names = listOf(text("Apagado", "Off"), "StaySound", text("Sistema", "System"))
        if (names != segmentNames) {
            segmentNames = names; modes.removeAllViews()
            segments = StaySegments(context, palette, names, MODES.indexOf(mode)) { emit("mode", MODES[it]) }.also { modes.addView(it, FrameLayout.LayoutParams(-1, -2)) }
        }
        segments?.paint(palette); segments?.select(MODES.indexOf(mode))
        modes.visibility = if (available) View.VISIBLE else View.GONE

        // Off keeps the curve in sight, resting: it says what comes back when it is turned on again.
        val app = mode == "app" && available
        val bands = readBands(snapshot.optJSONArray("bands") ?: JSONArray())
        val drawn = available && mode != "system" && bands.isNotEmpty()
        curve.visibility = if (drawn) View.VISIBLE else View.GONE
        curve.isEnabled = app
        if (motion && curve.isAttachedToWindow) curve.animate().alpha(if (app) 1f else .35f).setDuration(240L).start() else curve.alpha = if (app) 1f else .35f
        if (drawn) {
            curve.accent = primary; curve.ink = ink; curve.muted = muted; curve.dark = isDark; curve.typeface = face(500); curve.motion = motion
            curve.setPadding(dp(8), dp(12), dp(8), dp(8))
            curve.background = GradientDrawable().apply { setColor(palette.fill); cornerRadius = dp(24).toFloat() }
            curve.bands = bands
            curve.contentDescription = text("Curva del ecualizador, ${curve.bands.size} bandas", "Equalizer curve, ${curve.bands.size} bands")
            presetsTitle.text = text("Preajustes", "Presets"); presetsTitle.setTextColor(ink)
            updatePresets(snapshot.optJSONArray("presets") ?: JSONArray(), snapshot.optString("presetId"))
        }
        stayReveal(presetsTitle, app, motion); stayReveal(presetScroll, app, motion)

        systemPanel.visibility = if (mode == "system") View.VISIBLE else View.GONE
        systemPanel.label = text("Abrir el ecualizador del teléfono", "Open the phone's equalizer")
        systemPanel.isEnabled = snapshot.optBoolean("canOpenSystemPanel"); systemPanel.paint(palette)
    }

    private fun readBands(source: JSONArray): List<EqBand> {
        val held = curve.dragging.takeIf { it >= 0 }?.let { curve.bands.getOrNull(it) }
        return (0 until source.length()).mapNotNull { position ->
            val band = source.optJSONObject(position) ?: return@mapNotNull null
            val min = band.optDouble("minLevel", -1500.0).toFloat()
            val max = band.optDouble("maxLevel", 1500.0).toFloat()
            if (min >= max) return@mapNotNull null
            val index = band.optInt("index", position)
            // A snapshot that lands mid-drag is older than the finger; the finger wins.
            if (held != null && held.index == index) return@mapNotNull held
            EqBand(index, band.optDouble("centerHz", 0.0), min, max, EqualizerPolicy.level(band.optDouble("level", 0.0).toFloat(), min, max))
        }
    }

    private fun updatePresets(source: JSONArray, selected: String) {
        val signature = source.toString()
        if (signature != presetSignature) {
            presetSignature = signature
            presets.removeAllViews()
            for (position in 0 until source.length()) {
                val preset = source.optJSONObject(position) ?: continue
                val id = preset.optString("id")
                presets.addView(chip { emit("preset", id) }.apply { text = preset.optString("label", id); tag = id },
                    LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) })
            }
        }
        for (position in 0 until presets.childCount) {
            val chip = presets.getChildAt(position) as TextView
            styleChip(chip, chip.tag == selected)
        }
    }

    private companion object { val MODES = listOf("off", "app", "system") }
}
