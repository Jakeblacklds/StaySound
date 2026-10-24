package expo.modules.playerchrome

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import expo.modules.kotlin.AppContext
import expo.modules.karaokeview.KaraokeView
import expo.modules.karaokeview.KaraokeSpectrumView
import expo.modules.karaokeview.KaraokeLensController
import org.json.JSONArray
import org.json.JSONObject

/** Hosts the existing Kotlin karaoke renderer; its geometry, fonts and shaders are unchanged. */
internal class PlayerLyricsPane(context: Context, appContext: AppContext,
    private val route: (String) -> Unit, private val send: (String, Map<String, Any>) -> Unit) : FrameLayout(context) {
    private val backdrop = PlayerBackdrop(context).apply { deepenBrightCovers = true }
    private val spectrum = KaraokeSpectrumView(context, appContext)
    private val scrim = View(context)
    private val karaoke = KaraokeView(context, appContext)
    private val lyricStage = FrameLayout(context)
    private val topFade = View(context)
    private val bottomFade = View(context)
    private val art = PlayerArtwork(context).apply { discAmount = 1f }
    private val lens = KaraokeLensController(art)
    private val grabber = View(context)
    private val more = PlayerControl(context, "dots-horizontal", 25f, "Más opciones") { route("options") }
    private val title = context.playerText(24f, 800)
    private val artist = context.playerText(19f, 500)
    private val quality = context.playerText(10f, 800).apply { gravity = Gravity.CENTER; letterSpacing=.2f/10f }
    private val metadata = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; isClickable = true; isFocusable = true; contentDescription = "Abrir álbum"; setOnClickListener { route("album") } }
    private val transport = PlayerTransport(context, route, true)
    private val progress = PlayerProgressView(context) { send("seek", mapOf("position" to it)) }.also { bar ->
        bar.onScrub = { scrub(it) }; bar.onScrubEnd = { endScrub(it) }
    }
    private val fallback = context.playerText(18f, 600).apply { gravity = Gravity.CENTER }
    private val toolbar = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
    private val toolbarItems = mutableListOf<View>()
    private val toggle = PlayerControl(context, "water", 22f, "Controles de letras") { send("lyricsControls", emptyMap()) }
    private val caption = context.playerText(10f, 500).apply { gravity = Gravity.CENTER; alpha = 0.72f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val loading = PlayerLyricsSkeleton(context).apply { visibility = GONE }
    private var active = false
    private var playing = false
    private var model = JSONObject()
    private var state = JSONObject()
    private var palette = emptyMap<String, String>()
    private var topInset = 0f
    private var bottomInset = 0f
    private var offset = 0L
    private var lastLyrics = ""
    private var lastToolbar = ""
    private var lastFont = ""
    private var lastMotion = ""
    private val choiceSheet = LyricsChoiceSheet(context) { send("lyricsChoice", mapOf("id" to it)) }
    private var controlsExpanded = false
    private var translationStatus = ""
    private var docked = false
    private val toolbarMotion = ChromeMotion(0f) { updateToolbar() }
    private val trackFade = ChromeMotion(1f) { lyricStage.alpha = it; lyricStage.translationY = dp(24f) * (1f - it); lyricStage.scaleX = 0.96f + it * 0.04f; lyricStage.scaleY = lyricStage.scaleX }
    init {
        clipChildren=false;clipToPadding=false
        listOf(backdrop, spectrum, scrim, lyricStage, topFade, bottomFade, art, grabber, more, metadata, fallback, loading, toolbar, caption, progress, transport).forEach { addView(it) }
        lyricStage.addView(karaoke, LayoutParams(-1, -1))
        // The title keeps the whole row; the quality badge sits under the artist.
        metadata.addView(title, LinearLayout.LayoutParams(-1, px(29)))
        metadata.addView(artist, LinearLayout.LayoutParams(-1, px(24)).apply { topMargin = px(4) })
        quality.setPadding(px(7), 0, px(7), 0)
        metadata.addView(quality, LinearLayout.LayoutParams(-2, px(20)).apply { topMargin = px(8) })
        // Words share the left edge of the disc and the progress bar.
        karaoke.setContentInsets(EDGE, EDGE, 104f)
        karaoke.setRenderingActive(false)
        karaoke.setFontSize(26f); karaoke.setIsLineByLine(false); karaoke.setSeekOnTapEnabled(true)
        karaoke.setEnableAmbientBackground(false); karaoke.setIntroTitle(""); karaoke.setIntroSubtitle("")
        karaoke.nativeSeekListener = { send("seek", mapOf("position" to it)) }
        karaoke.translationStatusListener = { translationStatus = it; updateCaption() }
        // The player's themes, shrunk onto the header disc so the words keep the room.
        spectrum.setAnchorMode("artwork"); spectrum.setCompact(true); spectrum.setArtworkSize(ART_SIZE)
        spectrum.setSpectrumTheme("aurora"); spectrum.setParticleIntensity(0.42f); lens.setBeatSource(spectrum)
        // The original grabber had no dismiss button; preserve its look and make the hit area usable.
        grabber.setOnClickListener { route("lyricsClose") }; grabber.contentDescription = "Cerrar letras"; grabber.isFocusable = true
        art.setOnClickListener { route("album") }
    }
    private fun c(key: String, fallbackKey: String = "text") = playerColor(palette[key] ?: palette[fallbackKey].orEmpty())
    fun setInsets(top: Float, bottom: Float) { if (topInset == top && bottomInset == bottom) return; topInset = top; bottomInset = bottom; requestLayout() }
    fun setPalette(value: Map<String, String>) {
        palette = value
        val text = c("lyricsText"); val accent = c("lyricsAccent", "accent"); val surface = c("lyricsSurface", "background"); val secondary = c("lyricsSecondary")
        setBackgroundColor(if (docked) Color.TRANSPARENT else surface); backdrop.setBackgroundColor(surface); backdrop.colors(c("accent"),c("secondary"))
        title.setTextColor(text); artist.setTextColor(secondary); quality.setTextColor(secondary)
        quality.background = roundSurface(alphaColor(secondary, 0.08f), dp(6f)).apply { setStroke(px(1), alphaColor(secondary, 0.28f)) }
        art.colors(accent, text);art.lyricsStyle(surface); more.colors(text); more.background = roundSurface(c("lyricsChrome", "background"), dp(24f))
        grabber.background = roundSurface(alphaColor(text, 0.28f), dp(3f))
        topFade.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(alphaColor(surface, 0.78f), alphaColor(surface, 0.52f), Color.TRANSPARENT))
        bottomFade.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, 0x6b000000))
        scrim.setBackgroundColor(if (model.optBoolean("dark", true)) 0x42000000 else 0x14000000)
        karaoke.setActiveColor(c("lyricsHighlight", "accent")); karaoke.setInactiveColor(c("lyricsInactive")); karaoke.setGlowColor(c("lyricsGlow", "accent")); karaoke.setPlayerBackgroundColor(surface)
        spectrum.setGlowColor(c("lyricsSpectrum", "spectrum")); lens.setGlowColor(c("lyricsSpectrum", "spectrum"))
        transport.colors(accent, text, c("onPrimary")); progress.accent = accent; progress.ink = secondary; progress.invalidate()
        fallback.setTextColor(text); caption.setTextColor(secondary); toggle.colors(accent)
        loading.colors(text, c("lyricsHighlight", "accent"), model.optBoolean("dark", true))
        lastToolbar = ""; rebuildToolbar()
    }
    fun setModel(value: JSONObject) {
        model = value; state = value.optJSONObject("lyricsState") ?: JSONObject()
        val track = value.optJSONObject("track") ?: JSONObject()
        title.text = track.optString("title"); artist.text = track.optString("artist"); quality.text = track.optString("quality")
        quality.visibility = if (quality.text.isEmpty()) GONE else VISIBLE
        val uri = track.optString("artwork"); art.load(uri); backdrop.load(uri, value.optBoolean("lite"))
        backdrop.setDark(value.optBoolean("dark", true))
        progress.durationMs = track.optLong("duration"); offset = state.optLong("offset")
        val font = state.optString("font", "classic"); val motion = state.optString("profile", "velvet")
        if (lastFont != font) { lastFont = font; karaoke.setLyricsFont(font) }
        // Lyrics timed per line have no word timing, so they light up whole instead of sweeping.
        karaoke.setIsLineByLine(state.optBoolean("lineSynced"))
        // The source's own translation when it has one; the rest is machine-translated in Kotlin.
        karaoke.setTranslationTarget(if (state.optBoolean("translate")) state.optString("translateTo", "es") else null)
        if (lastMotion != motion) { lastMotion = motion; karaoke.setMotionProfile(motion) }
        // One layer speaks at a time: a showy lyric animation turns the backdrop down.
        spectrum.setIntensity(if (motion in LOUD_MOTIONS) 0.55f else 1f)
        spectrum.setRenderDelayMs(value.optInt("spectrumDelay")); spectrum.setSpectrumTheme(value.optString("spectrumTheme", "aurora"))
        val expanded = state.optBoolean("controlsExpanded")
        if (expanded != controlsExpanded) { controlsExpanded = expanded; toolbarMotion.spring(if (expanded) 1f else 0f, 18f, 220f, 0.6f) }
        rebuildToolbar(); updateState()
    }
    fun setPlaying(value: JSONObject, playing: Boolean) { this.playing = playing; transport.state(value, playing); updateState() }
    fun setActive(value: Boolean) { if(active==value) return; active = value; karaoke.setRenderingActive(value); keepScreenOn = value; updateState(); if (!value) choiceSheet.dismiss() }
    private fun updateState() {
        karaoke.setIsPlaying(active && playing); karaoke.setEnableSpectralParticles(active && playing)
        // Docked, the full player's own halo is the backdrop; this one stays off.
        val effects = active && !docked && model.optBoolean("effects")
        spectrum.setSpectrumEnabled(effects); spectrum.setSpectrumPlaying(active && playing)
        lens.setEnabled(effects && model.optString("spectrumTheme") == "refractionVeil"); lens.setPlaying(active && playing)
        val loadingNow = state.optBoolean("loading") && !state.optBoolean("hasLyrics")
        loading.visibility = if (loadingNow) VISIBLE else GONE
        loading.setActive(active && loadingNow)
        fallback.text = if (state.optBoolean("resolved") && !state.optBoolean("hasLyrics")) "No se encontraron letras" else ""
        fallback.visibility = if (fallback.text.isEmpty()) GONE else VISIBLE
        lyricStage.visibility = if (loadingNow || !state.optBoolean("hasLyrics")) INVISIBLE else VISIBLE
        toolbar.visibility = if (state.optBoolean("hasLyrics")) VISIBLE else GONE
    }
    fun resetPosition() { progress.reset(); art.image.rotation = 0f }
    fun advanceRotation(milliseconds: Float) { art.image.rotation = (art.image.rotation + milliseconds * 360f / 42000f) % 360f }
    fun position(value: Long) {
        progress.position(value)
        if (active) karaoke.updateTime((value + offset).coerceAtLeast(0))
    }
    /** A progress-bar drag, here or in the full player beside the docked words, sweeps the lyrics with it. */
    fun scrub(positionMs: Long) { if (active) karaoke.scrubTo((positionMs + offset).coerceAtLeast(0)) }
    fun endScrub(committed: Boolean) { karaoke.endScrub(committed) }
    fun setLyrics(data: JSONObject) {
        val raw = data.optJSONArray("lines")?.toString() ?: "[]"
        if (raw == lastLyrics) return
        lastLyrics = raw
        val lines = data.optJSONArray("lines") ?: JSONArray()
        karaoke.setLyrics((0 until lines.length()).map { jsonMap(lines.getJSONObject(it)) })
        trackFade.snap(0f); trackFade.timing(1f, 480, true)
    }
    private fun label(value: String, action: String, extra: Map<String, Any> = emptyMap()): TextView = context.playerText(11f, 700).apply {
        text = value; gravity = Gravity.CENTER; setTextColor(c("lyricsSecondary")); minimumHeight = px(40)
        setPadding(px(10), 0, px(10), 0); isFocusable = true; setOnClickListener { send(action, extra) }
    }
    private fun iconLabel(icon: String, text: String, action: String, onClick: (() -> Unit)? = null): View = LinearLayout(context).apply {
        gravity=Gravity.CENTER_VERTICAL;isFocusable=true;setPadding(px(10),0,px(6),0)
        val run = onClick ?: { send(action,emptyMap()) }
        addView(PlayerIcon(context,icon,18f).apply { ink=c("lyricsSecondary") },LinearLayout.LayoutParams(px(22),px(40)))
        addView(label(text,action).apply { setOnClickListener { run() } });setOnClickListener { run() }
    }
    private fun rebuildToolbar() {
        val choices = state.optJSONArray("choices")?.length() ?: 0
        val translating = state.optBoolean("translate")
        val key = listOf(state.optLong("offset"), state.optString("font"), state.optString("motionId"), state.optString("choiceId"), choices, state.optString("choiceLabel"), translating).joinToString("|")
        if (key == lastToolbar) { updateToolbar(); return }; lastToolbar = key
        toolbar.removeAllViews(); toolbarItems.clear()
        fun item(child: View) {
            val container = FrameLayout(context).apply {
                setPadding(px(6), px(6), px(6), px(6)); background = roundSurface(c("lyricsRail", "background"), dp(26f)).apply { setStroke(px(1), c("lyricsBorder", "text")) }
                addView(child, LayoutParams(-2, -2))
            }
            toolbar.addView(container, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = px(8) }); toolbarItems.add(container)
        }
        val timing = LinearLayout(context)
        timing.addView(label("−50", "lyricsOffset", mapOf("step" to -50)))
        timing.addView(label("${if (offset > 0) "+" else ""}${offset}ms", "lyricsReset"))
        timing.addView(label("+50", "lyricsOffset", mapOf("step" to 50))); item(timing)
        // Every lyric found stays here, so the automatic pick can always be overridden.
        if (choices > 0) item(iconLabel("layers-outline", "Letras", "lyricsChoices") { openChoices() })
        item(iconLabel("format-font",state.optString("fontLabel", "Clásica"), "lyricsFont"))
        item(label("Traducción", "lyricsTranslate").apply {
            setTextColor(if (translating) c("lyricsAccent", "accent") else c("lyricsSecondary"))
            contentDescription = if (translating) "Ocultar traducción" else "Mostrar traducción"
        })
        val motions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        listOf("stardust" to "star-four-points", "aurora" to "aurora", "neon" to "cricket", "ember" to "candle", "silk" to "water").forEach { (id, icon) ->
            val button = PlayerControl(context, icon, 18f, "Estilo de animación $id") { send("lyricsMotion", mapOf("id" to id)) }
            val selected = state.optString("motionId") == id
            button.colors(if (selected) c("lyricsAccent", "accent") else c("lyricsInactive"))
            if (selected) button.background = roundSurface(alphaColor(c("lyricsAccent", "accent"), 0.2f), dp(22f))
            motions.addView(button, LinearLayout.LayoutParams(px(42), px(42)).apply { bottomMargin = px(4) })
        }; item(motions)
        toolbar.addView(toggle, LinearLayout.LayoutParams(px(52), px(52)))
        toggle.background = roundSurface(c("lyricsRail", "background"), dp(26f)).apply { setStroke(px(1), c("lyricsBorder", "text")) }
        updateCaption()
        updateToolbar(); requestLayout()
    }
    /** The lyric source, plus what the translation toggle is doing so a tap never looks ignored. */
    private fun updateCaption() {
        val translation = when {
            translationStatus == "loading" -> "Traduciendo…"
            translationStatus == "failed" -> "No se pudo traducir"
            translationStatus == "none" -> "Sin traducción disponible"
            translationStatus.startsWith("ready:") -> translationStatus.removePrefix("ready:").takeIf { it.isNotEmpty() }
                ?.let { "Traducción al ${java.util.Locale(it).getDisplayLanguage(java.util.Locale("es"))}" } ?: "Traducción de la fuente"
            else -> ""
        }
        caption.text = listOf(state.optString("choiceLabel"), translation).filter { it.isNotEmpty() }.joinToString(" · ")
    }
    private fun updateToolbar() {
        for ((index, view) in toolbarItems.withIndex()) {
            val p = FullPlayerMotion.range(toolbarMotion.value, index * 0.08f, index * 0.08f + 0.6f)
            view.alpha = p; view.translationX = dp(20f) * (1 - p); view.scaleX = 0.85f + p * 0.15f; view.scaleY = view.scaleX
            view.visibility = if (p <= 0 && !controlsExpanded) INVISIBLE else VISIBLE
            fun enabled(child: View) {
                child.isEnabled = controlsExpanded
                if (child is android.view.ViewGroup) for (i in 0 until child.childCount) enabled(child.getChildAt(i))
            }
            enabled(view)
            view.importantForAccessibility = if (controlsExpanded) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        toggle.icon.name = if (controlsExpanded) "close" else state.optString("motionIcon", "water")
    }
    private fun frame(view: View, x: Float, y: Float, w: Float, h: Float) {
        val wi = dp(w.coerceAtLeast(0f)).toInt(); val hi = dp(h.coerceAtLeast(0f)).toInt()
        view.measure(MeasureSpec.makeMeasureSpec(wi, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hi, MeasureSpec.EXACTLY))
        view.layout(dp(x).toInt(), dp(y).toInt(), dp(x).toInt() + wi, dp(y).toInt() + hi)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = width / resources.displayMetrics.density; val h = height / resources.displayMetrics.density
        listOf(backdrop, spectrum, scrim, fallback).forEach { frame(it, 0f, 0f, w, h) }
        frame(topFade, 0f, 0f, w, 252f); frame(bottomFade, 0f, h - 300, w, 300f)
        val top = maxOf(topInset + 12, 34f)
        if (docked) { layoutDocked(w, h); return }
        val bottom = maxOf(bottomInset + 14, 22f)
        if (w > 0f && h > 0f) { spectrum.setFocusX((EDGE + ART_SIZE / 2) / w); spectrum.setFocusY((top + 84 + ART_SIZE / 2) / h) }
        frame(grabber, (w - 46) / 2, top + 22, 46f, 5f); frame(more, w - 70, top, 48f, 48f)
        // The words start under the header, so a line leaving the top never crosses the artist.
        val stageTop = top + 84 + ART_SIZE + 6
        frame(art, EDGE, top + 84, ART_SIZE, ART_SIZE); frame(metadata, 144f, top + 80, w - 172, 104f)
        // ...and end where the progress bar begins, whatever the gesture inset.
        val stageHeight = h - bottom - 134 - stageTop
        frame(lyricStage, 0f, stageTop, w, stageHeight)
        frame(transport, EDGE, h - bottom - 82, w - 56, 82f)
        frame(progress, EDGE, h - bottom - 88 - 46, w - 56, 46f)
        toolbar.measure(MeasureSpec.makeMeasureSpec(dp(240f).toInt(), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(dp(h - top - 180).toInt().coerceAtLeast(0), MeasureSpec.AT_MOST))
        val tw = toolbar.measuredWidth / resources.displayMetrics.density; val th = toolbar.measuredHeight / resources.displayMetrics.density
        frame(toolbar, w - 14 - tw, h - bottom - 136 - th, tw, th)
        // The lyric source rides between the two time labels, out of the words' way.
        frame(caption, EDGE + 44, h - bottom - 134 + 31, w - 56 - 88, 16f)
        loading.setContentInsets(24f, maxOf(20f, bottom - 4f))
        frame(loading, 0f, stageTop, w, stageHeight)
    }
    /** Docked in the unfolded player's right half: the words, their tools and their states, nothing else. */
    private fun layoutDocked(w: Float, h: Float) {
        val bottom = 30f
        frame(fallback, 0f, 0f, w, h)
        frame(lyricStage, 0f, 0f, w, h - bottom)
        frame(caption, EDGE, h - 22f, w - 2 * EDGE, 16f)
        toolbar.measure(MeasureSpec.makeMeasureSpec(dp(240f).toInt(), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(dp(h - 40).toInt().coerceAtLeast(0), MeasureSpec.AT_MOST))
        val tw = toolbar.measuredWidth / resources.displayMetrics.density; val th = toolbar.measuredHeight / resources.displayMetrics.density
        frame(toolbar, w - 6 - tw, h - bottom - th, tw, th)
        loading.setContentInsets(EDGE, 20f)
        frame(loading, 0f, 0f, w, h - bottom)
    }
    /** Unfolded, the full player hosts the words beside its own disc, backdrop and transport. */
    fun setDocked(value: Boolean) {
        if (docked == value) return
        docked = value
        listOf(backdrop, spectrum, scrim, topFade, bottomFade, art, grabber, more, metadata, progress, transport)
            .forEach { it.visibility = if (value) GONE else VISIBLE }
        setBackgroundColor(if (value) Color.TRANSPARENT else c("lyricsSurface", "background"))
        updateState(); requestLayout()
    }
    private fun openChoices() {
        val choices = state.optJSONArray("choices") ?: return
        val track = model.optJSONObject("track") ?: JSONObject()
        choiceSheet.show(choices, state.optString("choiceId"), track.optString("title"), track.optString("artist"),
            track.optLong("duration"), model.optBoolean("dark", true), c("lyricsAccent", "accent"), height,
            px(maxOf(bottomInset, 16f).toInt()))
    }

    override fun onDetachedFromWindow() {
        loading.setActive(false)
        toolbarMotion.cancel(); trackFade.cancel(); choiceSheet.dismiss()
        spectrum.setSpectrumEnabled(false); lens.release(); karaoke.setRenderingActive(false); karaoke.setIsPlaying(false); super.onDetachedFromWindow()
    }
}

private const val ART_SIZE = 96f
private const val EDGE = 28f
private val LOUD_MOTIONS = setOf("cosmic", "pulse", "fire")

private fun jsonMap(value: JSONObject): Map<String, Any> = value.keys().asSequence().associateWith { key -> jsonValue(value.get(key)) }
private fun jsonValue(value: Any): Any = when (value) {
    is JSONObject -> jsonMap(value)
    is JSONArray -> (0 until value.length()).map { jsonValue(value.get(it)) }
    JSONObject.NULL -> ""
    else -> value
}
