package expo.modules.playerchrome

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.karaokeview.KaraokeSpectrumView
import expo.modules.karaokeview.KaraokeLensController
import org.json.JSONObject
import kotlin.math.abs

/** Android owns the full scene. Only playback/navigation/settings intentions reach JS. */
class FullPlayerView(context: Context, appContext: AppContext) : ExpoView(context, appContext), Choreographer.FrameCallback {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val onTransition by EventDispatcher()
    private val stage = FrameLayout(context).apply { clipChildren = false }
    private val base = View(context)
    private val sheen = View(context)
    private val backdrop = PlayerBackdrop(context)
    private val mesh = if (android.os.Build.VERSION.SDK_INT < 33) PlayerMeshBackground(context) else null
    private val spectrum = KaraokeSpectrumView(context, appContext)
    private val scrim = View(context)
    private val artwork = PlayerArtwork(context)
    private val lens = KaraokeLensController(artwork)
    private val content = FrameLayout(context).apply { clipChildren = false }
    private val header = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val close = PlayerControl(context, "chevron-down", 34f, "Cerrar reproductor") { if (pageOpen) showPlayer() else closePlayer() }
    private val contextTitle = context.playerText(10f, 600).apply { gravity = Gravity.CENTER; letterSpacing = 0.32f; alpha = 0.42f }
    private val lower = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private val title = context.playerText(27f, 800).apply { letterSpacing = -0.7f / 27f }
    private val artist = context.playerText(17f, 600).apply { alpha = 0.9f; setOnClickListener { action("artist") }; isFocusable = true }
    private val tech = context.playerText(11f, 400).apply { alpha = 0.46f; letterSpacing = 0.05f }
    private val favorite = PlayerControl(context, "heart-outline", 26f, "Añadir a favoritos") { action("favorite") }.apply { favoriteControl = true }
    private val preview = PlayerPreview(context) { openLyrics() }
    private val progressView = PlayerProgressView(context) { action("seek", mapOf("position" to it)) }.also { bar ->
        bar.onScrub = { lyrics.scrub(it) }; bar.onScrubEnd = { lyrics.endScrub(it) }
    }
    private val transport = PlayerTransport(context, ::routeAction)
    private val footer = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    /** Passing the song to someone nearby sits in plain sight, not only in the options; shown for songs saved on the phone. */
    private val pass = PlayerControl(context, "phone", 24f, "Pasar a alguien cerca") { action("nearbySend") }
    /** Words sit left of the queue on the page, so their buttons keep that order. */
    private val lyricsButton = PlayerControl(context, "playlist-music", 24f, "Mostrar letras") { if (lyricsOpen) showPlayer() else openLyrics() }
    private val queueButton = PlayerControl(context, "playlist-play", 24f, "Ver cola de reproducción") { if (queueOpen) { if (wide) closeQueue() else showPlayer() } else openQueue() }
    private val footerButtons = listOf(
        lyricsButton,
        queueButton,
        pass,
        PlayerControl(context, "dots-horizontal", 24f, "Más opciones") { openOptions() })
    private val mini = MiniPlayerView(context, appContext)
    private val queue = PlayerQueueView(context, ::action) { if (wide) closeQueue() else showPlayer() }.apply { visibility = GONE; setEmbedded(true) }
    private val lyrics = PlayerLyricsPane(context, appContext, ::routeAction, ::action).apply { visibility = GONE; setDocked(true) }
    private val options = PlayerOptionsPane(context, ::action) { closeOptions() }.apply { visibility = GONE; elevation = dp(30f) }
    private var model = JSONObject()
    private var palette = emptyMap<String, String>()
    private var renderedColors = emptyMap<String, Int>()
    private var fromColors = emptyMap<String, Int>()
    private var toColors = emptyMap<String, Int>()
    private val colorMotion = ChromeMotion(1f) { progress ->
        renderedColors = toColors.mapValues { (key, color) -> gammaColor(fromColors[key] ?: color, color, progress) }
        applyMainColors()
    }
    private var spectrumAnchor = PageAnchor(false, -1f, -1f, -1f)
    private var bgAlpha = 0f
    private var scrimBase = 0f
    private var wide = false
    private var reportedWords = false
    private var screenW = 400f
    private var screenH = 840f
    private var topInset = 24f
    private var bottomInset = 24f
    private var miniH = 66f
    private var miniBottom = 98f
    private var miniRadius = 33f
    /** First-entrance progress of the mini (MiniIntro); 1 once it has arrived. */
    private var intro = 1f
    /** Unfolded: collapsed inside the right-edge strip, opened by a tap and poured sideways. */
    private var p = 0f
    private var expanded = false
    private var lyricsOpen = false
    private var queueOpen = false
    private var optionsOpen = false
    private var blocked = false
    private var lite = false
    private var playing = false
    private var visualPlaying = false
    private var trackId = ""
    private var holdUntil = 0L
    private var spin = 0f
    private var lastFrame = 0L
    private var frameRunning = false
    private var lastBackRequest = 0
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var gestureStart = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null
    private var rejectingGesture = false
    private var initialized = false
    private var previewLines = org.json.JSONArray()
    private var previewIndex = -2
    private var positionMs = 0L
    private val transition = ChromeMotion(0f) { p = it.coerceIn(0f, 1f); renderTransition(); onTransition(mapOf("progress" to p)) }
    private val coverScale = ChromeMotion(1f) { renderTransition() }
    /**
     * The player is one page. depth 0 is the disc; 1 is the page under it, where the disc and title shrink into a
     * header and the preview phrase grows into the words. strip slides that page sideways: 0 words, 1 queue.
     */
    private val depthMotion = ChromeMotion(0f) { updateLayers() }
    private val stripMotion = ChromeMotion(0f) { updateLayers() }
    private val titleRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
    private val pageOpen get() = !wide && (lyricsOpen || queueOpen)
    /** Where the page's pieces rest, in dp, refreshed by renderTransition. */
    private var art = PageArt()
    private var head = PageHead()
    private var deep = false
    private var wordsLive = false
    private var pageDrag = 0
    private var pageZone = 0
    private var dragFrom = 0f
    private val optionsMotion = ChromeMotion(0f) { updateLayers() }
    private val finishHold = Runnable { updatePlaying() }

    init {
        addView(stage, LayoutParams(-1, -1))
        listOfNotNull(base, backdrop, mesh, spectrum, scrim, sheen, artwork, content, mini, queue, lyrics, options).forEach { stage.addView(it) }
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radius = if (p < 0.55f) miniRadius * (1 - 0.14f * p / 0.55f) else miniRadius * 0.86f * (1 - (p - 0.55f) / 0.45f)
                val cap = minOf(width, height) / 2f
                val own = minOf(dp(radius.coerceAtLeast(0f)), cap)
                outline.setRoundRect(0, 0, width, height, FullPlayerMotion.mix(own, cap, MiniIntro.round(intro) * (1f - p)))
            }
        }
        header.addView(close, LinearLayout.LayoutParams(-1, px(28)))
        header.addView(contextTitle, LinearLayout.LayoutParams(-1, px(30)))
        content.addView(header); content.addView(lower)
        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(title, LinearLayout.LayoutParams(-1, px(31)))
        copy.addView(artist, LinearLayout.LayoutParams(-1, px(22)).apply { topMargin = px(2) })
        copy.addView(tech, LinearLayout.LayoutParams(-1, px(14)).apply { topMargin = px(3) })
        titleRow.addView(copy, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = px(14) })
        titleRow.addView(favorite, LinearLayout.LayoutParams(px(48), px(48)))
        lower.addView(titleRow, LinearLayout.LayoutParams(-1, -2))
        lower.addView(preview, LinearLayout.LayoutParams(-1, px(105)).apply { topMargin = px(12) })
        lower.addView(progressView, LinearLayout.LayoutParams(-1, px(46)).apply { topMargin = px(5) })
        lower.addView(transport, LinearLayout.LayoutParams(-1, px(76)).apply { topMargin = px(2); leftMargin = px(4); rightMargin = px(4) })
        footerButtons.forEach { footer.addView(it, LinearLayout.LayoutParams(0, px(52), 1f)) }
        footer.setPadding(px(8), px(6), px(8), 0)
        footer.background = object : android.graphics.drawable.Drawable() {
            override fun draw(canvas: android.graphics.Canvas) {
                canvas.drawRect(0f,0f,bounds.width().toFloat(),1f,footerDividerPaint)
                // The page's place: a short accent mark under Letras or Cola that slides between them.
                val shown = (if (wide) (if (queueOpen || stripMotion.value > 0.001f) 1f else 0f) else depthMotion.value).coerceIn(0f, 1f)
                if (shown <= 0.01f || lyricsButton.width == 0) return
                fun centre(v: View) = v.left + v.width / 2f
                val x = FullPlayerMotion.mix(centre(lyricsButton), centre(queueButton), stripMotion.value)
                indicatorPaint.alpha = (255 * shown).toInt()
                val half = dp(8f) * (0.4f + 0.6f * shown)
                canvas.drawRoundRect(x - half, bounds.height() - dp(5f), x + half, bounds.height() - dp(2f), dp(1.5f), dp(1.5f), indicatorPaint)
            }
            override fun setAlpha(alpha:Int) { footerDividerPaint.alpha=alpha }
            override fun setColorFilter(filter:android.graphics.ColorFilter?) { footerDividerPaint.colorFilter=filter }
            @Suppress("DEPRECATION") override fun getOpacity()=android.graphics.PixelFormat.TRANSLUCENT
        }
        lower.addView(footer, LinearLayout.LayoutParams(-1, px(59)).apply { topMargin = px(8) })
        mini.nativeAction = ::routeAction
        mini.setLabels(mapOf("open" to "Abrir reproductor", "previous" to "Canción anterior", "next" to "Siguiente canción", "play" to "Reproducir", "pause" to "Pausar", "loading" to "Cargando canción"))
        spectrum.setAnchorMode("artwork")
        lens.setBeatSource(spectrum)
        sheen.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x14ffffff, 0x00ffffff))
        initialized = true
    }
    private fun action(name: String, extra: Map<String, Any> = emptyMap()) {
        onAction(mapOf("action" to name, "trackId" to trackId) + extra)
    }
    private fun routeAction(name: String) {
        when (name) {
            "open" -> { setExpanded(true); action("open") }
            "close" -> closePlayer()
            "lyricsClose" -> closeLyrics()
            "options" -> openOptions()
            else -> action(name)
        }
    }
    fun setGeometry(value: Map<String, Double>) {
        screenW = value["width"]?.toFloat() ?: screenW; screenH = value["height"]?.toFloat() ?: screenH
        topInset = value["top"]?.toFloat() ?: 0f; bottomInset = value["bottom"]?.toFloat() ?: 0f
        miniH = value["miniHeight"]?.toFloat() ?: 66f; miniBottom = value["miniBottom"]?.toFloat() ?: 98f
        miniRadius = value["miniRadius"]?.toFloat() ?: (miniH / 2f)
        requestLayout(); renderTransition()
    }
    fun setIntro(value: Double) {
        val next = value.toFloat().coerceIn(0f, 1f)
        if (next == intro) return
        intro = next; mini.setIntro(MiniIntro.content(next)); renderTransition()
    }
    fun setModel(value: String) {
        val next = JSONObject(value); model = next
        val track = next.optJSONObject("track") ?: JSONObject()
        val id = track.optString("id")
        if (id != trackId) {
            trackId = id; spin = 0f; holdUntil = SystemClock.uptimeMillis() + 800
            progressView.reset(); lyrics.resetPosition()
            coverScale.snap(if (expanded && !lite) 0.94f else 1f)
            if (expanded && !lite) coverScale.spring(1f, 12f, 100f, 0.5f)
            removeCallbacks(finishHold); postDelayed(finishHold, 800)
        }
        lite = next.optBoolean("lite"); playing = next.optBoolean("playing")
        mini.setLightweight(lite)
        title.text = track.optString("title"); contextTitle.text = title.text.toString().uppercase()
        artist.text = track.optString("artist"); artist.contentDescription = "Ver artista ${artist.text}"
        tech.text = track.optString("tech"); tech.visibility = if (tech.text.isEmpty()) GONE else VISIBLE
        favorite.selected(next.optBoolean("favorite")); favorite.setLabel(if (next.optBoolean("favorite")) "Quitar de favoritos" else "Añadir a favoritos")
        val uri = track.optString("artwork")
        val miniTrack = next.optJSONObject("miniTrack") ?: track
        val displayTrack = if (expanded) track else miniTrack
        val displayUri = if (expanded) uri else miniTrack.optString("artwork", uri)
        val coverSeed = StayCover.seed(displayTrack.optString("title"), displayTrack.optString("artist"))
        // A new song dissolves its cover in; lightweight mode keeps the plain swap.
        artwork.load(displayUri, animate = !lite, coverSeed = coverSeed); backdrop.load(uri, lite)
        progressView.durationMs = track.optLong("duration")
        mini.setTrack(mapOf("id" to miniTrack.optString("id"), "title" to miniTrack.optString("title"), "artist" to miniTrack.optString("artist")))
        mini.setLoading(next.optBoolean("miniLoading"))
        lyrics.setModel(next); options.setModel(next)
        pass.visibility = if (next.optBoolean("nearby")) VISIBLE else GONE
        updatePlaying(); updateEffects(); applyMainColors(); renderTransition()
    }
    private fun updatePlaying() {
        visualPlaying = playing || model.optBoolean("loading") || SystemClock.uptimeMillis() < holdUntil
        mini.setPaused(!visualPlaying); transport.state(model, visualPlaying)
        lyrics.setPlaying(model, playing)
        updateClock()
    }
    fun setPalette(value: Map<String, String>) {
        if (palette == value) return
        val first = palette.isEmpty()
        palette = value
        fromColors = renderedColors
        toColors = value.mapValues { playerColor(it.value) }
        // The album palette uses the same 1200 ms ease-out as useDynamicColors.
        if (first) colorMotion.snap(1f) else { colorMotion.snap(0f); colorMotion.timing(1f, 1200, true) }
        queue.colors(playerColor(value["accent"].orEmpty()), playerColor(value["text"].orEmpty()), playerColor(value["background"].orEmpty()))
        lyrics.setPalette(value); options.setPalette(value)
    }
    private val footerDividerPaint = android.graphics.Paint().apply { color = 0x1affffff }
    private val indicatorPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private fun applyMainColors() {
        val accent = c("accent"); val ink = c("text")
        val dark = model.optBoolean("dark", true)
        footerDividerPaint.color = alphaColor(ink, 0.12f); indicatorPaint.color = accent; footer.invalidate()
        title.setTextColor(ink); artist.setTextColor(accent); contextTitle.setTextColor(ink); tech.setTextColor(ink)
        close.colors(alphaColor(ink, .44f)); favorite.colors(ink, accent)
        preview.colors(accent, ink); progressView.accent = accent; progressView.ink = ink; progressView.invalidate()
        transport.colors(accent, ink, c("onPrimary")); footerButtons.forEach { it.colors(alphaColor(ink, .66f), accent) }
        artwork.colors(accent, ink); spectrum.setGlowColor(c("spectrum")); lens.setGlowColor(c("spectrum"))
        backdrop.setBackgroundColor(c("background")); backdrop.colors(accent,c("secondary"));mesh?.palette(c("background"),accent,c("secondary"),c("meshAccent"))
        val miniTitle = if (palette.containsKey("miniTitle")) c("miniTitle") else ink
        mini.setTitleColor(miniTitle); mini.setColors(c("miniInk"), c("miniControl"), c("miniFill"))
        sheen.background = if (dark) {
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x14ffffff, 0x00ffffff))
        } else {
            GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(miniRadius)
                setStroke(px(1), 0x1F000000)
            }
        }
        base.setBackgroundColor(gammaColor(c("surface"),c("background"),FullPlayerMotion.range(p,0f,.12f)))
    }
    private fun c(key: String) = renderedColors[key] ?: playerColor(palette[key].orEmpty())
    fun setPosition(value: Long) { positionMs = value; progressView.position(value); lyrics.position(value); updatePreview() }
    fun setQueue(value: String) { queue.setQueue(JSONObject(value)) }
    fun setLyrics(value: String) {
        val data = JSONObject(value); lyrics.setLyrics(data)
        previewLines = data.optJSONArray("previewLines") ?: org.json.JSONArray(); previewIndex = -2; updatePreview()
    }
    private fun updatePreview() {
        val time = positionMs + (model.optJSONObject("lyricsState")?.optLong("offset") ?: 0)
        var lo = 0; var hi = previewLines.length() - 1; var index = if (previewLines.length() > 0) 0 else -1
        while (lo <= hi) {
            val middle = (lo + hi) / 2
            if (previewLines.getJSONObject(middle).optLong("startMs") <= time) { index = middle; lo = middle + 1 } else hi = middle - 1
        }
        if (index == previewIndex) return
        previewIndex = index
        fun text(at: Int) = previewLines.optJSONObject(at)?.optString("text").orEmpty()
        preview.phrase(text(index), if (index >= 0) text(index + 1) else "", if (index >= 0) text(index + 2) else "")
    }
    fun setBlocked(value: Boolean) { blocked = value; mini.visibility = if (value) INVISIBLE else VISIBLE }
    fun setExpanded(value: Boolean) {
        if (value == expanded) return
        expanded = value
        val track = model.optJSONObject("track")
        val miniTrack = model.optJSONObject("miniTrack")
        val displayTrack = if (value) track else (miniTrack ?: track)
        val displayUri = if (value) track?.optString("artwork").orEmpty() else miniTrack?.optString("artwork", track?.optString("artwork").orEmpty()).orEmpty()
        val coverSeed = StayCover.seed(displayTrack?.optString("title").orEmpty(), displayTrack?.optString("artist").orEmpty())
        artwork.load(displayUri, coverSeed = coverSeed)
        val duration = if (value) 280 else 320
        transition.curve(if (value) 1f else 0f, duration.toLong(), FullPlayerMotion.emphasized)
        if (value && !lite) { coverScale.snap(0.94f); coverScale.spring(1f, 12f, 100f, 0.5f) }
        if (!value) { showPlayer(true); closeOptions(true) }
        updateEffects(); updateClock()
    }
    /** Folding or unfolding moves the words between the page under the disc and the right half. */
    private fun dock() {
        // An open queue stays open across the hinge; the words are always beside the disc unfolded, so they reset.
        val queue = queueOpen
        lyricsOpen = false; depthMotion.snap(if (!wide && queue) 1f else 0f); stripMotion.snap(if (queue) 1f else 0f)
        lyrics.keepScreenOn = false
        preview.visibility = if (wide) GONE else VISIBLE
        updateEffects()
    }
    private fun closePlayer() { setExpanded(false); action("close") }
    private fun pageSpring(motion: ChromeMotion, target: Float) {
        if (lite) motion.timing(target, 200) else motion.spring(target, 26f, 260f, 1f)
    }
    /** Phone: the disc's page, opened on the words (strip 0) or the queue (strip 1). */
    private fun showPage(queueSide: Boolean) {
        lyricsOpen = !queueSide; queueOpen = queueSide
        lyrics.keepScreenOn = !queueSide; close.setLabel("Volver al reproductor")
        pageSpring(depthMotion, 1f); pageSpring(stripMotion, if (queueSide) 1f else 0f)
        updateEffects(); updateLayers()
    }
    /** Back to the disc; the words fold into the preview phrase they grew out of. */
    private fun showPlayer(immediate: Boolean = false) {
        if (wide) { closeQueue(immediate); return }
        if (!lyricsOpen && !queueOpen && depthMotion.value == 0f) return
        lyricsOpen = false; queueOpen = false; lyrics.keepScreenOn = false; close.setLabel("Cerrar reproductor")
        if (immediate) { depthMotion.snap(0f); stripMotion.snap(0f) } else { pageSpring(depthMotion, 0f); pageSpring(stripMotion, 0f) }
        updateEffects(); updateLayers()
    }
    private fun openQueue() {
        if (!wide) { showPage(true); return }
        // Unfolded, the queue slides in over the words' half from the right edge.
        queueOpen = true; pageSpring(stripMotion, 1f); updateEffects(); updateLayers()
    }
    private fun closeQueue(immediate: Boolean = false) {
        if (!wide) { if (queueOpen) showPlayer(immediate); return }
        queueOpen = false
        if (immediate) stripMotion.snap(0f) else pageSpring(stripMotion, 0f)
        updateEffects(); updateLayers()
    }
    private fun openLyrics() {
        // Unfolded, the words are already docked; the button brings them back from the queue.
        if (wide) { closeQueue(); return }
        showPage(false)
    }
    private fun closeLyrics(immediate: Boolean = false) { if (!wide && lyricsOpen) showPlayer(immediate) }
    private fun openOptions() {
        optionsOpen = true; options.visibility = VISIBLE; options.setLyricsOpen(lyricsOpen)
        // The card grows out of the ⋯ button and folds back into it.
        val more = footerButtons.last()
        options.anchor = boundsIn(more, options)
        if (lite) optionsMotion.timing(1f, 200) else optionsMotion.spring(1f, 25f, 240f, 1f)
    }
    private fun closeOptions(immediate: Boolean = false) {
        optionsOpen = false
        if (immediate) optionsMotion.snap(0f) else if (lite) optionsMotion.timing(0f, 180) else optionsMotion.spring(0f, 34f, 340f, 1f)
    }
    /** [view]'s laid-out bounds in [ancestor]'s coordinates, translations included. */
    private fun boundsIn(view: View, ancestor: View): android.graphics.RectF {
        var x = 0f; var y = 0f; var v: View? = view
        while (v != null && v !== ancestor && v !== this) { x += v.left + v.translationX; y += v.top + v.translationY; v = v.parent as? View }
        val ox = if (ancestor === this) 0f else ancestor.left + ancestor.translationX
        val oy = if (ancestor === this) 0f else ancestor.top + ancestor.translationY
        return android.graphics.RectF(x - ox, y - oy, x - ox + view.width, y - oy + view.height)
    }
    /** Navigation owns closing the route; nested player panels consume Back first. */
    fun consumeNavigationBack(): Boolean = when {
        optionsOpen -> { closeOptions(); true }
        lyricsOpen || queueOpen -> { if (wide) closeQueue() else showPlayer(); true }
        else -> false
    }
    fun handleBack(value: Int) {
        if (value == lastBackRequest) return; lastBackRequest = value
        when { optionsOpen -> closeOptions(); lyricsOpen || queueOpen -> if (wide) closeQueue() else showPlayer(); expanded -> closePlayer() }
    }
    /** The words render while any of them can be seen, including mid-slide. */
    private fun computeWordsLive() = expanded && if (wide) (!queueOpen || stripMotion.value < 0.999f)
        else (lyricsOpen || depthMotion.value > 0.001f) && (!queueOpen || stripMotion.value < 0.999f)
    private fun updateEffects() {
        val enabled = isAttachedToWindow && windowVisibility == VISIBLE && expanded && model.optBoolean("effects") && !lite
        // Deep in the page the halo shrinks onto the header disc, as the karaoke screen always had it.
        val meshEnabled = enabled && mesh != null && model.optString("spectrumTheme") == "aurora" && !deep
        mesh?.visibility = if (meshEnabled) VISIBLE else INVISIBLE
        mesh?.state(meshEnabled, playing)
        spectrum.setSpectrumTheme(model.optString("spectrumTheme", "aurora")); spectrum.setSpectrumEnabled(enabled && !meshEnabled)
        spectrum.setSpectrumPlaying(playing); spectrum.setRenderDelayMs(model.optInt("spectrumDelay"))
        spectrum.setParticleIntensity(if (model.optString("spectrumTheme") == "aurora") 0.42f else 0.62f)
        lens.setEnabled(enabled && model.optString("spectrumTheme") == "refractionVeil")
        lens.setPlaying(playing)
        wordsLive = computeWordsLive()
        lyrics.setActive(isAttachedToWindow && windowVisibility == VISIBLE && wordsLive)
        lyrics.keepScreenOn = wordsLive && (wide || lyricsOpen)
        // One loud layer at a time: beside the words the disc's halo runs quieter.
        spectrum.setIntensity(if (wide) 0.6f else 1f)
        val wordsVisible = expanded && if (wide) !queueOpen else lyricsOpen
        lyricsButton.selected(wordsVisible)
        queueButton.selected(expanded && queueOpen)
        if (wordsVisible != reportedWords) { reportedWords = wordsVisible; action("lyricsState", mapOf("visible" to wordsVisible)) }
        updateSpectrumAnchor()
    }
    private fun updateSpectrumAnchor() {
        if (screenW <= 0f || screenH <= 0f) return
        val compact = deep
        val size = if (compact) head.disc else art.rest
        val x = if (compact) head.discX else art.restX
        val y = if (compact) head.discY else art.restY
        val anchor = PageAnchor(compact, size, x, y)
        if (spectrumAnchor == anchor) return
        spectrumAnchor = anchor
        spectrum.setCompact(compact); spectrum.setArtworkSize(size)
        spectrum.setFocusX(((x + size * .5f) / screenW).coerceIn(0f, 1f))
        spectrum.setFocusY(((y + size * .5f) / screenH).coerceIn(if (compact) 0f else .24f, .78f))
    }
    private fun frame(view: View, x: Float, y: Float, w: Float, h: Float) {
        val wi = dp(w.coerceAtLeast(0f)).toInt(); val hi = dp(h.coerceAtLeast(0f)).toInt()
        if (view.measuredWidth != wi || view.measuredHeight != hi || view.isLayoutRequested)
            view.measure(MeasureSpec.makeMeasureSpec(wi, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hi, MeasureSpec.EXACTLY))
        val left = dp(x).toInt(); val top = dp(y).toInt(); view.layout(left, top, left + wi, top + hi)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); renderTransition() }
    private fun renderTransition() {
        if (width == 0 || height == 0) return
        val w = width / resources.displayMetrics.density; val h = height / resources.displayMetrics.density
        listOfNotNull(base, backdrop, mesh, spectrum, scrim, sheen, content, options).forEach { frame(it, 0f, 0f, w, h) }
        val tint = ColorUtils.blendARGB(c("surface"), c("background"), FullPlayerMotion.range(p, 0f, 0.12f))
        base.setBackgroundColor(tint)
        sheen.alpha = 1f - FullPlayerMotion.range(p, 0f, 0.18f)
        val bgP = when { p < 0.64f -> 0f; p < 0.9f -> FullPlayerMotion.range(p, 0.64f, 0.9f) * 0.68f; else -> FullPlayerMotion.mix(0.68f, 1f, FullPlayerMotion.range(p, 0.9f, 1f)) }
        backdrop.alpha = bgP * if (p < 0.35f) p / 0.35f * 0.2f else 0.2f + (p - 0.35f) / 0.65f * 0.8f
        bgAlpha = bgP
        val psychedelic = model.optString("spectrumTheme") == "aurora"
        val scrimMid = if (psychedelic) 0.44f else 0.32f
        val scrimEnd = if (psychedelic) 0.60f else 0.46f
        scrim.setBackgroundColor(0xff05040b.toInt())
        scrimBase = if (p < 0.9f) FullPlayerMotion.range(p, 0.64f, 0.9f) * scrimMid else FullPlayerMotion.mix(scrimMid, scrimEnd, FullPlayerMotion.range(p, 0.9f, 1f))
        val wasWide = wide
        wide = FullPlayerMotion.wide(screenW, screenH)
        if (wasWide != wide) dock()
        val lowerW = if (wide) FullPlayerMotion.wideLayout(screenW, screenH, topInset, bottomInset, 0f).controlsW else (w - 68).coerceAtLeast(0f)
        lower.measure(MeasureSpec.makeMeasureSpec(dp(lowerW).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val lowerH = lower.measuredHeight / resources.displayMetrics.density
        val columns = if (wide) FullPlayerMotion.wideLayout(screenW, screenH, topInset, bottomInset, lowerH) else null
        val size = columns?.art ?: FullPlayerMotion.artworkSize(screenW, screenH, topInset, bottomInset)
        val artTop = columns?.artY ?: FullPlayerMotion.artworkTop(topInset)
        val artLeft = columns?.artX ?: (screenW - size) / 2f
        val artP = FullPlayerMotion.artworkProgress(p)
        val s = FullPlayerMotion.mix(48f, size, artP)
        val collapsedH = if (p == 0f) h else miniH
        val coverY = (collapsedH - 48) / 2f
        // A fully round mini (the unfolded pill) keeps its cover concentric with the end cap, as a disc.
        val pill = miniRadius * 2f >= miniH - 0.5f
        val restX = if (pill) coverY else 10f
        // Arriving, the cover starts at the centre of the disc and slides to its slot as the bar opens.
        val coverT = MiniIntro.cover(intro)
        val coverX = FullPlayerMotion.mix((w - 48f) / 2f, restX, coverT)
        val fx = FullPlayerMotion.mix(coverX, artLeft, artP); val fy = FullPlayerMotion.mix(coverY, artTop, artP)
        frame(artwork, fx, fy, s, s)
        artwork.discAmount = maxOf(FullPlayerMotion.range(p, 0.55f, 1f), if (pill) 1f - p else 0f, 1f - coverT)
        val settle = when { p < 0.9f -> 1f; p < 0.97f -> 1f + FullPlayerMotion.range(p, 0.9f, 0.97f) * 0.018f; else -> 1.018f - FullPlayerMotion.range(p, 0.97f, 1f) * 0.018f }
        lens.setAmount(artwork.discAmount)
        art = PageArt(fx, fy, s, settle, size, artLeft, artTop)
        frame(header, 34f, FullPlayerMotion.headerAnchor(topInset) - 10, (w - 68).coerceAtLeast(0f), 58f)
        // Wide: the controls sit under the disc as one block; narrow: they rest on the gesture inset.
        val lowerTop = minOf(h - maxOf(bottomInset + 8, 26f) - lowerH, columns?.controlsY ?: Float.MAX_VALUE)
        frame(lower, columns?.controlsX ?: 34f, lowerTop, lowerW, lowerH)
        frame(mini, 0f, 0f, w, collapsedH); mini.setExpansion(p)
        mini.visibility = if (blocked || p >= 0.38f) INVISIBLE else VISIBLE
        mini.isEnabled = !expanded
        val anchorTop = FullPlayerMotion.headerAnchor(topInset)
        val discY = anchorTop + 22f
        val stageTop = discY + HEAD_DISC + 14f
        if (columns == null) {
            // The page's middle band runs from under the header to the top of the progress bar, which never moves.
            val stageBottom = lowerTop + progressView.top / resources.displayMetrics.density - 2f
            head = PageHead(EDGE, discY, HEAD_DISC, stageTop, stageBottom, 34f, lowerTop, 0f)
            frame(lyrics, 0f, stageTop, w, stageBottom - stageTop)
            frame(queue, 0f, stageTop, w, stageBottom - stageTop)
        } else {
            head = PageHead(EDGE, discY, HEAD_DISC, columns.stageY, columns.stageY + columns.stageH, columns.controlsX, lowerTop, columns.stageX)
            // The queue swaps in for the words, in the same half.
            frame(lyrics, columns.stageX, columns.stageY, columns.stageW, columns.stageH)
            frame(queue, columns.stageX + 8f, columns.stageY, columns.stageW - 8f, h - columns.stageY)
        }
        updateSpectrumAnchor()
        lyrics.setInsets(topInset, bottomInset); options.bottomInset = bottomInset
        invalidateOutline(); updateLayers()
    }
    private fun updateLayers() {
        val density = resources.displayMetrics.density
        val w = width / density
        val d = if (wide) 0f else depthMotion.value
        val dc = d.coerceIn(0f, 1f)
        val strip = stripMotion.value
        val recede = 1f - 0.05f * optionsMotion.value.coerceIn(0f, 1f)
        val nowDeep = !wide && depthMotion.value > 0.5f
        if (nowDeep != deep || computeWordsLive() != wordsLive) { deep = nowDeep; updateEffects() }
        // Ambience: the halo dips out mid-move while it trades the big disc for the header disc.
        val dip = if (wide) 1f else kotlin.math.abs(1f - 2f * dc)
        spectrum.alpha = bgAlpha * dip; mesh?.alpha = bgAlpha * dip
        scrim.alpha = (scrimBase + 0.16f * dc * FullPlayerMotion.range(p, 0.64f, 1f)).coerceIn(0f, 1f)
        val enter = FullPlayerMotion.range(p, 0.75f, 1f)
        content.alpha = enter
        content.translationY = dp(24f) * (1 - enter)
        content.visibility = if (p <= 0.75f) INVISIBLE else VISIBLE
        content.scaleX = recede; content.scaleY = recede
        contextTitle.alpha = 0.42f * (1f - dc)
        // The disc shrinks into the page's header instead of hiding; its frame stays put, only its transform moves.
        val a = art
        if (a.size > 0f) {
            val shown = FullPlayerMotion.mix(a.size, head.disc, d)
            artwork.scaleX = a.settle * (if (p > 0.9f) coverScale.value else 1f) * (shown / a.size) * recede; artwork.scaleY = artwork.scaleX
            artwork.translationX = dp((FullPlayerMotion.mix(a.x, head.discX, d) - a.x - (a.size - shown) / 2f))
            artwork.translationY = dp((FullPlayerMotion.mix(a.y, head.discY, d) - a.y - (a.size - shown) / 2f))
        }
        artwork.visibility = VISIBLE
        if (!wide && titleRow.height > 0) {
            // Title and artist ride beside the header disc.
            val rowH = titleRow.height / density
            val tx = head.discX + head.disc + 16f; val ty = head.discY + (head.disc - rowH * HEAD_TITLE_SCALE) / 2f
            titleRow.pivotX = 0f; titleRow.pivotY = 0f
            titleRow.scaleX = FullPlayerMotion.mix(1f, HEAD_TITLE_SCALE, d); titleRow.scaleY = titleRow.scaleX
            titleRow.translationX = dp((tx - (head.lowerX + titleRow.left / density)) * d)
            titleRow.translationY = dp((ty - (head.lowerTop + titleRow.top / density)) * d)
            preview.alpha = 1f - FullPlayerMotion.range(dc, 0f, 0.35f)
            preview.isClickable = !pageOpen
        } else {
            titleRow.scaleX = 1f; titleRow.scaleY = 1f; titleRow.translationX = 0f; titleRow.translationY = 0f; preview.alpha = 1f
        }
        if (wide) {
            // Docked words arrive with the rest of the scene and step aside, leftward, as the queue slides in from the edge.
            val shown = enter * (1f - FullPlayerMotion.range(strip, 0f, 0.6f))
            lyrics.alpha = shown; lyrics.translationY = dp(24f) * (1 - enter); lyrics.translationX = -dp(40f) * strip
            lyrics.scaleX = recede; lyrics.scaleY = recede
            lyrics.visibility = if (shown > 0.001f) VISIBLE else INVISIBLE
            queue.alpha = 1f; queue.translationY = 0f; queue.translationX = dp(w - head.stageX) * (1f - strip)
            queue.scaleX = recede; queue.scaleY = recede
            queue.visibility = if (queueOpen || strip > 0.001f) VISIBLE else GONE
        } else {
            // The words grow out of the preview phrase: scaled to its size and centred on it at depth 0.
            val stageH = head.stageBottom - head.stageTop
            val focus = stageH * KARAOKE_FOCUS
            val previewY = head.lowerTop + preview.top / density + PREVIEW_LINE_CENTRE
            lyrics.pivotX = dp(w / 2f); lyrics.pivotY = dp(focus)
            lyrics.scaleX = FullPlayerMotion.mix(PREVIEW_SCALE, 1f, d) * recede; lyrics.scaleY = lyrics.scaleX
            lyrics.translationY = dp((previewY - (head.stageTop + focus)) * (1f - d))
            lyrics.translationX = -dp(w) * strip
            // The phrase hands over to the words: it fades first, they settle in once the header has cleared.
            lyrics.alpha = FullPlayerMotion.range(dc, 0.35f, 0.85f)
            lyrics.visibility = if (depthMotion.value > 0.001f && strip < 0.999f) VISIBLE else GONE
            // The queue is the page's right half: it slides in from the edge as the words slide out.
            queue.translationX = dp(w) * (1f - strip); queue.translationY = 0f
            queue.alpha = FullPlayerMotion.range(dc, 0f, 0.4f)
            queue.scaleX = recede; queue.scaleY = recede
            queue.visibility = if (depthMotion.value > 0.001f && strip > 0.001f) VISIBLE else GONE
        }
        footer.invalidate()
        options.visibility = if (optionsOpen || optionsMotion.value > 0.001f) VISIBLE else GONE
        options.setProgress(optionsMotion.value)
    }
    /** A vertical drag opens and dismisses (the progress scrubber claims its own drags first). */
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (optionsOpen || blocked) return false
        if (pageOpen) return interceptPage(event)
        if (lyricsOpen || queueOpen) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.rawX; touchDownY = event.rawY; gestureStart = p; dragging = false; pageDrag = 0
                // Unfolded, vertical drags on the words scroll them instead of dismissing the player.
                rejectingGesture = wide && expanded && event.x > width / 2f
                velocity?.recycle(); velocity = VelocityTracker.obtain(); velocity?.addMovement(event)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - touchDownX) / resources.displayMetrics.density
                val dy = (event.rawY - touchDownY) / resources.displayMetrics.density
                if (abs(dx) > 20f) rejectingGesture = true
                // Pushing the disc up pulls the page under it into view, following the finger.
                if (expanded && !wide && !rejectingGesture && dy < -10f && abs(dy) >= abs(dx)) {
                    pageDrag = DRAG_DEPTH; dragFrom = depthMotion.value; depthMotion.cancel(); stripMotion.snap(0f)
                    parent.requestDisallowInterceptTouchEvent(true); return true
                }
                val claims = abs(dy) > 10f && abs(dy) >= abs(dx) && (if (expanded) dy > 0 else dy < 0)
                if (!rejectingGesture && claims) {
                    dragging = true; transition.cancel(); parent.requestDisallowInterceptTouchEvent(true); return true
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> { velocity?.recycle(); velocity = null }
        }
        return false
    }
    /**
     * On the page: a sideways swipe across the middle band slides between words and queue, and pulling the header
     * down folds the page back into the disc. Vertical drags in the band stay with the words and the queue.
     */
    private fun interceptPage(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.rawX; touchDownY = event.rawY; pageDrag = 0
                val y = event.y / density
                pageZone = when { y < head.stageTop -> ZONE_HEADER; y < head.stageBottom -> ZONE_BAND; else -> 0 }
                velocity?.recycle(); velocity = VelocityTracker.obtain(); velocity?.addMovement(event)
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(event)
                val dx = (event.rawX - touchDownX) / density
                val dy = (event.rawY - touchDownY) / density
                if (pageZone == ZONE_BAND && abs(dx) > 16f && abs(dx) > abs(dy) * 1.5f) {
                    pageDrag = DRAG_STRIP; dragFrom = stripMotion.value; stripMotion.cancel()
                } else if (pageZone == ZONE_HEADER && dy > 10f && abs(dy) >= abs(dx)) {
                    pageDrag = DRAG_DEPTH; dragFrom = depthMotion.value; depthMotion.cancel()
                }
                if (pageDrag != 0) { parent.requestDisallowInterceptTouchEvent(true); return true }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> { if (pageDrag == 0) { velocity?.recycle(); velocity = null } }
        }
        return false
    }
    private fun pageDragEvent(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        velocity?.addMovement(event)
        val dx = (event.rawX - touchDownX) / density
        val dy = (event.rawY - touchDownY) / density
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (pageDrag == DRAG_DEPTH) depthMotion.snap((dragFrom - dy / PAGE_TRAVEL).coerceIn(0f, 1f))
                else stripMotion.snap((dragFrom - dx / (width / density).coerceAtLeast(1f)).coerceIn(0f, 1f))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.computeCurrentVelocity(1000)
                val vx = (velocity?.xVelocity ?: 0f) / density; val vy = (velocity?.yVelocity ?: 0f) / density
                val cancel = event.actionMasked == MotionEvent.ACTION_CANCEL
                if (pageDrag == DRAG_DEPTH) {
                    val open = when { cancel -> dragFrom > 0.5f; vy < -700f -> true; vy > 700f -> false; else -> depthMotion.value > 0.5f }
                    if (open) showPage(queueOpen && stripMotion.value > 0.5f) else showPlayer()
                } else {
                    val queueSide = when { cancel -> dragFrom > 0.5f; vx < -700f -> true; vx > 700f -> false; else -> stripMotion.value > 0.5f }
                    showPage(queueSide)
                }
                pageDrag = 0; velocity?.recycle(); velocity = null; parent.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pageDrag != 0) return pageDragEvent(event)
        if (optionsOpen || blocked) return super.onTouchEvent(event)
        // The page's blank header owns a stream too, so pulling it down works from anywhere above the words.
        if (pageOpen) { interceptPage(event); return true }
        if (lyricsOpen || queueOpen) return super.onTouchEvent(event)
        if (!dragging) {
            // Blank artwork/background also owns a stream, so its swipe can dismiss.
            if (event.actionMasked == MotionEvent.ACTION_MOVE) onInterceptTouchEvent(event)
            if (pageDrag != 0) return true
            if (!dragging) {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    velocity?.recycle(); velocity = null
                }
                return true
            }
        }
        velocity?.addMovement(event)
        val dx = (event.rawX - touchDownX) / resources.displayMetrics.density
        val dy = (event.rawY - touchDownY) / resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val travel = if (expanded) screenH - miniBottom else maxOf(240f, screenH - miniBottom - miniH)
                val next = gestureStart - dy / travel
                transition.snap(next.coerceIn(0f, 1f))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.computeCurrentVelocity(1000)
                val density = resources.displayMetrics.density
                val target = when {
                    event.actionMasked == MotionEvent.ACTION_CANCEL -> expanded
                    expanded -> !FullPlayerMotion.dismiss(dy, (velocity?.yVelocity ?: 0f) / density)
                    else -> FullPlayerMotion.expand(dy, (velocity?.yVelocity ?: 0f) / density)
                }
                dragging = false; velocity?.recycle(); velocity = null; parent.requestDisallowInterceptTouchEvent(false)
                if (target == expanded) {
                    if (target) transition.spring(1f, 26f, 340f, 0.5f)
                    else transition.curve(0f, 320, FullPlayerMotion.decelerated)
                } else { setExpanded(target); action(if (target) "open" else "close") }
            }
        }
        return true
    }
    private fun updateClock() {
        val shouldRun = isAttachedToWindow && windowVisibility == VISIBLE && visualPlaying && !lite
        if (shouldRun && !frameRunning) { frameRunning = true; lastFrame = 0; Choreographer.getInstance().postFrameCallback(this) }
        else if (!shouldRun) { frameRunning = false; lastFrame = 0; Choreographer.getInstance().removeFrameCallback(this) }
    }
    override fun doFrame(time: Long) {
        if (!frameRunning) return
        if (lastFrame > 0) spin = (spin + (time - lastFrame) / 1_000_000f * 360f / 60000f) % 360f
        lastFrame = time; artwork.image.rotation = spin
        Choreographer.getInstance().postFrameCallback(this)
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); updateClock(); updateEffects() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); if (initialized) { updateClock();updateEffects() } }
    override fun onDetachedFromWindow() {
        frameRunning = false; Choreographer.getInstance().removeFrameCallback(this); removeCallbacks(finishHold)
        listOf(transition, coverScale, depthMotion, stripMotion, optionsMotion, colorMotion).forEach { it.cancel() }
        velocity?.recycle(); velocity = null; mesh?.state(false,false);lyrics.setActive(false);spectrum.setSpectrumEnabled(false); lens.release()
        super.onDetachedFromWindow()
    }
}

/** The disc's own frame this pass (x, y, size, settle) and where it rests fully open. All dp. */
private data class PageArt(val x: Float = 0f, val y: Float = 0f, val size: Float = 0f, val settle: Float = 1f,
    val rest: Float = 0f, val restX: Float = 0f, val restY: Float = 0f)
/** The page's header disc and middle band, plus where the controls block sits. All dp. */
private data class PageHead(val discX: Float = 28f, val discY: Float = 0f, val disc: Float = 72f,
    val stageTop: Float = 0f, val stageBottom: Float = 0f, val lowerX: Float = 34f, val lowerTop: Float = 0f, val stageX: Float = 0f)
private data class PageAnchor(val compact: Boolean, val size: Float, val x: Float, val y: Float)
private const val EDGE = 28f
private const val HEAD_DISC = 72f
private const val HEAD_TITLE_SCALE = 0.78f
/** Preview phrase (19sp) over karaoke words (26sp). */
private const val PREVIEW_SCALE = 0.73f
/** Centre of the preview's current line inside PlayerPreview: 5dp margin + half its 46dp box. */
private const val PREVIEW_LINE_CENTRE = 28f
/** KaraokeView holds its focused stanza at 42% of its height. */
private const val KARAOKE_FOCUS = 0.42f
private const val DRAG_DEPTH = 1
private const val DRAG_STRIP = 2
private const val ZONE_HEADER = 1
private const val ZONE_BAND = 2
/** How far a finger travels to carry the page from the disc to the words. */
private const val PAGE_TRAVEL = 320f
