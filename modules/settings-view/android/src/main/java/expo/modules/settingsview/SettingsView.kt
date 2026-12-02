package expo.modules.settingsview

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import org.json.JSONArray
import org.json.JSONObject

class SettingsView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val ui = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val scroll = ScrollView(ui)
    private val body = LinearLayout(ui)
    private var snapshot = JSONObject()
    private var appearance = emptyMap<String, String>()
    private var topInset = 0
    private var bottomInset = 0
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
        body.orientation = VERTICAL
        scroll.isFillViewport = true
        scroll.addView(body)
        addView(scroll, LayoutParams(-1, -1))
        render()
    }
    fun setSnapshot(value: String) { snapshot = runCatching { JSONObject(value) }.getOrDefault(JSONObject()); render() }
    // render() rebuilds the page, so the palette eases at ~15 fps rather than every frame.
    private val appearanceTween = expo.modules.playerchrome.AppearanceTween(this, frameMs = 64) { appearance = it; render() }
    fun setAppearance(value: Map<String, String>) = appearanceTween.set(value)
    fun setTopInset(value: Double) { topInset = dp(value.toInt()); render() }
    fun setBottomInset(value: Double) { bottomInset = dp(value.toInt()); render() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun color(key: String, fallback: Int): Int = runCatching {
        val raw = appearance[key]
        if (raw.isNullOrBlank()) fallback else Color.parseColor(raw)
    }.getOrDefault(fallback)
    private val background get() = color("background", if (expo.modules.playerchrome.staySystemIsDark(context)) Color.rgb(20, 18, 24) else Color.WHITE)
    private val isDark get() = expo.modules.playerchrome.stayIsDark(appearance, background)
    private val themed get() = expo.modules.playerchrome.stayThemeContext(context, isDark)
    private val primary get() = expo.modules.playerchrome.stayReadableAccent(color("primary", if (isDark) Color.rgb(185, 195, 255) else Color.rgb(17, 17, 19)), background, isDark)
    private val onPrimary get() = expo.modules.playerchrome.stayContrastInk(primary)
    private val ink get() = color("onSurface", if (isDark) Color.rgb(240, 236, 245) else Color.rgb(11, 11, 12))
    private val muted get() = color("onSurfaceVariant", if (isDark) Color.rgb(190, 185, 198) else Color.rgb(94, 94, 100))
    private val surface get() = color("surface", if (isDark) Color.rgb(37, 34, 42) else Color.WHITE)
    private val surfaceVariant get() = color("surfaceVariant", if (isDark) Color.rgb(48, 45, 56) else Color.rgb(242, 242, 243))
    private val outline get() = color("outline", if (isDark) Color.rgb(94, 90, 105) else Color.rgb(199, 199, 204))
    private val outlineVariant get() = color("outlineVariant", expo.modules.playerchrome.stayHairline(ink, isDark))
    private val cardFill get() = if (isDark) surface else surfaceVariant
    private fun text(value: String, size: Float, bold: Boolean = false) = TextView(themed).apply {
        text = value; textSize = size; setTextColor(ink)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        includeFontPadding = false
    }
    private fun shape(fill: Int, radius: Int = 20, stroke: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (stroke != Color.TRANSPARENT) setStroke(dp(1).coerceAtLeast(1), stroke)
    }
    private fun emit(action: String, value: String = "", id: String = "") { onAction(mapOf("action" to action, "value" to value, "id" to id)) }
    private fun isEnglish() = snapshot.optString("language") == "en"
    private fun label(es: String, en: String) = if (isEnglish()) en else es
    private fun section(title: String) {
        body.addView(text(title, 13f, true).apply {
            setTextColor(if (isDark) primary else muted)
            letterSpacing = 0.04f
            setPadding(dp(4), dp(24), 0, dp(10))
        })
    }
    private fun row(title: String, detail: String = "", enabled: Boolean = true, swatchHex: String? = null, action: () -> Unit) {
        val ctx = themed
        val holder = LinearLayout(ctx).apply {
            orientation = HORIZONTAL; minimumHeight = dp(62); gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = shape(cardFill, 18, if (isDark) Color.TRANSPARENT else outlineVariant)
            foreground = expo.modules.playerchrome.stayRipple(primary, dp(18).toFloat(), isDark)
            isEnabled = enabled; alpha = if (enabled) 1f else .5f
            isClickable = enabled; isFocusable = enabled; contentDescription = "$title. $detail"
            setOnClickListener { action() }
        }
        val copy = LinearLayout(ctx).apply { orientation = VERTICAL }
        copy.addView(text(title, 16f, true))
        if (detail.isNotBlank()) copy.addView(text(detail, 13f).apply { setTextColor(muted); setPadding(0, dp(3), 0, 0) })
        holder.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        if (!swatchHex.isNullOrBlank()) {
            val dotColor = runCatching { Color.parseColor(swatchHex) }.getOrDefault(primary)
            holder.addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(dotColor)
                    setStroke(dp(1).coerceAtLeast(1), outline)
                }
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(12) })
        }
        body.addView(holder, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }
    private fun toggle(title: String, detail: String, checked: Boolean, action: String, id: String = "", enabled: Boolean = true) {
        val ctx = themed
        val holder = LinearLayout(ctx).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(10))
            background = shape(cardFill, 18, if (isDark) Color.TRANSPARENT else outlineVariant)
        }
        val caption = LinearLayout(ctx).apply { orientation = VERTICAL }
        caption.addView(text(title, 16f, true))
        caption.addView(text(detail, 13f).apply { setTextColor(muted); setPadding(0, dp(2), 0, 0) })
        holder.addView(caption, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val uncheckedTrack = if (isDark) androidx.core.graphics.ColorUtils.blendARGB(surface, ink, 0.14f)
            else androidx.core.graphics.ColorUtils.blendARGB(surfaceVariant, ink, 0.10f)
        val uncheckedThumb = if (isDark) muted else androidx.core.graphics.ColorUtils.blendARGB(muted, ink, 0.25f)
        holder.addView(MaterialSwitch(ctx).apply {
            isChecked = checked; isEnabled = enabled; contentDescription = title; minimumHeight = dp(48)
            thumbTintList = ColorStateList(states, intArrayOf(onPrimary, uncheckedThumb))
            trackTintList = ColorStateList(states, intArrayOf(primary, uncheckedTrack))
            trackDecorationTintList = ColorStateList(states, intArrayOf(Color.TRANSPARENT, outline))
            setOnCheckedChangeListener { _, value -> emit(action, value.toString(), id) }
        })
        body.addView(holder, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }
    private fun choose(title: String, names: List<String>, values: List<String>, selected: String, action: String) {
        MaterialAlertDialogBuilder(themed).setTitle(title).setSingleChoiceItems(names.toTypedArray(), values.indexOf(selected)) { dialog, which ->
            emit(action, values[which]); dialog.dismiss()
        }.setNegativeButton(label("Cancelar", "Cancel"), null).show()
    }
    private fun edit(title: String, hint: String, initial: String, action: String) {
        val ctx = themed
        val input = EditText(ctx).apply { setText(initial); this.hint = hint; setSingleLine(true); setPadding(dp(24), dp(16), dp(24), dp(16)) }
        MaterialAlertDialogBuilder(ctx).setTitle(title).setView(input)
            .setPositiveButton(label("Guardar", "Save")) { _, _ ->
                val value = input.text.toString()
                when (action) {
                    "accentColor" -> {
                        val normalized = SettingsPolicy.color(value)
                        if (normalized != null) emit(action, normalized)
                        else MaterialAlertDialogBuilder(ctx).setMessage(label("Introduce un color HEX válido, por ejemplo #6750A4.", "Enter a valid HEX color, such as #6750A4.")).setPositiveButton("OK", null).show()
                    }
                    "spectrumDelay" -> emit(action, SettingsPolicy.spectrumDelay(value).toString())
                    else -> emit(action, value)
                }
            }
            .setNegativeButton(label("Cancelar", "Cancel"), null).show()
    }
    private fun soulseekDialog() {
        val ctx = themed
        val box = LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        val username = EditText(ctx).apply { hint = label("Usuario", "Username"); setSingleLine(true); setText(snapshot.optString("soulseekUser")) }
        val password = EditText(ctx).apply { hint = label("Contraseña", "Password"); inputType = 129; setSingleLine(true) }
        box.addView(username); box.addView(password)
        MaterialAlertDialogBuilder(ctx).setTitle("Soulseek").setView(box)
            .setPositiveButton(label("Guardar", "Save")) { _, _ ->
                onAction(mapOf("action" to "soulseek", "value" to username.text.toString(), "id" to password.text.toString()))
            }.setNegativeButton(label("Cancelar", "Cancel"), null).show()
    }
    private fun showAccentPicker() {
        val ctx = themed
        val list = LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(8)) }
        var alert: androidx.appcompat.app.AlertDialog? = null
        val selectedHex = snapshot.optString("accentColor").uppercase()
        fun addOption(swatch: Int?, name: String, subtitle: String, selected: Boolean, onTap: () -> Unit) {
            val item = LinearLayout(ctx).apply {
                orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = shape(if (selected) androidx.core.graphics.ColorUtils.setAlphaComponent(primary, if (isDark) 36 else 22) else Color.TRANSPARENT, 14)
                foreground = expo.modules.playerchrome.stayRipple(primary, dp(14).toFloat(), isDark)
                isClickable = true; isFocusable = true
                setOnClickListener { alert?.dismiss(); onTap() }
            }
            if (swatch != null) {
                item.addView(View(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL; setColor(swatch)
                        setStroke(dp(1).coerceAtLeast(1), outline)
                    }
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) })
            }
            val copy = LinearLayout(ctx).apply { orientation = VERTICAL }
            copy.addView(text(name, 15f, selected))
            if (subtitle.isNotBlank()) copy.addView(text(subtitle, 12f).apply { setTextColor(muted) })
            item.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            list.addView(item)
        }
        colors.forEach { (hex, names) ->
            val swatch = runCatching { Color.parseColor(hex) }.getOrDefault(primary)
            val title = label(names.first, names.second)
            val sub = if (hex == "#FFFFFF") label("Tinta y blanco", "Ink & white") else hex
            addOption(swatch, title, sub, selectedHex == hex) { emit("accentColor", hex) }
        }
        addOption(null, label("Color HEX personalizado…", "Custom HEX color…"), selectedHex, false) {
            edit(label("Color HEX", "HEX color"), "#6750A4", snapshot.optString("accentColor"), "accentColor")
        }
        alert = MaterialAlertDialogBuilder(ctx)
            .setTitle(label("Color de acento", "Accent color"))
            .setView(ScrollView(ctx).apply { addView(list) })
            .setNegativeButton(label("Cancelar", "Cancel"), null)
            .show()
    }
    private fun render() {
        val previousScrollY = scroll.scrollY
        body.removeAllViews()
        body.setPadding(dp(18), topInset + dp(16), dp(18), bottomInset + dp(28))
        setBackgroundColor(background)
        body.addView(text(label("Ajustes", "Settings"), 32f, true).apply { setPadding(0, 0, 0, dp(8)) })
        row(snapshot.optString("userName", label("Tu perfil", "Your profile")), label("Editar nombre", "Edit name")) {
            edit(label("Nombre", "Name"), label("Tu nombre", "Your name"), snapshot.optString("userName"), "name")
        }
        row(label("Foto de perfil", "Profile photo"), label("Elegir de la galería", "Choose from gallery")) { emit("avatar") }

        section(label("Idioma", "Language"))
        row(label("Idioma de la app", "App language"), if (isEnglish()) "English" else "Español") {
            choose(label("Idioma", "Language"), listOf("Español", "English"), listOf("es", "en"), SettingsPolicy.language(snapshot.optString("language")), "language")
        }
        section(label("Personalización", "Appearance"))
        val modeValue = SettingsPolicy.themeMode(snapshot.optString("mode"))
        val modeLabel = when (modeValue) {
            "light" -> label("Claro", "Light")
            "dark" -> label("Oscuro", "Dark")
            else -> label("Sistema", "System")
        }
        row(label("Tema", "Theme"), modeLabel) {
            choose(label("Tema", "Theme"), listOf(label("Sistema", "System"), label("Claro", "Light"), label("Oscuro", "Dark")), listOf("system", "light", "dark"), modeValue, "mode")
        }
        toggle(label("Color dinámico", "Dynamic color"), label("Colores basados en tu música", "Colors based on your music"), snapshot.optBoolean("dynamicColors"), "dynamicColors")
        toggle(label("Modo ligero", "Lightweight mode"), label("Optimiza para dispositivos lentos", "Optimizes for slower devices"), snapshot.optBoolean("lightweightMode"), "lightweightMode")
        row(label("Visualización de audio", "Audio visualization"), snapshot.optString("spectrumTheme")) {
            val themes = listOf("columns", "aurora", "caustics", "waveformArc", "refractionVeil")
            val titles = listOf(label("Columnas", "Columns"), "Aurora", label("Cáusticas", "Caustics"), label("Arco de onda", "Waveform arc"), label("Refracción", "Refraction"))
            choose(label("Visualización de audio", "Audio visualization"), titles, themes, snapshot.optString("spectrumTheme"), "spectrumTheme")
        }
        row(label("Sincronización del espectro", "Spectrum sync"), "${snapshot.optInt("spectrumDelayMs")} ms") {
            edit(label("Retardo del espectro (0–650 ms)", "Spectrum delay (0–650 ms)"), "ms", snapshot.optInt("spectrumDelayMs").toString(), "spectrumDelay")
        }
        if (!snapshot.optBoolean("dynamicColors")) {
            val currentHex = snapshot.optString("accentColor").uppercase()
            val accentLabel = colors.firstOrNull { it.first == currentHex }?.let { label(it.second.first, it.second.second) } ?: currentHex
            row(label("Color de acento", "Accent color"), accentLabel, swatchHex = currentHex.ifBlank { "#FFFFFF" }) {
                showAccentPicker()
            }
        }
        section(label("Audio y biblioteca", "Audio and library"))
        row(label("Ecualizador", "Equalizer"), snapshot.optString("equalizerSummary")) { emit("equalizer") }
        val trackCount = snapshot.optInt("trackCount")
        row(label("Biblioteca de música", "Music library"), label("$trackCount pistas · escanear", "$trackCount tracks · scan"), !snapshot.optBoolean("busy")) { emit("scan") }
        row(label("Reparar metadata", "Repair metadata"), label("Completar datos faltantes", "Fill missing details"), !snapshot.optBoolean("busy")) { emit("repair") }
        // The search can take minutes on a large library; its progress replaces the description while it runs.
        row(label("Buscar artwork en TIDAL", "Find artwork on TIDAL"), snapshot.optString("artworkStatus").ifEmpty { label("Completar portadas faltantes", "Fill missing covers") }, !snapshot.optBoolean("busy")) { emit("hydrate") }
        if (snapshot.optBoolean("nearbyAvailable")) {
            toggle(label("Recibir de cerca", "Receive nearby"),
                label("Teléfonos cerca y tu compu en el mismo Wi‑Fi pueden pasarte canciones mientras la app está abierta", "Phones nearby and your computer on the same Wi‑Fi can pass you songs while the app is open"),
                snapshot.optBoolean("nearbyReceive"), "nearbyReceive")
        }

        section(label("TIDAL y Soulseek", "TIDAL and Soulseek"))
        row(label("Calidad de descarga", "Download quality"), SettingsPolicy.quality(snapshot.optString("quality"))) {
            choose(label("Calidad de audio", "Audio quality"), SettingsPolicy.qualities, SettingsPolicy.qualities,
                SettingsPolicy.quality(snapshot.optString("quality")), "quality")
        }
        val mirrors = snapshot.optJSONArray("mirrors") ?: JSONArray()
        val mirrorValues = (0 until mirrors.length()).map { mirrors.optJSONObject(it)?.optString("url").orEmpty() }.filter { it.isNotBlank() }
        val mirrorNames = (0 until mirrors.length()).map { mirrors.optJSONObject(it)?.optString("label").orEmpty() }.filter { it.isNotBlank() }
        row(label("Mirror TIDAL", "TIDAL mirror"), snapshot.optString("mirrorLabel", "Auto")) {
            choose(label("Servidor TIDAL", "TIDAL server"), listOf(label("Automático", "Automatic")) + mirrorNames,
                listOf("auto") + mirrorValues, SettingsPolicy.mirror(snapshot.optString("mirror"), mirrorValues), "mirror")
        }
        row("Soulseek", snapshot.optString("soulseekUser", label("Configurar cuenta", "Set up account"))) { soulseekDialog() }

        section(label("Letras", "Lyrics"))
        val sources = snapshot.optJSONArray("lyricsSources") ?: JSONArray()
        for (i in 0 until sources.length()) {
            val source = sources.optJSONObject(i) ?: continue
            toggle(source.optString("label"), label("Fuente de letras", "Lyrics source"), source.optBoolean("enabled"), "lyricsSource", source.optString("id"),
                !source.optBoolean("enabled") || (0 until sources.length()).count { sources.optJSONObject(it)?.optBoolean("enabled") == true } > 1)
        }
        val fonts = snapshot.optJSONArray("lyricsFonts") ?: JSONArray()
        val fontNames = (0 until fonts.length()).map { fonts.optJSONObject(it)?.optString("label").orEmpty() }
        val fontIds = (0 until fonts.length()).map { fonts.optJSONObject(it)?.optString("id").orEmpty() }
        row(label("Tipografía de letras", "Lyrics font"), snapshot.optString("lyricsFont")) {
            choose(label("Tipografía", "Font"), fontNames, fontIds, snapshot.optString("lyricsFont"), "lyricsFont")
        }
        section(label("Actualización", "Updates"))
        val update = snapshot.optJSONObject("update") ?: JSONObject()
        val state = SettingsPolicy.updateState(update.optBoolean("enabled"), update.optBoolean("otaReady"), update.optString("binaryVersion"), update.optString("status"), update.optString("error"))
        val updateDetail = when (state) {
            "release-only" -> label("Disponible en la versión release", "Available in the release build")
            "ota-ready" -> label("Actualización lista · reiniciar", "Update ready · restart")
            "binary-ready" -> label("Nueva versión ${update.optString("binaryVersion")}", "New version ${update.optString("binaryVersion")}")
            "checking" -> label("Buscando…", "Checking…")
            "downloading" -> label("Descargando…", "Downloading…")
            "installing" -> label("Preparando instalación…", "Preparing installation…")
            "awaiting-install-permission" -> label("Permite instalar APKs y vuelve a tocar", "Allow APK installation and tap again")
            "error" -> update.optString("error")
            else -> label("Instalada ${update.optString("installedVersion")}", "Installed ${update.optString("installedVersion")}")
        }
        row(label("Actualización APK", "APK update"), updateDetail, state !in listOf("release-only", "checking", "downloading", "installing")) { emit("update") }
        row(label("Dale una estrella en GitHub", "Star StaySound on GitHub"), label("Ayuda a que más gente lo encuentre", "Helps more people find it")) { emit("github") }
        body.addView(text("StaySound ${update.optString("installedVersion")}", 12f).apply { setTextColor(muted); gravity = Gravity.CENTER; setPadding(0, dp(20), 0, 0) })
        scroll.post { scroll.scrollTo(0, previousScrollY) }
    }
}
