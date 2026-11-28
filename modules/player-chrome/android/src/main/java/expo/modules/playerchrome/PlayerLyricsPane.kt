package expo.modules.playerchrome

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.graphics.ColorUtils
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
    private val tools = LyricsToolsPanel(context, send) { openChoices() }
    /** While the tools are open, a tap anywhere else folds them away instead of seeking the words. */
    private val toolsDismiss = View(context).apply { setOnClickListener { send("lyricsControls", emptyMap()) }; isClickable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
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
    private var lastFadedTrack: String? = null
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
        listOf(backdrop, spectrum, scrim, lyricStage, topFade, bottomFade, art, grabber, more, metadata, fallback, loading, caption, progress, transport, toolsDismiss, tools, toggle).forEach { addView(it) }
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
        scrim.setBackgroundColor(0x42000000)
        karaoke.setActiveColor(c("lyricsHighlight", "accent")); karaoke.setInactiveColor(c("lyricsInactive")); karaoke.setGlowColor(c("lyricsGlow", "accent")); karaoke.setPlayerBackgroundColor(surface)
        spectrum.setGlowColor(c("lyricsSpectrum", "spectrum")); lens.setGlowColor(c("lyricsSpectrum", "spectrum"))
        transport.colors(accent, text, c("onPrimary")); progress.accent = accent; progress.ink = secondary; progress.invalidate()
        fallback.setTextColor(text); caption.setTextColor(secondary); toggle.colors(accent)
        loading.colors(text, c("lyricsHighlight", "accent"), true)
        tools.colors(text, secondary, accent, surface, c("lyricsBorder", "text"))
        updateToolbar()
    }
    fun setModel(value: JSONObject) {
        model = value; state = value.optJSONObject("lyricsState") ?: JSONObject()
        val track = value.optJSONObject("track") ?: JSONObject()
        title.text = track.optString("title"); artist.text = track.optString("artist"); quality.text = track.optString("quality")
        quality.visibility = if (quality.text.isEmpty()) GONE else VISIBLE
        val uri = track.optString("artwork")
        val seed = StayCover.seed(track.optString("title"), track.optString("artist"))
        art.load(uri, coverSeed = seed); backdrop.load(uri, value.optBoolean("lite"))
        backdrop.setDark(true)
        progress.durationMs = track.optLong("duration"); offset = state.optLong("offset")
        val font = state.optString("font", "classic"); val motion = state.optString("profile", "velvet")
        if (lastFont != font) { lastFont = font; karaoke.setLyricsFont(font) }
        // Lyrics timed per line have no word timing, so they light up whole instead of sweeping.
        karaoke.setIsLineByLine(state.optBoolean("lineSynced"))
        // The source's own translation when it has one, then Genius's, then a machine's.
        karaoke.setTranslationSong(track.optString("title"), track.optString("artist"))
        karaoke.setTranslationTarget(if (state.optBoolean("translate")) state.optString("translateTo", "es") else null)
        if (lastMotion != motion) { lastMotion = motion; karaoke.setMotionProfile(motion) }
        // One layer speaks at a time: a showy lyric animation turns the backdrop down.
        spectrum.setIntensity(if (motion in LOUD_MOTIONS) 0.55f else 1f)
        spectrum.setRenderDelayMs(value.optInt("spectrumDelay")); spectrum.setSpectrumTheme(value.optString("spectrumTheme", "aurora"))
        val expanded = state.optBoolean("controlsExpanded")
        if (expanded != controlsExpanded) { controlsExpanded = expanded; toolbarMotion.spring(if (expanded) 1f else 0f, 18f, 220f, 0.6f) }
        tools.bind(state); updateCaption(); updateToolbar(); updateState()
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
        toggle.visibility = if (state.optBoolean("hasLyrics")) VISIBLE else GONE
        if (!state.optBoolean("hasLyrics")) tools.visibility = GONE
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
        // A new song rises in; another lyric for the same song crossfades inside the karaoke view.
        val trackId = model.optJSONObject("track")?.optString("id")
        if (trackId != lastFadedTrack) { lastFadedTrack = trackId; trackFade.snap(0f); trackFade.timing(1f, 480, true) }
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
        val next = listOf(state.optString("choiceLabel"), translation).filter { it.isNotEmpty() }.joinToString(" · ")
        if (caption.text.toString() == next) return
        if (caption.text.isEmpty() || !isAttachedToWindow) { caption.text = next; return }
        // The status changes under the reader's eyes, so it dips and returns rather than flickering.
        caption.animate().cancel()
        caption.animate().alpha(0f).translationY(-dp(3f)).setDuration(140).withEndAction {
            caption.text = next; caption.translationY = dp(3f)
            caption.animate().alpha(0.72f).translationY(0f).setDuration(260).setInterpolator(FullPlayerMotion.decelerated).start()
        }.start()
    }
    private fun updateToolbar() {
        val v = toolbarMotion.value
        tools.reveal(v)
        val showing = state.optBoolean("hasLyrics") && (controlsExpanded || v > 0.01f)
        tools.visibility = if (showing) VISIBLE else GONE
        tools.importantForAccessibility = if (controlsExpanded) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        fun enabled(child: View) {
            child.isEnabled = controlsExpanded
            if (child is android.view.ViewGroup) for (i in 0 until child.childCount) enabled(child.getChildAt(i))
        }
        enabled(tools)
        toolsDismiss.isClickable = controlsExpanded
        toolsDismiss.visibility = if (controlsExpanded) VISIBLE else GONE
        // The style icon turns into the close mark as the card opens, and back.
        val p = v.coerceIn(0f, 1f)
        toggle.icon.name = if (p > 0.5f) "close" else state.optString("motionIcon", "water")
        toggle.icon.rotation = 90f * p
        val rail = c("lyricsRail", "background"); val accent = c("lyricsAccent", "accent")
        toggle.background = roundSurface(ColorUtils.blendARGB(rail, ColorUtils.compositeColors(alphaColor(accent, 0.22f), rail), p), dp(26f))
            .apply { setStroke(px(1), ColorUtils.blendARGB(c("lyricsBorder", "text"), alphaColor(accent, 0.6f), p)) }
        toggle.contentDescription = if (controlsExpanded) "Cerrar ajustes de letra" else "Ajustes de letra"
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
        layoutTools(w, h, w - 14 - TOGGLE, h - bottom - 140 - TOGGLE, top + 84)
        // The lyric source rides between the two time labels, out of the words' way.
        frame(caption, EDGE + 44, h - bottom - 134 + 31, w - 56 - 88, 16f)
        loading.setContentInsets(24f, maxOf(20f, bottom - 4f))
        frame(loading, 0f, stageTop, w, stageHeight)
    }
    /** The round button sits at ([x], [y]); the card opens above it, right-aligned, never past [ceiling]. */
    private fun layoutTools(w: Float, h: Float, x: Float, y: Float, ceiling: Float) {
        frame(toolsDismiss, 0f, 0f, w, h)
        frame(toggle, x, y, TOGGLE, TOGGLE)
        val pw = minOf(w - 28f, 344f)
        tools.measure(MeasureSpec.makeMeasureSpec(dp(pw).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val ph = tools.measuredHeight / resources.displayMetrics.density
        val right = x + TOGGLE
        frame(tools, right - pw, maxOf(ceiling, y - 10f - ph), pw, ph)
        tools.reveal(toolbarMotion.value)
    }
    /** Docked in the unfolded player's right half: the words, their tools and their states, nothing else. */
    private fun layoutDocked(w: Float, h: Float) {
        val bottom = 30f
        frame(fallback, 0f, 0f, w, h)
        frame(lyricStage, 0f, 0f, w, h - bottom)
        frame(caption, EDGE, h - 22f, w - 2 * EDGE, 16f)
        layoutTools(w, h, w - 6 - TOGGLE, h - bottom - TOGGLE, 12f)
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
        val dark = model.optBoolean("dark", true)
        val sheetAccent = if (dark) c("lyricsAccent", "accent") else c("optionsAccent", "accent")
        choiceSheet.show(choices, state.optString("choiceId"), track.optString("title"), track.optString("artist"),
            track.optLong("duration"), dark, sheetAccent, height,
            px(maxOf(bottomInset, 16f).toInt()))
    }

    override fun onDetachedFromWindow() {
        loading.setActive(false)
        toolbarMotion.cancel(); trackFade.cancel(); choiceSheet.dismiss()
        spectrum.setSpectrumEnabled(false); lens.release(); karaoke.setRenderingActive(false); karaoke.setIsPlaying(false); super.onDetachedFromWindow()
    }
}

private const val ART_SIZE = 96f
private const val TOGGLE = 52f
private const val EDGE = 28f
private val LOUD_MOTIONS = setOf("cosmic", "pulse", "fire")

private fun jsonMap(value: JSONObject): Map<String, Any> = value.keys().asSequence().associateWith { key -> jsonValue(value.get(key)) }
private fun jsonValue(value: Any): Any = when (value) {
    is JSONObject -> jsonMap(value)
    is JSONArray -> (0 until value.length()).map { jsonValue(value.get(it)) }
    JSONObject.NULL -> ""
    else -> value
}
