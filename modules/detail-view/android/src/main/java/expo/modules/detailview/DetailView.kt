package expo.modules.detailview

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.playerchrome.StayCover
import expo.modules.playerchrome.StayEmpty
import expo.modules.playerchrome.StayFlight
import expo.modules.playerchrome.StayHero
import expo.modules.playerchrome.StayIconView
import expo.modules.playerchrome.StaySleeveView
import expo.modules.playerchrome.StayTopBar
import expo.modules.playerchrome.stayLift
import expo.modules.playerchrome.stayMono
import expo.modules.playerchrome.stayStill
import expo.modules.playerchrome.TrackActionsSheet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** A native screen island: no player, catalog persistence, scanner or service is created here. */
class DetailView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val ui = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val style = DetailStyle(ui)
    private val main = Handler(Looper.getMainLooper())
    private var worker: ExecutorService? = null
    private var work: Future<*>? = null
    private var generation = 0
    private var rawCatalog = "{}"
    private var rawSelection = "{}"
    private data class Cache(val raw: String, val catalog: DetailCatalog)
    private val cache = ThreadLocal<Cache>()
    private var page: DetailPage? = null
    private var artistInfo = emptyMap<String, String>()
    private var currentTrackId = ""
    private var expanded = false
    private var topInset = 0
    private var bottomInset = style.dp(120)
    private var menu: TrackActionsSheet? = null
    private var scrollState: Parcelable? = null
    private var railState: Parcelable? = null
    private val frame = FrameLayout(ui)
    private val list = RecyclerView(ui)
    private val rows = Rows()
    private val bar = StayTopBar(ui) { emitBack() }
    // Unfolded: the hero stands in its own scrolling pane on the left; the songs and albums fill the rest.
    private val pane = android.widget.ScrollView(ui).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; visibility = GONE }
    private val paneHero by lazy { StayHero(ui).apply { contained = true } }
    private var wide = false
    private var paneWidth = 0
    private val submitWork = Runnable { project() }

    init {
        list.layoutManager = LinearLayoutManager(ui)
        list.adapter = rows; list.itemAnimator = null
        list.clipToPadding = false; list.isVerticalScrollBarEnabled = false
        frame.addView(list, FrameLayout.LayoutParams(-1, -1))
        frame.addView(pane, FrameLayout.LayoutParams(0, -1))
        pane.addView(paneHero, FrameLayout.LayoutParams(-1, -2))
        frame.addView(bar, FrameLayout.LayoutParams(-1, -2))
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() { override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) = followScroll() })
        addView(frame, LayoutParams(-1, -1))
        applyInsets()
    }
    fun setCatalog(value: String) { if (rawCatalog != value) { rawCatalog = value; schedule() } }
    fun setSelection(value: String) {
        if (rawSelection == value) return
        rawSelection = value; page = null; expanded = false; scrollState = null; railState = null
        menu?.dispose(); menu = null
        entered = false; hero()?.renew(); rows.submitList(emptyList()); list.scrollToPosition(0); bar.reveal(0f); schedule()
    }
    fun setArtistInfo(value: Map<String, String>) {
        if (artistInfo == value) return
        artistInfo = value; repaint()
    }
    // Rows rebind on repaint, so the palette eases at ~30 fps rather than every frame.
    private val appearance = expo.modules.playerchrome.AppearanceTween(this, frameMs = 32) { style.colors = it; repaint() }
    fun setAppearance(value: Map<String, String>) = appearance.set(value)
    fun setLabels(value: Map<String, String>) { style.labels = value; repaint() }
    fun setCurrentTrackId(value: String) {
        if (currentTrackId == value) return
        val previous = currentTrackId; currentTrackId = value
        rows.currentList.forEachIndexed { index, row ->
            if (row.track?.id == previous || row.track?.id == value) rows.notifyItemChanged(index, PLAYING)
        }
        pulse()
    }
    private var playing = true
    fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        for (i in 0 until list.childCount) (list.getChildAt(i) as? TrackRow)?.pulse()
        pulse()
    }
    /** The record of an album that is on comes out and turns with the music. */
    private fun pulse() {
        val on = page?.tracks?.any { it.id == currentTrackId } == true
        hero()?.playing(on, on && playing)
    }
    private fun hero(): StayHero? = if (wide) paneHero else (0 until list.childCount).firstNotNullOfOrNull { list.getChildAt(it) as? StayHero }
    private var entered = false
    private fun enter() {
        if (entered || page?.found != true) return
        val hero = hero()?.takeIf { it.isAttachedToWindow && it.width > 0 } ?: return
        entered = true; hero.enter(list); pulse()
    }
    private fun followScroll() {
        if (wide) return
        val hero = hero()
        if (hero == null) { bar.reveal(if (list.canScrollVertically(-1)) 1f else 0f); return }
        val offset = -hero.top.toFloat(); hero.scrolled(offset)
        bar.reveal((offset + bar.barHeight - hero.titleBottom) / style.dp(36))
    }
    fun setTopInset(value: Double) { topInset = style.dp(value.toInt().coerceAtLeast(0)); applyInsets() }
    fun setBottomInset(value: Double) { bottomInset = style.dp(value.toInt().coerceAtLeast(0)); applyInsets() }
    private fun applyInsets() {
        list.setPadding(0, if (wide) topInset + style.dp(64) else 0, 0, bottomInset)
        pane.setPadding(0, 0, 0, bottomInset)
        bar.setInset(topInset); hero()?.setHead(topInset)
    }
    private fun repaint() {
        frame.setBackgroundColor(style.background)
        bar.paint(style.palette(), if (wide) "" else page?.title.orEmpty(), style.label("back"))
        rows.notifyItemRangeChanged(0, rows.itemCount)
        if (wide) page?.let { bindHero(paneHero, it) }
    }
    private fun heroArtwork() = page?.artwork.orEmpty().ifEmpty {
        if (page?.selection?.kind == "artist") artistInfo["photo"].orEmpty() else page?.thumbnail.orEmpty()
    }
    private fun emitBack() {
        val selection = runCatching { DetailSelection.parse(rawSelection) }.getOrNull() ?: return
        onAction(DetailAction("back", selection.kind, selection.id).payload())
    }
    private fun emit(name: String, id: String) { page?.action(name, id)?.let { onAction(it.payload()) } }
    private fun queueMenu(track: DetailTrack) {
        menu?.dispose()
        menu = TrackActionsSheet(expo.modules.playerchrome.stayThemeContext(context, style.dark), track.title, track.artist,
            track.artwork.ifEmpty { track.thumbnail }, track.thumbnail, if (style.dark) ColorUtils.blendARGB(style.background, style.surface, .55f) else Color.WHITE,
            style.ink, style.subtle, style.primary, style.label("cancel"), !style.lightweight,
            listOf(TrackActionsSheet.Action(style.label("queue"), "queue") { emit("queue", track.id) })).also { it.show() }
        // Dialog owns Back while open. Otherwise Android Back belongs to the existing router stack.
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow(); worker = Executors.newSingleThreadExecutor(); schedule()
    }
    override fun onDetachedFromWindow() {
        generation++; scrollState = list.layoutManager?.onSaveInstanceState()
        saveRail(); main.removeCallbacksAndMessages(null); work?.cancel(true); worker?.shutdownNow(); worker = null
        menu?.dispose(); menu = null
        super.onDetachedFromWindow()
    }
    private fun saveRail() {
        for (i in 0 until list.childCount) (list.getChildAt(i) as? AlbumRail)?.savePosition()
    }
    private fun schedule() {
        generation++; main.removeCallbacks(submitWork)
        if (isAttachedToWindow) main.post(submitWork)
    }
    private fun project() {
        val revision = generation; val raw = rawCatalog; val selection = rawSelection
        work?.cancel(true)
        work = worker?.submit {
            val result = runCatching {
                val catalog = cache.get()?.takeIf { it.raw == raw }?.catalog
                    ?: DetailCatalog(raw).also { cache.set(Cache(raw, it)) }
                catalog.page(DetailSelection.parse(selection))
            }
            main.post {
                if (!isAttachedToWindow || revision != generation) return@post
                saveRail()
                result.onSuccess { next ->
                    page = next
                    // Nothing is drawn between laying the page out and its first pose.
                    if (!entered && next.found) { list.alpha = 0f; pane.alpha = 0f }
                    bindPane()
                    rows.submitList(content(next)) {
                        scrollState?.let { list.layoutManager?.onRestoreInstanceState(it); scrollState = null; entered = true }
                        list.post { if (isAttachedToWindow) { enter(); followScroll() }; list.alpha = 1f; pane.alpha = 1f }
                    }
                }.onFailure {
                    page = null; bindPane(); rows.submitList(listOf(Row("error")))
                }
                repaint()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val widthDp = w / resources.displayMetrics.density
        val next = widthDp >= 600f
        val nextPane = if (next) (widthDp * .4f).coerceIn(300f, 420f).toInt() else 0
        if (next == wide && nextPane == paneWidth) return
        wide = next; paneWidth = nextPane
        post { applyInsets(); bar.reveal(0f); bindPane(); page?.let { rows.submitList(content(it)) { list.post { enter(); list.alpha = 1f; pane.alpha = 1f } } } }
    }
    private fun bindPane() {
        val shown = wide && page?.found == true
        pane.visibility = if (shown) VISIBLE else GONE
        (pane.layoutParams as FrameLayout.LayoutParams).width = style.dp(paneWidth)
        (list.layoutParams as FrameLayout.LayoutParams).leftMargin = if (shown) style.dp(paneWidth) else 0
        pane.requestLayout(); list.requestLayout()
        if (shown) page?.let { bindHero(paneHero, it) }
    }
    private companion object { const val PLAYING = "playing" }
    private data class Row(val kind: String, val id: String = "", val track: DetailTrack? = null,
        val index: Int = 0, val page: DetailPage? = null)
    private fun content(page: DetailPage): List<Row> = buildList {
        if (!page.found) { add(Row("notFound")); return@buildList }
        if (!wide) add(Row("hero", page = page))
        if (page.tracks.isEmpty()) add(Row("empty")) else {
            if (page.selection.kind == "artist") add(Row("topSongs"))
            page.visibleTracks.forEachIndexed { index, track -> add(Row("track", track.id, track, index)) }
        }
        if (page.albums.isNotEmpty()) { add(Row("albums")); add(Row("rail", page = page)) }
        if (page.selection.kind == "artist") add(Row("about", page = page))
    }
    private inner class Rows : ListAdapter<Row, Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.kind == b.kind && a.id == b.id
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }) {
        override fun getItemViewType(position: Int) = when (getItem(position).kind) {
            "hero" -> 0; "track" -> 1; "rail" -> 2; "about" -> 3; else -> 4
        }
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Holder(when (type) {
            0 -> StayHero(ui); 1 -> TrackRow(); 2 -> AlbumRail(); 3 -> About(); else -> Message()
        })
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            val row = holder.itemView as? TrackRow
            if (payloads.isNotEmpty() && row != null) row.pulse() else onBindViewHolder(holder, position)
        }
        override fun onViewRecycled(holder: Holder) { stayStill(holder.itemView); (holder.itemView as? AlbumRail)?.savePosition() }
    }
    private inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        init { itemView.layoutParams = RecyclerView.LayoutParams(-1, -2) }
        fun bind(row: Row) {
            when (val view = itemView) {
                is StayHero -> row.page?.let { bindHero(view, it) }
                is TrackRow -> row.track?.let { view.bind(it, row.index) }
                is AlbumRail -> view.bind(row.page?.albums.orEmpty())
                is About -> view.bind()
                is Message -> view.bind(row.kind)
            }
        }
    }
    private fun column() = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
    private fun bindHero(view: StayHero, value: DetailPage) {
        val artist = value.selection.kind == "artist"; val first = value.tracks.firstOrNull()
        view.setHead(topInset)
        view.bind(style.palette(), artist, value.title, value.artist,
            "${value.tracks.size} ${style.label(if (value.tracks.size == 1) "song" else "songs")} · " +
                if (artist) "${value.albums.size} ${style.label(if (value.albums.size == 1) "album" else "albums").lowercase()}" else detailDuration(value.duration),
            artwork = heroArtwork(), thumbnail = value.thumbnail, seed = StayCover.seed(value.title, value.artist),
            play = first?.let { StayHero.Action("play", style.label("play")) { emit("play", it.id) } },
            actions = if (first == null) emptyList() else listOf(
                StayHero.Action("shuffle", style.label("shuffle")) { emit("shuffle", value.tracks.random().id) },
                StayHero.Action("phone", style.label("pass")) { emit("nearbySend", first.id) }),
            lineAction = value.artistId.takeIf { !artist && it.isNotEmpty() }?.let { id -> { emit("artist", id) } })
        pulse()
    }
    private inner class TrackRow : LinearLayout(ui) {
        private val sleeve = StaySleeveView(ui)
        private val info = column()
        private val title = style.text(16f, 600)
        private val subtitle = style.text(13.5f, 400)
        private val duration = ui.stayMono("", 12.5f)
        private val heart = StayIconView(ui, "heart").apply { interactive = false }
        private val queue = FrameLayout(ui)
        private val queueGlyph = DetailGlyph(style, "queue")
        private var bound: DetailTrack? = null
        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = style.dp(62)
            setPadding(style.dp(20), style.dp(6), style.dp(8), style.dp(6)); isFocusable = true
            addView(sleeve, LayoutParams(style.dp(72), style.dp(54)))
            title.maxLines = 1; subtitle.maxLines = 1; title.letterSpacing = -.012f
            info.addView(title); info.addView(subtitle, LayoutParams(-1, -2).apply { topMargin = style.dp(5) })
            addView(info, LayoutParams(0, -2, 1f).apply { leftMargin = style.dp(10); rightMargin = style.dp(8) })
            addView(heart, LayoutParams(style.dp(14), style.dp(14)).apply { rightMargin = style.dp(10) })
            addView(duration)
            queue.addView(queueGlyph, FrameLayout.LayoutParams(style.dp(20), style.dp(20), Gravity.CENTER)); queue.isFocusable = true
            addView(queue, LayoutParams(style.dp(48), style.dp(48)))
        }
        override fun setPressed(pressed: Boolean) { val changed = pressed != isPressed; super.setPressed(pressed); if (changed) sleeve.touched(pressed) }
        fun pulse() {
            val current = bound?.id == currentTrackId
            sleeve.play(current, current && playing)
            title.setTextColor(if (current) style.primary else style.ink)
            bound?.let { track ->
                contentDescription = listOfNotNull(track.title, track.artist, detailDuration(track.duration),
                    style.label("nowPlaying").takeIf { current }, style.label("favorite").takeIf { track.favorite }).joinToString(", ")
            }
        }
        fun bind(track: DetailTrack, index: Int) {
            bound = track
            // On an album every song shares the cover above, so its place in the order stands in for it.
            val artist = page?.selection?.kind == "artist"; val p = style.palette()
            foreground = style.ripple(0); queue.foreground = style.ripple(24)
            sleeve.number = if (artist) 0 else index + 1; sleeve.surface = p.surface; sleeve.ink = if (artist) p.ink else p.muted; sleeve.accent = p.accent
            sleeve.hairline = if (p.dark) 0 else 0x14000000; sleeve.motionAllowed = p.motion
            sleeve.layoutParams.width = style.dp(if (artist) 72 else 32)
            sleeve.onPull = if (artist) { out -> info.translationX = -style.dp(12) * (1f - out) } else null
            if (!artist) info.translationX = 0f
            sleeve.bind(track.id, track.thumbnail.ifEmpty { track.artwork }, track.artwork, StayCover.seed(track.title, track.artist))
            title.text = track.title
            // The page already names its album or artist; the row only adds what differs.
            subtitle.text = if (artist) track.album.takeUnless { it == "Unknown Album" }.orEmpty()
                else track.artist.takeUnless { it.equals(page?.artist, ignoreCase = true) }.orEmpty()
            subtitle.visibility = if (subtitle.text.isEmpty()) GONE else VISIBLE
            subtitle.setTextColor(style.subtle)
            duration.text = detailDuration(track.duration); duration.setTextColor(style.subtle)
            heart.visibility = if (track.favorite) VISIBLE else GONE; heart.ink = style.primary
            queueGlyph.tint = style.subtle; queue.contentDescription = "${style.label("queue")}: ${track.title}"
            pulse()
            setOnClickListener { emit("play", track.id) }
            setOnLongClickListener { queueMenu(track); true }
            queue.setOnClickListener { emit("queue", track.id) }
        }
    }
    private inner class AlbumRail : RecyclerView(ui) {
        private var albums = emptyList<DetailAlbum>()
        private val cards = object : Adapter<AlbumHolder>() {
            override fun getItemCount() = albums.size
            override fun onCreateViewHolder(parent: ViewGroup, type: Int) = AlbumHolder()
            override fun onBindViewHolder(holder: AlbumHolder, position: Int) = holder.bind(albums[position])
        }
        init {
            layoutManager = LinearLayoutManager(ui, HORIZONTAL, false); adapter = cards; itemAnimator = null
            setPadding(style.dp(20), 0, style.dp(10), style.dp(28)); clipToPadding = false
            isHorizontalScrollBarEnabled = false
        }
        fun savePosition() {
            // A newly created/recycled rail has no position yet; do not replace the saved one.
            if (albums.isNotEmpty() && childCount > 0) railState = layoutManager?.onSaveInstanceState()
        }
        fun bind(items: List<DetailAlbum>) {
            savePosition(); albums = items; cards.notifyDataSetChanged()
            railState?.let { layoutManager?.onRestoreInstanceState(it) }
        }
        private inner class AlbumHolder : ViewHolder(column()) {
            private val card = itemView as LinearLayout
            private val art = StaySleeveView(ui).apply { rest = .8f }
            private val title = style.text(15f, 600)
            private val subtitle = style.text(12.5f, 400)
            init {
                card.layoutParams = LayoutParams(style.dp(184), -2).apply { rightMargin = style.dp(6) }
                card.isFocusable = true; stayLift(card)
                card.addView(art, LinearLayout.LayoutParams(style.dp(184), style.dp(156)))
                title.maxLines = 2; subtitle.maxLines = 1
                card.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(10) })
                card.addView(subtitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(4) })
            }
            fun bind(album: DetailAlbum) {
                val p = style.palette()
                art.surface = p.surface; art.ink = p.ink; art.accent = p.accent; art.motionAllowed = p.motion; art.hairline = if (p.dark) 0 else 0x14000000
                art.bind(album.id, album.artwork, album.thumbnail, StayCover.seed(album.title, album.artist)); title.text = album.title; title.setTextColor(style.ink)
                subtitle.text = album.artist; subtitle.visibility = if (page?.selection?.kind == "artist" && album.artist.equals(page?.title, ignoreCase = true)) GONE else VISIBLE; subtitle.setTextColor(style.subtle)
                card.contentDescription = "${album.title}, ${album.artist}"
                card.setOnClickListener { StayFlight.take(art); emit("album", album.id) }
            }
        }
    }
    private inner class About : LinearLayout(ui) {
        init { orientation = VERTICAL }
        fun bind() {
            removeAllViews(); setPadding(0, 0, 0, 0)
            val biography = artistInfo["biography"].orEmpty()
            if (biography.isEmpty()) return
            setPadding(style.dp(20), style.dp(12), style.dp(20), style.dp(32))
            addView(style.text(24f, 700).apply { text = style.label("about"); letterSpacing = -.02f; androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) }, LayoutParams(-1, -2).apply { bottomMargin = style.dp(14) })
            val body = style.text(15f, 400).apply {
                text = biography; setTextColor(style.subtle); setLineSpacing(0f, 1.4f); maxLines = if (expanded) Int.MAX_VALUE else 4
            }
            addView(body, LayoutParams(-1, -2))
            val toggle = style.text(14f, 700).apply {
                text = style.label(if (expanded) "less" else "more"); setTextColor(style.primary)
                minHeight = style.dp(48); gravity = Gravity.CENTER_VERTICAL; isFocusable = true
            }
            addView(toggle)
            val flip = OnClickListener {
                expanded = !expanded; toggle.text = style.label(if (expanded) "less" else "more")
                val lines = body.lineCount.coerceAtLeast(4)
                if (style.lightweight || !expo.modules.playerchrome.stayMotionEnabled()) { body.maxLines = if (expanded) Int.MAX_VALUE else 4; return@OnClickListener }
                android.animation.ObjectAnimator.ofInt(body, "maxLines", if (expanded) 4 else lines, if (expanded) lines else 4).setDuration(260L).start()
            }
            toggle.setOnClickListener(flip); body.setOnClickListener(flip)
            // A biography that already fits has nothing to unfold.
            body.post { if (!expanded && body.layout?.let { it.lineCount <= 4 && it.getEllipsisCount(it.lineCount - 1) == 0 } == true) { toggle.visibility = GONE; body.isClickable = false } }
        }
    }
    private inner class Message : LinearLayout(ui) {
        init { orientation = VERTICAL }
        fun bind(kind: String) {
            removeAllViews()
            if (kind == "topSongs" || kind == "albums") {
                setPadding(style.dp(20), style.dp(if (kind == "albums") 24 else 4), style.dp(20), style.dp(12))
                addView(style.text(24f, 700).apply { text = style.label(kind); letterSpacing = -.02f; androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) })
                return
            }
            setPadding(0, style.dp(40), 0, 0)
            addView(StayEmpty(ui).apply { show(style.palette(), style.label(kind), action = if (kind == "error") style.label("retry") else "") { schedule() } }, LayoutParams(-1, -2))
        }
    }
}
