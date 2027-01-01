package expo.modules.settingsview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import com.bumptech.glide.Glide
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.playerchrome.AppearanceTween
import expo.modules.playerchrome.StayIconView
import expo.modules.playerchrome.StayOption
import expo.modules.playerchrome.StayPalette
import expo.modules.playerchrome.StaySegments
import expo.modules.playerchrome.StaySheet
import expo.modules.playerchrome.StaySlider
import expo.modules.playerchrome.StaySpinner
import expo.modules.playerchrome.StaySwitch
import expo.modules.playerchrome.stayContrastInk
import expo.modules.playerchrome.stayHairline
import expo.modules.playerchrome.stayIsDark
import expo.modules.playerchrome.stayMono
import expo.modules.playerchrome.stayReadableAccent
import expo.modules.playerchrome.stayReveal
import expo.modules.playerchrome.stayRipple
import expo.modules.playerchrome.staySystemIsDark
import expo.modules.playerchrome.stayText
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings. The page is built once per structure (language, lyric sources…); after that a new
 * snapshot only runs [binders] and a new palette only runs [painters], so a switch slides to its
 * new place and the scroll never jumps.
 */
class SettingsView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val scroll = ScrollView(context)
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val columns = LinearLayout(context)
    private var column = LinearLayout(context)
    private var group = LinearLayout(context)
    private val binders = mutableListOf<() -> Unit>()
    private val painters = mutableListOf<() -> Unit>()
    private var snapshot = JSONObject()
    private var appearance = emptyMap<String, String>()
    private var structure = ""
    private var topInset = 0
    private var bottomInset = 0
    private var wide = false
    private var sheet: StaySheet? = null
    private val colors = listOf(
        "#FFFFFF" to ("Neutro" to "Neutral"),
        "#6750A4" to ("Lavanda" to "Lavender"),
        "#006A6A" to ("Cerceta" to "Teal"),
        "#0061A4" to ("Océano" to "Ocean"),
        "#3D662F" to ("Bosque" to "Forest"),
        "#B3261E" to ("Carmesí" to "Crimson"),
        "#984061" to ("Ciruela" to "Plum"),
        "#625D39" to ("Oliva" to "Olive"),
        "#005AC1" to ("Cobalto" to "Cobalt"),
    )

    init {
        orientation = VERTICAL
        scroll.isVerticalScrollBarEnabled = false; scroll.clipToPadding = false
        scroll.addView(body); addView(scroll, LayoutParams(-1, -1))
        update()
    }
    fun setSnapshot(value: String) { snapshot = runCatching { JSONObject(value) }.getOrDefault(JSONObject()); update() }
    private val appearanceTween = AppearanceTween(this, frameMs = 32) { appearance = it; paint() }
    fun setAppearance(value: Map<String, String>) = appearanceTween.set(value)
    fun setTopInset(value: Double) { topInset = dp(value.toInt()); pad() }
    fun setBottomInset(value: Double) { bottomInset = dp(value.toInt()); pad() }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val next = w / resources.displayMetrics.density >= 600f
        if (next != wide) { wide = next; post { structure = ""; update() } }
    }
    override fun onDetachedFromWindow() { sheet?.dispose(); sheet = null; appearanceTween.finish(); super.onDetachedFromWindow() }

    // ---- Colour ---------------------------------------------------------------------------------

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun color(key: String, fallback: Int): Int = runCatching {
        val raw = appearance[key]
        if (raw.isNullOrBlank()) fallback else Color.parseColor(raw)
    }.getOrDefault(fallback)
    private val background get() = color("background", if (staySystemIsDark(context)) Color.rgb(20, 18, 24) else Color.WHITE)
    private val isDark get() = stayIsDark(appearance, background)
    private val ink get() = color("onSurface", if (isDark) Color.rgb(240, 236, 245) else Color.rgb(11, 11, 12))
    private val muted get() = color("onSurfaceVariant", if (isDark) Color.rgb(190, 185, 198) else Color.rgb(94, 94, 100))
    private val surface get() = color("surface", if (isDark) Color.rgb(37, 34, 42) else Color.WHITE)
    private val card get() = if (isDark) surface else color("surfaceVariant", Color.rgb(242, 242, 243))
    private val primary get() = color("primary", if (isDark) Color.rgb(185, 195, 255) else Color.rgb(17, 17, 19))
    private val motion get() = appearance["motion"] != "off"
    private fun palette(on: Int) = StayPalette(on, ink, muted, primary, isDark, color("error", if (isDark) Color.rgb(255, 180, 171) else Color.rgb(198, 40, 40)), motion)

    private fun bind(run: () -> Unit) { binders += run; run() }
    private fun tint(run: () -> Unit) { painters += run; run() }
    private fun paint() { setBackgroundColor(background); painters.forEach { it() } }
    private fun pad() { body.setPadding(dp(20), topInset + dp(20), dp(20), bottomInset + dp(28)) }

    // ---- Parts ----------------------------------------------------------------------------------

    private fun emit(action: String, value: String = "", id: String = "") { onAction(mapOf("action" to action, "value" to value, "id" to id)) }
    private val english get() = snapshot.optString("language") == "en"
    private fun label(es: String, en: String) = if (english) en else es
    private val busy get() = snapshot.optBoolean("busy")

    private fun text(value: String, size: Float, weight: Int = 500, color: () -> Int = { ink }) =
        context.stayText(value, size, weight).also { view -> tint { view.setTextColor(color()) } }

    private fun section(title: String) {
        column.addView(text(title, 13.5f, 600) { muted }.apply {
            ViewCompat.setAccessibilityHeading(this, true); setPadding(dp(4), dp(28), 0, dp(10))
        })
        group = LinearLayout(context).apply { orientation = VERTICAL; clipToOutline = true }
        val target = group
        tint { target.background = GradientDrawable().apply { setColor(card); cornerRadius = dp(22).toFloat() } }
        column.addView(target, LayoutParams(-1, -2))
    }
    /** What a group means for your privacy, under the group. Not for describing controls. */
    private fun footnote(value: String) = column.addView(text(value, 12.5f, 400) { muted }.apply { setLineSpacing(0f, 1.25f); setPadding(dp(4), dp(10), dp(4), 0) })

    private fun divide(into: LinearLayout = group) {
        if (into.childCount == 0) return
        val line = View(context); tint { line.setBackgroundColor(stayHairline(ink, isDark)) }
        into.addView(line, LayoutParams(-1, dp(1).coerceAtLeast(1)).apply { leftMargin = dp(18) })
    }
    private open class Row(context: Context) : LinearLayout(context) {
        var role = "android.widget.Button"
        var checked: (() -> Boolean)? = null
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info); info.className = role
            checked?.let { info.isCheckable = true; info.isChecked = it() }
        }
    }
    private fun line(click: (() -> Unit)?): Row {
        divide()
        val row = Row(context).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56); setPadding(dp(18), dp(8), dp(18), dp(8))
            if (click != null) { isClickable = true; isFocusable = true; setOnClickListener { click() } }
        }
        if (click != null) tint { row.foreground = stayRipple(stayReadableAccent(primary, card, isDark), 0f, isDark) }
        group.addView(row, LayoutParams(-1, -2))
        return row
    }
    private fun enable(row: View, enabled: Boolean) { row.isEnabled = enabled; row.animate().cancel(); row.alpha = if (enabled) 1f else .45f }

    /** A name, its current value and where it leads. */
    private fun row(title: String, value: () -> String = { "" }, enabled: () -> Boolean = { true }, working: () -> Boolean = { false }, opens: Boolean = true, click: () -> Unit) {
        val row = line(click)
        val name = text(title, 16f); val detail = text("", 15f, 400) { muted }.apply { gravity = Gravity.END; maxLines = 2 }
        row.addView(name, LayoutParams(-2, -2))
        row.addView(detail, LayoutParams(0, -2, 1f).apply { marginStart = dp(16) })
        val spinner = StaySpinner(context); tint { spinner.ink = muted }
        row.addView(spinner, LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
        if (opens) {
            val arrow = StayIconView(context, "forward").apply { motion.enabled = this@SettingsView.motion }
            tint { arrow.ink = ColorUtils.setAlphaComponent(muted, 150) }
            row.addView(arrow, LayoutParams(dp(16), dp(16)).apply { marginStart = dp(8) })
        }
        bind {
            val next = value()
            if (detail.text.toString() != next) detail.text = next
            spinner.visibility = if (working()) View.VISIBLE else View.GONE
            enable(row, enabled()); row.contentDescription = if (next.isBlank()) title else "$title, $next"
        }
    }
    private fun toggle(title: String, action: String, id: String = "", enabled: () -> Boolean = { true }, value: () -> Boolean) {
        lateinit var control: StaySwitch
        val row = line { val next = !control.checked; control.set(next); performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); emit(action, next.toString(), id) }
        row.role = "android.widget.Switch"; row.contentDescription = title
        control = StaySwitch(context, palette(card), value()); tint { control.paint(palette(card)) }
        row.checked = { control.checked }
        row.addView(text(title, 16f), LayoutParams(0, -2, 1f).apply { marginEnd = dp(16) })
        row.addView(control, LayoutParams(-2, -2))
        // The app has the last word (a denied permission leaves it off), so the switch follows the snapshot back.
        bind { control.set(value()); enable(row, enabled()) }
    }

    private fun choose(title: String, options: List<Triple<String, String, String>>, selected: String, action: String, icons: Map<String, String> = emptyMap()) =
        open(StaySheet.choose(context, palette(surface), title, options.map { (value, name, detail) ->
            StayOption(name, detail, icon = icons[value].orEmpty(), selected = value == selected) { if (value != selected) emit(action, value) }
        }, label("Cerrar", "Close")))
    private fun open(next: StaySheet) { sheet?.takeIf { it.isShowing }?.dispose(); sheet = next }

    // ---- Profile --------------------------------------------------------------------------------

    private fun profile() {
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val avatar = FrameLayout(context).apply { isFocusable = true; clipToOutline = true; contentDescription = label("Cambiar foto de perfil", "Change profile photo"); setOnClickListener { emit("avatar") } }
        val initial = text("", 26f, 700).apply { gravity = Gravity.CENTER }
        val photo = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        avatar.addView(initial, FrameLayout.LayoutParams(-1, -1)); avatar.addView(photo, FrameLayout.LayoutParams(-1, -1))
        tint {
            avatar.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ColorUtils.blendARGB(card, ink, .1f)) }
            avatar.foreground = stayRipple(primary, dp(32).toFloat(), isDark)
        }
        row.addView(avatar, LayoutParams(dp(64), dp(64)))
        val name = Row(context).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56); setPadding(dp(12), 0, dp(12), 0); isFocusable = true
            setOnClickListener {
                open(StaySheet.prompt(context, palette(surface), label("Tu nombre", "Your name"), "", snapshot.optString("userName"), label("Guardar", "Save"), label("Cerrar", "Close")) { emit("name", it) })
            }
        }
        tint { name.background = stayRipple(primary, dp(18).toFloat(), isDark) }
        val title = text("", 22f, 700).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; letterSpacing = -.015f }
        name.addView(title, LayoutParams(0, -2, 1f))
        val pen = StayIconView(context, "edit").apply { motion.enabled = this@SettingsView.motion }; tint { pen.ink = muted }
        name.addView(pen, LayoutParams(dp(20), dp(20)))
        row.addView(name, LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        body.addView(row, LayoutParams(-1, -2).apply { topMargin = dp(20) })
        var shown: String? = null
        bind {
            val user = snapshot.optString("userName").ifBlank { label("Tu nombre", "Your name") }
            title.text = user; name.contentDescription = "${label("Editar nombre", "Edit name")}, $user"
            initial.text = user.trim().take(1).uppercase()
            val uri = snapshot.optString("avatar")
            if (uri != shown) {
                shown = uri; photo.visibility = if (uri.isBlank()) View.GONE else View.VISIBLE
                if (uri.isBlank()) Glide.with(context.applicationContext).clear(photo)
                else Glide.with(context.applicationContext).load(uri).override(dp(64)).circleCrop().into(photo)
            }
        }
    }

    // ---- Accent ---------------------------------------------------------------------------------

    private inner class Swatch(val hex: String?, name: String) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val wheel = SweepGradient(0f, 0f, intArrayOf(0xffe5484d.toInt(), 0xfff2b84b.toInt(), 0xff4cae6a.toInt(), 0xff3c7de0.toInt(), 0xff9a5ad6.toInt(), 0xffe5484d.toInt()), null)
        /** The custom disc takes the colour you typed. */
        var custom: Int? = null
        init { isFocusable = true; isClickable = true; contentDescription = name }
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f; val d = resources.displayMetrics.density
            val fill = hex?.let { Color.parseColor(it) } ?: custom
            paint.style = Paint.Style.FILL; paint.shader = null
            val r = d * if (isSelected) 13f else 16f
            if (fill == null) { canvas.save(); canvas.translate(cx, cy); paint.color = Color.WHITE; paint.shader = wheel; canvas.drawCircle(0f, 0f, r, paint); paint.shader = null; canvas.restore() }
            else {
                paint.color = fill; canvas.drawCircle(cx, cy, r, paint)
                paint.style = Paint.Style.STROKE; paint.strokeWidth = d; paint.color = stayHairline(ink, isDark); canvas.drawCircle(cx, cy, r, paint)
            }
            if (isSelected) { paint.style = Paint.Style.STROKE; paint.strokeWidth = d * 2f; paint.color = ink; canvas.drawCircle(cx, cy, d * 17f, paint) }
            else if (fill != null) { paint.style = Paint.Style.FILL; paint.color = ColorUtils.setAlphaComponent(stayContrastInk(fill), 90); canvas.drawCircle(cx, cy, d * 2.4f, paint) }
        }
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info); info.className = "android.widget.RadioButton"; info.isCheckable = true; info.isChecked = isSelected
        }
    }
    private fun accent() {
        val box = LinearLayout(context).apply { orientation = VERTICAL }
        divide(box.also { it.addView(View(context), LayoutParams(0, 0)) })
        val head = LinearLayout(context).apply { setPadding(dp(18), dp(14), dp(18), 0) }
        val value = text("", 15f, 400) { muted }
        head.addView(text(label("Color de acento", "Accent color"), 16f), LayoutParams(0, -2, 1f)); head.addView(value)
        box.addView(head)
        val strip = LinearLayout(context).apply { setPadding(dp(11), dp(6), dp(11), dp(8)) }
        val swatches = colors.map { (hex, names) -> Swatch(hex, label(names.first, names.second)).apply { setOnClickListener { emit("accentColor", hex) } } } +
            Swatch(null, label("Otro color", "Other color")).apply { setOnClickListener { customAccent() } }
        swatches.forEach { strip.addView(it, LayoutParams(dp(46), dp(48))) }
        box.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(strip) })
        group.addView(box, LayoutParams(-1, -2))
        box.visibility = if (snapshot.optBoolean("dynamicColors")) View.GONE else View.VISIBLE
        fun refresh() {
            val current = snapshot.optString("accentColor").uppercase().ifBlank { "#FFFFFF" }
            val known = colors.firstOrNull { it.first == current }
            value.text = known?.let { label(it.second.first, it.second.second) } ?: current
            swatches.forEach { swatch ->
                swatch.isSelected = if (swatch.hex == null) known == null else swatch.hex == current
                if (swatch.hex == null) swatch.custom = if (known == null) runCatching { Color.parseColor(current) }.getOrNull() else null
                swatch.invalidate()
            }
        }
        tint(::refresh)
        bind { refresh(); stayReveal(box, !snapshot.optBoolean("dynamicColors"), motion) }
    }
    private fun customAccent() = open(StaySheet.prompt(context, palette(surface), label("Otro color", "Other color"), "HEX", snapshot.optString("accentColor"),
        label("Guardar", "Save"), label("Cerrar", "Close"),
        check = { if (SettingsPolicy.color(it) == null) label("Escribe seis dígitos, como #6750A4", "Type six digits, such as #6750A4") else "" }) {
        SettingsPolicy.color(it)?.let { hex -> emit("accentColor", hex) }
    })

    private fun soulseek() {
        val next = StaySheet(context, palette(surface), label("Cerrar", "Close"))
        next.page("Soulseek") {
            val user = field(label("Usuario", "Username"), snapshot.optString("soulseekUser"))
            user.input.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            val secret = field(label("Contraseña", "Password"), secret = true)
            fun submit() {
                if (user.text.isBlank()) user.error = label("Escribe tu usuario", "Type your username")
                if (secret.text.isBlank()) secret.error = label("Escribe tu contraseña", "Type your password")
                if (user.error.isEmpty() && secret.error.isEmpty()) { val name = user.text.trim(); val key = secret.text; finish { emit("soulseek", name, key) } }
            }
            secret.onDone(::submit)
            buttons(button(label("Guardar", "Save")) { submit() })
            focus(if (user.text.isBlank()) user else secret)
        }
        next.show(); open(next)
    }

    // ---- Page -----------------------------------------------------------------------------------

    private fun update() {
        val sources = snapshot.optJSONArray("lyricsSources") ?: JSONArray()
        val key = listOf(snapshot.optString("language"), snapshot.optBoolean("nearbyAvailable"), wide,
            (0 until sources.length()).joinToString { sources.optJSONObject(it)?.optString("id").orEmpty() }).joinToString("|")
        if (key != structure) { structure = key; build(sources) } else binders.forEach { it() }
    }
    private fun build(sources: JSONArray) {
        val offset = scroll.scrollY
        binders.clear(); painters.clear(); body.removeAllViews(); columns.removeAllViews()
        pad(); setBackgroundColor(background)
        body.addView(text(label("Ajustes", "Settings"), 34f, 700).apply { letterSpacing = -.035f; ViewCompat.setAccessibilityHeading(this, true) })
        profile()
        // Unfolded, the groups sit in two columns instead of stretching every row across the screen.
        columns.orientation = if (wide) HORIZONTAL else VERTICAL
        body.addView(columns, LayoutParams(-1, -2))
        fun startColumn(last: Boolean) {
            column = LinearLayout(context).apply { orientation = VERTICAL }
            columns.addView(column, if (wide) LayoutParams(0, -2, 1f).apply { if (last) marginStart = dp(20) } else LayoutParams(-1, -2))
        }
        startColumn(false)
        look(); playback(); lyrics(sources)
        startColumn(true)
        library(); downloads(); about()
        scroll.post { scroll.scrollTo(0, offset) }
    }
    private fun look() {
        section(label("Apariencia", "Appearance"))
        val modes = listOf("system", "light", "dark")
        val holder = line(null).apply { orientation = VERTICAL; gravity = Gravity.START; setPadding(dp(18), dp(16), dp(18), dp(18)) }
        holder.addView(text(label("Tema", "Theme"), 16f))
        val picker = StaySegments(context, palette(card), listOf(label("Sistema", "System"), label("Claro", "Light"), label("Oscuro", "Dark")),
            modes.indexOf(SettingsPolicy.themeMode(snapshot.optString("mode")))) { emit("mode", modes[it]) }
        tint { picker.paint(palette(card)) }; bind { picker.select(modes.indexOf(SettingsPolicy.themeMode(snapshot.optString("mode")))) }
        holder.addView(picker, LayoutParams(-1, -2).apply { topMargin = dp(12) })
        toggle(label("Colores de la portada", "Colors from the cover"), "dynamicColors") { snapshot.optBoolean("dynamicColors") }
        accent()
        toggle(label("Modo ligero", "Lightweight mode"), "lightweightMode") { snapshot.optBoolean("lightweightMode") }
        row(label("Idioma", "Language"), { if (english) "English" else "Español" }) {
            choose(label("Idioma", "Language"), listOf(Triple("es", "Español", ""), Triple("en", "English", "")), SettingsPolicy.language(snapshot.optString("language")), "language")
        }
    }
    private fun playback() {
        section(label("Reproductor", "Player"))
        // Same names and icons as the player's own options card.
        val scenes = listOf(
            Triple("aurora", label("Psicodelia", "Psychedelia"), ""), Triple("columns", label("Escenario", "Stage"), ""), Triple("caustics", "Waveform", ""),
            Triple("refractionVeil", label("Refracción", "Refraction"), ""), Triple("waveformArc", label("Arco de onda", "Waveform arc"), ""))
        row(label("Espectro", "Spectrum"), { scenes.firstOrNull { it.first == snapshot.optString("spectrumTheme") }?.second.orEmpty() }) {
            choose(label("Espectro", "Spectrum"), scenes, snapshot.optString("spectrumTheme"), "spectrumTheme",
                mapOf("aurora" to "aurora", "columns" to "columns", "caustics" to "caustics", "refractionVeil" to "refraction", "waveformArc" to "equalizer"))
        }
        val holder = line(null).apply { orientation = VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(6)) }
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val delay = context.stayMono("", 14f); tint { delay.setTextColor(muted) }
        head.addView(text(label("Retraso del espectro", "Spectrum delay"), 16f), LayoutParams(0, -2, 1f)); head.addView(delay)
        holder.addView(head, LayoutParams(-1, -2))
        val slider = StaySlider(context, palette(card), 650, 10, SettingsPolicy.spectrumDelay(snapshot.optInt("spectrumDelayMs").toString()),
            { "${label("Retraso del espectro", "Spectrum delay")}, $it ms" }) { value, done -> delay.text = "$value ms"; if (done) emit("spectrumDelay", value.toString()) }
        tint { slider.paint(palette(card)) }
        bind { slider.set(SettingsPolicy.spectrumDelay(snapshot.optInt("spectrumDelayMs").toString())); delay.text = "${slider.value} ms" }
        holder.addView(slider, LayoutParams(-1, -2).apply { marginStart = -dp(2); marginEnd = -dp(2) })
        row(label("Ecualizador", "Equalizer"), { snapshot.optString("equalizerSummary") }) { emit("equalizer") }
    }
    private fun lyrics(sources: JSONArray) {
        section(label("Letras", "Lyrics"))
        fun all() = (snapshot.optJSONArray("lyricsSources") ?: JSONArray()).let { list -> (0 until list.length()).mapNotNull { list.optJSONObject(it) } }
        for (i in 0 until sources.length()) {
            val source = sources.optJSONObject(i) ?: continue
            val id = source.optString("id")
            fun on() = all().any { it.optString("id") == id && it.optBoolean("enabled") }
            // The last source stays on: with none there would be no lyrics at all.
            toggle(source.optString("label"), "lyricsSource", id, { !on() || all().count { it.optBoolean("enabled") } > 1 }, ::on)
        }
        fun fonts() = (snapshot.optJSONArray("lyricsFonts") ?: JSONArray()).let { list -> (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { Triple(it.optString("id"), it.optString("label"), "") } }
        row(label("Tipografía", "Font"), { fonts().firstOrNull { it.first == snapshot.optString("lyricsFont") }?.second.orEmpty() }) {
            choose(label("Tipografía", "Font"), fonts(), snapshot.optString("lyricsFont"), "lyricsFont")
        }
    }
    private fun library() {
        section(label("Biblioteca", "Library"))
        fun folders(): List<Triple<String, String, String>> {
            val known = listOf(Triple("/storage/emulated/0/Download/", label("Descargas", "Downloads"), ""), Triple("/storage/emulated/0/Music/", label("Música", "Music"), ""), Triple("", label("Todas las carpetas", "All folders"), ""))
            val current = snapshot.optString("scanFolder")
            return if (known.any { it.first == current }) known else known + Triple(current, snapshot.optString("scanFolderName"), "")
        }
        row(label("Carpeta de música", "Music folder"), { folders().first { it.first == snapshot.optString("scanFolder") }.second }, { !busy }) {
            val current = snapshot.optString("scanFolder")
            // "pick" opens the system folder picker from JS; choosing a folder also rescans it.
            open(StaySheet.choose(context, palette(surface), label("Carpeta de música", "Music folder"),
                folders().map { (path, name, _) -> StayOption(name, selected = path == current) { emit("scanFolder", path) } } +
                    StayOption(label("Elegir otra…", "Choose another…")) { emit("scanFolder", "pick") }, label("Cerrar", "Close")))
        }
        val count = { snapshot.optInt("trackCount").let { if (it == 1) label("1 canción", "1 song") else label("$it canciones", "$it songs") } }
        row(label("Escanear", "Scan"), count, { !busy }, { busy && snapshot.optString("artworkStatus").isEmpty() }, opens = false) { emit("scan") }
        // Shows how many songs are missing something; the search can take minutes, so its progress takes the value's place.
        row(label("Completar datos", "Fill in details"), { snapshot.optInt("missingMetadataCount").let { if (it == 0) "" else "$it" } }, { !busy }, opens = false) { emit("repair") }
        row(label("Buscar portadas", "Find covers"), { snapshot.optString("artworkStatus") }, { !busy || snapshot.optString("artworkStatus").isNotEmpty() },
            { snapshot.optString("artworkStatus").isNotEmpty() }, opens = false) { if (!busy) emit("hydrate") }
        if (snapshot.optBoolean("nearbyAvailable")) {
            toggle(label("Recibir de cerca", "Receive nearby"), "nearbyReceive") { snapshot.optBoolean("nearbyReceive") }
            footnote(label("Con la app abierta, teléfonos cercanos y computadoras en tu Wi‑Fi pueden ofrecerte canciones.", "While the app is open, nearby phones and computers on your Wi‑Fi can offer you songs."))
        }
    }
    private fun downloads() {
        section(label("Descargas", "Downloads"))
        val qualities = listOf(Triple("HI_RES_LOSSLESS", "Hi-Res", "FLAC · 24 bits"), Triple("LOSSLESS", "Lossless", "FLAC · 16 bits"),
            Triple("MP3", "MP3", "320 kbps"), Triple("HIGH", label("Alta", "High"), "AAC · 320 kbps"), Triple("LOW", label("Básica", "Basic"), "AAC · 96 kbps"))
        row(label("Calidad", "Quality"), { qualities.first { it.first == SettingsPolicy.quality(snapshot.optString("quality")) }.second }) {
            choose(label("Calidad", "Quality"), qualities, SettingsPolicy.quality(snapshot.optString("quality")), "quality")
        }
        fun mirrors(): List<Triple<String, String, String>> = listOf(Triple("auto", label("Automático", "Automatic"), "")) + (snapshot.optJSONArray("mirrors") ?: JSONArray()).let { list ->
            (0 until list.length()).mapNotNull { list.optJSONObject(it) }.filter { it.optString("url").isNotBlank() }.map { Triple(it.optString("url"), it.optString("label"), "") }
        }
        fun mirror() = SettingsPolicy.mirror(snapshot.optString("mirror"), mirrors().map { it.first })
        row(label("Servidor de TIDAL", "TIDAL server"), { mirrors().first { it.first == mirror() }.second }) { choose(label("Servidor de TIDAL", "TIDAL server"), mirrors(), mirror(), "mirror") }
        row("Soulseek", { snapshot.optString("soulseekUser").ifBlank { label("Sin cuenta", "No account") } }) { soulseek() }
    }
    private fun about() {
        section("StaySound")
        fun update() = snapshot.optJSONObject("update") ?: JSONObject()
        fun state() = update().let { SettingsPolicy.updateState(it.optBoolean("enabled"), it.optBoolean("otaReady"), it.optString("binaryVersion"), it.optString("status"), it.optString("error")) }
        row(label("Actualización", "Update"), {
            when (state()) {
                "release-only" -> label("Solo en la versión final", "Release build only")
                "ota-ready" -> label("Lista, toca para reiniciar", "Ready, tap to restart")
                "binary-ready" -> label("Versión ${update().optString("binaryVersion")}", "Version ${update().optString("binaryVersion")}")
                "checking" -> label("Buscando…", "Checking…")
                "downloading" -> label("Descargando…", "Downloading…")
                "installing" -> label("Instalando…", "Installing…")
                "awaiting-install-permission" -> label("Falta tu permiso para instalar", "Needs permission to install")
                "error" -> update().optString("error")
                else -> update().optString("installedVersion")
            }
        }, { state() !in listOf("release-only", "checking", "downloading", "installing") }, { state() in listOf("checking", "downloading", "installing") }, opens = false) { emit("update") }
        row("GitHub") { emit("github") }
    }
}
