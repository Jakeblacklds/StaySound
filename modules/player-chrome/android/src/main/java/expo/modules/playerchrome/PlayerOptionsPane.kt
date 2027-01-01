package expo.modules.playerchrome

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONObject

internal class PlayerOptionsPane(context: Context, private val send: (String, Map<String, Any>) -> Unit, private val close: () -> Unit) : FrameLayout(context) {
    private val scrim = View(context).apply { setBackgroundColor(0x85000000.toInt()); setOnClickListener { close() } }
    private val sheet = object : LinearLayout(context) {
        // Hardware clips to the morphing outline; a software canvas (previews, software layers) needs the same shape by hand.
        override fun draw(canvas: android.graphics.Canvas) {
            if (canvas.isHardwareAccelerated || anchor == null) { super.draw(canvas); return }
            val (rect, radius) = revealShape(this)
            canvas.save(); canvas.clipPath(android.graphics.Path().apply { addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW) })
            super.draw(canvas); canvas.restore()
        }
    }.apply { orientation = LinearLayout.VERTICAL; clipToOutline = true; elevation = dp(24f) }
    private val handlePill = View(context).apply { background = roundSurface(0x55ffffff, dp(2f)) }
    private val scroll = ScrollView(context).apply { isFillViewport = false; isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER }
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var model = JSONObject()
    private var palette = emptyMap<String, String>()
    private var lyricsOpen = false
    private var progress = 0f
    var bottomInset = 0f
    private var lastKey = ""
    private var downY = 0f
    private var velocity: android.view.VelocityTracker? = null
    private val drag = ChromeMotion(0f) { sheet.translationY = it }
    private val handle = FrameLayout(context)
    /**
     * Where the card grows from and folds back into (the ⋯ button), in this view's pixels. The card's outline is a
     * rounded rect that morphs from this rect to the whole card, so it never pops in from nowhere.
     */
    var anchor: android.graphics.RectF? = null
        set(value) { field = value; drag.snap(0f) }
    private var playlistSheet: StaySheet? = null
    init {
        addView(scrim, LayoutParams(-1, -1)); addView(sheet)
        sheet.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                val (rect, radius) = revealShape(view)
                outline.setRoundRect(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt(), radius)
            }
        }
        handle.addView(handlePill, LayoutParams(px(36), px(4), Gravity.CENTER))
        sheet.addView(handle, LinearLayout.LayoutParams(-1, px(26)))
        scroll.addView(body); sheet.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downY = event.rawY; drag.cancel(); velocity?.recycle(); velocity=android.view.VelocityTracker.obtain(); velocity?.addMovement(event) }
                android.view.MotionEvent.ACTION_MOVE -> { velocity?.addMovement(event); drag.snap((event.rawY - downY).coerceAtLeast(0f)) }
                android.view.MotionEvent.ACTION_UP -> {
                    velocity?.addMovement(event); velocity?.computeCurrentVelocity(1000)
                    if (event.rawY-downY>dp(80f) || (velocity?.yVelocity ?: 0f)>dp(500f)) close() else drag.spring(0f,22f,180f,.7f)
                    velocity?.recycle(); velocity=null
                }
                android.view.MotionEvent.ACTION_CANCEL -> { drag.spring(0f,22f,180f,.7f); velocity?.recycle(); velocity=null }
            }; true
        }
    }
    private var delay: StaySlider? = null
    private var delayText: android.widget.TextView? = null
    private fun kitPalette() = StayPalette(androidx.core.graphics.ColorUtils.setAlphaComponent(sheetSurface(), 255), primaryInk(), secondaryInk(), accentInk(), isDark)
    fun setModel(value: JSONObject) {
        model = value; rebuild()
        // The slider outlives its own changes, so it is moved rather than rebuilt under the finger.
        delay?.let { it.set(value.optInt("spectrumDelay")); delayText?.text = "${it.value} ms" }
    }
    fun setPalette(value: Map<String, String>) { palette = value; lastKey = ""; rebuild() }
    fun setLyricsOpen(value: Boolean) { lyricsOpen = value; rebuild() }
    private val isDark get() = model.optBoolean("dark", true)
    private fun sheetSurface(): Int = palette["optionsSurface"]?.takeIf { it.isNotBlank() }?.let { playerColor(it) }
        ?: if (isDark) 0xf018181e.toInt() else 0xfcfcfdfe.toInt()
    private fun primaryInk(): Int = palette["optionsText"]?.takeIf { it.isNotBlank() }?.let { playerColor(it) }
        ?: if (isDark) Color.WHITE else 0xff0b0b0c.toInt()
    private fun secondaryInk(): Int = palette["optionsSecondary"]?.takeIf { it.isNotBlank() }?.let { playerColor(it) }
        ?: alphaColor(primaryInk(), 0.67f)
    private fun accentInk(): Int {
        val raw = palette["optionsAccent"]?.takeIf { it.isNotBlank() }?.let { playerColor(it) }
            ?: playerColor(palette["accent"].orEmpty())
        return stayReadableAccent(raw, sheetSurface(), isDark)
    }
    private fun text(value: String, size: Float = 14f, bold: Boolean = false) = context.playerText(size, if (bold) 700 else 500).apply { text = value; setTextColor(primaryInk()) }
    private fun label(title: String, value: String = ""): android.widget.TextView {
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(20), px(20), px(20), px(10)) }
        row.addView(text(title, 15f, true), LinearLayout.LayoutParams(0, -2, 1f))
        val side = text(value, 14f).apply { setTextColor(secondaryInk()) }
        row.addView(side); body.addView(row)
        return side
    }
    private fun option(name: String, icon: String, action: String) {
        val accent = accentInk()
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(px(20), 0, px(20), 0); minimumHeight = px(56); isFocusable = true
            foreground = stayRipple(accent, dp(12f), isDark)
        }
        row.addView(PlayerIcon(context, icon, 24f).apply { ink = primaryInk() }, LinearLayout.LayoutParams(px(24), px(24)))
        row.addView(text(name, 16f), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = px(16) })
        row.setOnClickListener {
            val trackId = model.optJSONObject("track")?.optString("id").orEmpty()
            close()
            postDelayed({ if (action == "playlist") showPlaylists(trackId) else send(action, mapOf("trackId" to trackId)) }, 280)
        }
        body.addView(row)
    }
    // The sheet rebuilds its rows when the model changes. Keep the preceding selection
    // so only the chips that changed move, even when a new row replaces the old one.
    private val chipSelections = mutableMapOf<String, Boolean>()
    private fun chip(label: String, selected: Boolean, icon: String? = null, action: () -> Unit): View = LinearLayout(context).apply {
        val accent = accentInk()
        val ink = primaryInk()
        gravity = Gravity.CENTER; minimumHeight = px(40); setPadding(px(10), px(8), px(10), px(8)); isFocusable = true
        val color = if (selected) accent else alphaColor(ink, 0.82f)
        if (icon != null) {
            val previous = chipSelections.put(label, selected)
            val target = if (selected) 1f else 0f
            val mark = PlayerIcon(context, icon, 18f).apply { this.ink = color; state = target }
            addView(mark, LinearLayout.LayoutParams(px(20), px(24)).apply { rightMargin = px(6) })
            if (previous != null && previous != selected && this@PlayerOptionsPane.isShown) {
                mark.state = 1f - target
                ChromeMotion(mark.state) { mark.state = it }.spring(target, if (selected) 17f else 27f, 300f, 1f)
            }
        }
        addView(text(label,13f,true).apply { setTextColor(color) })
        background = roundSurface(if (selected) alphaColor(accent, if (isDark) 0.16f else 0.11f) else Color.TRANSPARENT, dp(20f)).apply {
            setStroke(px(1), if (selected) accent else alphaColor(ink, if (isDark) 0.16f else 0.14f))
        }
        foreground = stayRipple(accent, dp(20f), isDark)
        isSelected = selected; setOnClickListener { action() }
    }
    private fun rebuild() {
        val track = model.optJSONObject("track") ?: JSONObject()
        val key = track.toString() + model.optString("spectrumTheme") + model.optString("sources") + model.optBoolean("effects") + lyricsOpen + model.optBoolean("dark") + model.optBoolean("nearby")
        if (lastKey == key) return
        lastKey = key; delay = null; delayText = null
        val scrollY = scroll.scrollY; body.removeAllViews()
        scrim.setBackgroundColor(if (isDark) 0x85000000.toInt() else 0x52000000)
        handlePill.background = roundSurface(if (isDark) 0x55ffffff else 0x28000000, dp(2f))
        val surface = sheetSurface()
        sheet.background = GradientDrawable().apply {
            setColor(alphaColor(surface, if (isDark) 0.95f else 0.98f))
            cornerRadius = dp(CARD_RADIUS)
        }
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(20), 0, px(20), px(16)) }
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = roundSurface(alphaColor(accentInk(), 0.12f), dp(12f)) }
        header.addView(image, LinearLayout.LayoutParams(px(52), px(52)))
        com.bumptech.glide.Glide.with(context).load(track.optString("artwork").ifEmpty { null }).let { request ->
            val cover = StayCoverDrawable(StayCover.seed(track.optString("title"), track.optString("artist")), dp(12f))
            request.placeholder(cover).error(cover).into(image)
        }
        val meta = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        meta.addView(text(track.optString("title"), 16f, true)); meta.addView(text(track.optString("artist"), 13f).apply { setTextColor(secondaryInk()) })
        header.addView(meta, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = px(14) }); body.addView(header)
        if (lyricsOpen) option("Buscar letras de nuevo", "refresh", "refreshLyrics")
        option("Ir al artista", "account-music", "artist")
        option("Ir al álbum", "album", "album")
        option("Agregar a playlist", "playlist-plus", "playlist")
        option("Ecualizador", "equalizer", "equalizer")
        option("Compartir canción", "share-variant", "share")
        if (model.optBoolean("effects")) {
            label("Estilo del espectro")
            val values = listOf("aurora" to "Psicodelia", "columns" to "Escenario", "caustics" to "Waveform", "refractionVeil" to "Refracción")
            values.chunked(2).forEach { pair ->
                val row = LinearLayout(context).apply { setPadding(px(20), px(4), px(20), px(4)) }
                pair.forEach { (id, title) -> row.addView(chip(title, model.optString("spectrumTheme") == id, mapOf("aurora" to "blur", "columns" to "spotlight-beam", "caustics" to "sine-wave", "refractionVeil" to "diamond-stone")[id]) { send("spectrumTheme", mapOf("value" to id)) }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(3), 0, px(3), 0) }) }
                body.addView(row)
            }
            delayText = label("Retraso del espectro", "${model.optInt("spectrumDelay")} ms")
            delay = StaySlider(context, kitPalette(), 650, 10, model.optInt("spectrumDelay"), { "$it milisegundos" }) { value, _ ->
                delayText?.text = "$value ms"; send("spectrumDelay", mapOf("value" to value))
            }
            body.addView(delay, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = px(10); rightMargin = px(10) })
        }
        val sources = model.optJSONArray("sources") ?: org.json.JSONArray()
        label("Fuentes de letras")
        listOf("lrc-red" to "lrc.red", "apple" to "Apple Music", "lyricsplus" to "LyricsPlus", "musixmatch" to "Musixmatch", "spotify" to "Spotify", "lrclib" to "LRCLIB").chunked(2).forEach { pair ->
            val row = LinearLayout(context).apply { setPadding(px(20), px(4), px(20), px(4)) }
            pair.forEach { (id, name) ->
                val selected = (0 until sources.length()).any { sources.optString(it) == id }
                row.addView(chip(name, selected, "check-circle") { send("source", mapOf("id" to id, "enabled" to !selected)) }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(3), 0, px(3), 0) })
            }; body.addView(row)
        }
        body.setPadding(0, 0, 0, px(16))
        requestLayout(); scroll.post { scroll.scrollTo(0, scrollY) }
    }
    private fun showPlaylists(trackId: String) {
        val entries=model.optJSONArray("playlists") ?: org.json.JSONArray()
        playlistSheet?.dispose()
        playlistSheet = StaySheet.addToPlaylist(context, kitPalette(), (0 until entries.length()).map { entries.getJSONObject(it).let { p -> p.optString("id") to p.optString("name") } },
            "Agregar a playlist", "Nueva playlist", "Nombre de la playlist", "Crear", "Cerrar",
            { send("playlistAdd", mapOf("id" to it, "trackId" to trackId)) }) { send("playlistCreate", mapOf("name" to it, "trackId" to trackId)) }
    }
    override fun onDetachedFromWindow() { drag.cancel(); velocity?.recycle(); velocity=null; playlistSheet?.dispose(); playlistSheet=null; super.onDetachedFromWindow() }
    /** The card's visible shape at the current progress, in its own coordinates: the anchor's pill growing into the card. */
    private fun revealShape(view: View): Pair<android.graphics.RectF, Float> {
        val full = android.graphics.RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
        val a = anchor ?: return full to dp(CARD_RADIUS)
        val from = android.graphics.RectF(a.left - view.left, a.top - view.top - view.translationY, a.right - view.left, a.bottom - view.top - view.translationY)
        val r = progress.coerceIn(0f, 1f)
        fun mix(x: Float, y: Float) = x + (y - x) * r
        return android.graphics.RectF(mix(from.left, full.left), mix(from.top, full.top), mix(from.right, full.right), mix(from.bottom, full.bottom)) to
            mix(from.height() / 2f, dp(CARD_RADIUS))
    }
    fun setProgress(value: Float) {
        progress = value
        val p = value.coerceIn(0f, 1f)
        fun range(a: Float, b: Float) = ((p - a) / (b - a)).coerceIn(0f, 1f)
        scrim.alpha = p
        if (anchor == null) { sheet.translationY = height * 0.82f * (1 - value); return }
        // The button's disc stretches into the card first; the rows settle in once there is room for them.
        sheet.translationY = drag.value
        sheet.alpha = range(0f, 0.1f)
        val content = range(0.45f, 1f)
        handle.alpha = content; scroll.alpha = content; scroll.translationY = dp(10f) * (1f - range(0.4f, 1f))
        sheet.invalidateOutline(); sheet.invalidate()
    }
    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, h)
        // Unfolded, the sheet keeps phone proportions instead of stretching edge to edge.
        // A floating card with the page's margin all round, so it reads as part of the player, not a system sheet.
        sheet.measure(MeasureSpec.makeMeasureSpec(minOf(measuredWidth - px(CARD_MARGIN.toInt() * 2), px(SHEET_MAX_WIDTH)), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((measuredHeight * 0.82f).toInt() - px(CARD_MARGIN.toInt()), MeasureSpec.AT_MOST))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val left = (width - sheet.measuredWidth) / 2
        val bottom = height - dp(bottomInset + CARD_MARGIN).toInt()
        scrim.layout(0, 0, width, height); sheet.layout(left, bottom - sheet.measuredHeight, left + sheet.measuredWidth, bottom); setProgress(progress)
    }
}

private const val SHEET_MAX_WIDTH = 560
private const val CARD_MARGIN = 12f
private const val CARD_RADIUS = 28f
