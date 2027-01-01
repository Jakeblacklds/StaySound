package expo.modules.playlistview

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.playerchrome.StayButton
import expo.modules.playerchrome.StayEmpty
import expo.modules.playerchrome.StayField
import expo.modules.playerchrome.StayCover
import expo.modules.playerchrome.StayFlight
import expo.modules.playerchrome.StayHero
import expo.modules.playerchrome.StayOption
import expo.modules.playerchrome.StayPressRow
import expo.modules.playerchrome.StaySleeveView
import expo.modules.playerchrome.StaySungText
import expo.modules.playerchrome.StayTopBar
import expo.modules.playerchrome.stayStill
import expo.modules.playerchrome.StaySegments
import expo.modules.playerchrome.StaySheet
import expo.modules.playerchrome.TrackActionsSheet
import expo.modules.playerchrome.stayArrive
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/** UI projection only. Playlists, playback and downloads remain owned by existing TS services. */
class PlaylistView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val ui = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val style = PlaylistStyle(ui)
    private val main = Handler(Looper.getMainLooper())
    private var worker: ExecutorService? = null
    private var work: Future<*>? = null
    private var generation = 0
    private var raw = "{}"
    private var catalog = PlaylistCatalog("{}")
    private var selection = Selection("list")
    private var labels = emptyMap<String, String>()
    private var playback = JSONObject()
    private var transfers = Transfers()
    private var discover = Discover()
    private var sheet: AddSongsSheet? = null
    // Songs that joined while the sheet covered the list; they make their entrance when it closes.
    private val arrivals = LinkedHashSet<String>()
    private var members: Set<String>? = null
    private var entranceUntil = 0L
    private var topInset = 0
    private var bottomInset = style.dp(120)
    private var scrollState: Parcelable? = null
    private var menu: StaySheet? = null
    private var trackSheet: TrackActionsSheet? = null
    private var editor: Editor? = null
    private var creator: Creator? = null
    private var query = ""
    private val frame = FrameLayout(ui)
    private val bar = StayTopBar(ui) { emit("back") }.apply { visibility = GONE }
    private var entered = false
    private val root = column()
    private val toolbar = row()
    private val body = FrameLayout(ui)
    private val list = RecyclerView(ui)
    private val rows = Rows()
    // Unfolded: a playlist's cover, copy and actions stay in a left pane while its songs scroll beside them.
    private val pane = ScrollView(ui).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; visibility = GONE }
    private val paneHero by lazy { StayHero(ui).apply { contained = true }.also { pane.addView(it, FrameLayout.LayoutParams(-1, -2)) } }
    private var wide = false
    private var paneWidth = 0
    private val refresh = Runnable { project() }

    init {
        list.layoutManager = LinearLayoutManager(ui); list.adapter = rows; list.itemAnimator = null
        list.clipToPadding = false; list.isVerticalScrollBarEnabled = false
        root.addView(toolbar, LinearLayout.LayoutParams(-1, -2))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(list, FrameLayout.LayoutParams(-1, -1)); body.addView(pane, FrameLayout.LayoutParams(0, -1))
        frame.addView(root, FrameLayout.LayoutParams(-1, -1)); frame.addView(bar, FrameLayout.LayoutParams(-1, -2))
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = followScroll()
        })
        addView(frame, LayoutParams(-1, -1))
        applyInsets(); paint()
    }
    fun setCatalog(value: String) { if (raw != value) { raw = value; schedule() } }
    fun setSelection(value: String) {
        val next = runCatching { Selection.parse(value) }.getOrDefault(Selection("list"))
        if (selection == next) return
        closeMenus(); closeSheet()
        selection = next; query = ""; scrollState = null; creator = null; members = null; arrivals.clear(); entered = false; hero()?.renew()
        body.removeAllViews(); body.addView(list, FrameLayout.LayoutParams(-1, -1)); body.addView(pane, FrameLayout.LayoutParams(0, -1))
        rows.submitList(emptyList()); list.scrollToPosition(0); applyInsets(); paint(); schedule()
    }
    // paint() rebuilds the toolbar, so the palette eases at ~20 fps rather than every frame.
    private val appearance = expo.modules.playerchrome.AppearanceTween(this, frameMs = 48) { value ->
        if (style.colors != value) {
            style.colors = value; paint(); rows.notifyItemRangeChanged(0, rows.itemCount); creator?.paint()
            if (wide && pane.visibility == VISIBLE) catalog.find(selection.id)?.let { bindHero(paneHero, it) }
            sheet?.let { it.paint(); it.panel.paint() }
        }
    }
    fun setAppearance(value: Map<String, String>) = appearance.set(value)
    fun setLabels(value: Map<String, String>) { labels = value; paint(); rebuild() }
    fun setPlayback(value: String) { playback = runCatching { JSONObject(value) }.getOrDefault(JSONObject()); refreshVisibleTracks() }
    fun setDownloads(value: String) {
        val next = Transfers(value)
        val changed = (transfers.items.keys + next.items.keys).filterTo(HashSet()) { transfers[it] != next[it] }
        val batchChanged = transfers.batch != next.batch
        transfers = next
        if (changed.isNotEmpty()) rows.currentList.forEachIndexed { i, item -> if (item.entry?.memberId in changed) rows.notifyItemChanged(i, STATE) }
        if (batchChanged || changed.isNotEmpty()) refreshHero()
    }
    fun setDiscover(value: String) {
        discover = runCatching { Discover.parse(value) }.getOrDefault(Discover())
        sheet?.panel?.setDiscover(discover)
    }
    fun setTopInset(value: Double) { topInset = style.dp(value.toInt()); applyInsets() }
    fun setBottomInset(value: Double) { bottomInset = style.dp(value.toInt()); applyInsets() }
    fun setResponse(value: String) {
        val response = runCatching { JSONObject(value) }.getOrNull() ?: return
        when (response.optString("kind")) {
            "cover" -> editor?.takeIf { it.requestId == response.optString("requestId") }?.setCover(response.optString("uri"))
            "import" -> creator?.importResponse(response)
        }
    }
    private fun refreshVisibleTracks() {
        refreshHero()
        rows.currentList.forEachIndexed { i, item -> if (item.entry != null) rows.notifyItemChanged(i, STATE) }
    }
    private fun hero(): StayHero? = if (wide) paneHero.takeIf { pane.visibility == VISIBLE } else (0 until list.childCount).firstNotNullOfOrNull { list.getChildAt(it) as? StayHero }
    /** Counts, the batch and now-playing follow along without touching the artwork or its entrance. */
    private fun refreshHero() { val p = catalog.find(selection.id) ?: return; hero()?.let { bindHero(it, p) } }
    private fun bindHero(hero: StayHero, p: LocalPlaylist) {
        val remote = p.entries.count { it.song.remote && it.song.playable }; val batch = transfers.batch
        val turn = "${minOf(batch.done + 1, batch.total)} de ${batch.total}"
        val facts = listOfNotNull(songs(p.entries.size), clock(p.duration).takeIf { p.duration > 0 },
            if (batch.active) "descargando $turn" else "$remote sin descargar".takeIf { remote > 0 }).joinToString(" · ")
        hero.setHead(topInset)
        hero.bind(style.palette(style.page), false, p.name, "", facts, p.description, p.artwork, "", p.name,
            play = StayHero.Action("play", "Reproducir playlist", enabled = p.playable.isNotEmpty()) { catalog.find(selection.id)?.playable?.firstOrNull()?.let { emit("play", it) } },
            actions = listOfNotNull(
                StayHero.Action("shuffle", "Aleatorio", enabled = p.playable.isNotEmpty()) { catalog.find(selection.id)?.playable?.randomOrNull()?.let { emit("shuffle", it) } },
                StayHero.Action("add", "Agregar canciones") { openSheet() }.takeUnless { p.readonly },
                when {
                    batch.active -> StayHero.Action("close", "Descargando $turn. Detener") { emit("cancelAll") }
                    remote > 0 -> StayHero.Action("download", if (remote == p.entries.size) "Descargar todo" else "Descargar $remote") { emit("downloadAll") }
                    else -> null
                },
                StayHero.Action("more", "Opciones de la playlist") { playlistMenu() }))
        val current = p.entries.any { isCurrent(it.song) }
        hero.playing(current, current && playback.optBoolean("playing", true))
    }
    private fun playlistMenu() {
        val p = catalog.find(selection.id) ?: return
        closeMenus()
        menu = StaySheet.choose(context, style.palette(), p.name, listOfNotNull(
            StayOption("Pasar a alguien cerca", icon = "phone") { emit("nearbySend") }.takeIf { p.entries.any { !it.song.remote } },
            StayOption("Editar playlist", icon = "edit") { editPlaylist() }.takeUnless { p.readonly }))
    }
    private fun isCurrent(song: Song) = playback.optString("id") == song.id || (song.tidalId.isNotEmpty() && playback.optString("tidalId") == song.tidalId) ||
        (song.spotifyId.isNotEmpty() && playback.optString("spotifyId") == song.spotifyId)
    private fun followScroll() {
        if (selection.screen != "detail") return
        if (wide) { bar.reveal(0f); return }
        val hero = hero()
        if (hero == null) { bar.reveal(if (list.canScrollVertically(-1)) 1f else 0f); return }
        val offset = -hero.top.toFloat(); hero.scrolled(offset)
        bar.reveal((offset + bar.barHeight - hero.titleBottom) / style.dp(36))
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val widthDp = w / resources.displayMetrics.density
        val next = widthDp >= 600f
        val nextPane = if (next) (widthDp * .4f).coerceIn(300f, 420f).toInt() else 0
        if (next == wide && nextPane == paneWidth) return
        wide = next; paneWidth = nextPane
        post { applyInsets(); paint(); if (selection.screen != "create") { rebuild(); if (!list.canScrollVertically(1) || !entered) list.scrollToPosition(0) } }
    }
    /** The latest playlist keeps the full width; the rest stand side by side like sleeves on a shelf. */
    private fun layoutFor(screen: String): RecyclerView.LayoutManager =
        if (screen == "list") androidx.recyclerview.widget.GridLayoutManager(ui, if (wide) 4 else 2).apply {
            spanSizeLookup = object : androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (rows.currentList.getOrNull(position)?.kind == "playlist") 1 else spanCount
            }
        } else LinearLayoutManager(ui)
    private fun bindPane(p: LocalPlaylist?) {
        val shown = wide && selection.screen == "detail" && p != null
        pane.visibility = if (shown) VISIBLE else GONE
        (pane.layoutParams as? FrameLayout.LayoutParams)?.width = style.dp(paneWidth)
        (list.layoutParams as? FrameLayout.LayoutParams)?.leftMargin = if (shown) style.dp(paneWidth) else 0
        pane.requestLayout(); list.requestLayout()
        if (shown) bindHero(paneHero, p!!)
    }
    private fun motion() = Motion.enabled() && !style.lightweight
    private fun openSheet() {
        val p = catalog.find(selection.id)?.takeUnless { it.readonly } ?: return
        if (sheet != null) return
        closeMenus()
        val panel = AddSongsPanel(style, p.id, { catalog }, { action, id, name, requestId ->
            emit(action, id = id, name = name, requestId = requestId)
        }) { sheet?.dismiss() }
        sheet = AddSongsSheet(expo.modules.playerchrome.stayThemeContext(context, style.dark), style, panel).apply {
            setOnDismissListener { if (sheet === this) { sheet = null; revealArrivals() } }
            show()
        }
        panel.refresh(); panel.setDiscover(discover)
        emit("discover")
    }
    private fun closeSheet() { sheet?.let { sheet = null; it.setOnDismissListener(null); it.dismiss() } }
    /** Back on the playlist: bring the first new song into view and let each one arrive. */
    private fun revealArrivals() {
        if (arrivals.isEmpty()) return
        val first = rows.currentList.indexOfFirst { it.entry?.memberId in arrivals }
        if (first < 0) { arrivals.clear(); return }
        (list.layoutManager as LinearLayoutManager).let { manager ->
            if (first > manager.findLastCompletelyVisibleItemPosition()) list.smoothScrollToPosition(first)
        }
        rows.currentList.forEachIndexed { i, item -> if (item.entry?.memberId in arrivals) rows.notifyItemChanged(i) }
    }
    private fun applyInsets() {
        val detail = selection.screen == "detail"; val top = topInset.coerceAtLeast(0); val bottom = bottomInset.coerceAtLeast(0)
        root.setPadding(0, if (detail) 0 else top, 0, 0); bar.setInset(top)
        val side = if (selection.screen == "list") style.dp(10) else 0
        list.setPadding(side, if (detail && wide) top + style.dp(64) else 0, side, bottom)
        pane.setPadding(0, 0, 0, bottom); hero()?.setHead(top)
        creator?.setPadding(style.dp(20), 0, style.dp(20), bottom)
    }
    private fun paint() {
        val detail = selection.screen == "detail"
        frame.setBackgroundColor(if (detail) style.page else style.background)
        bar.visibility = if (detail) VISIBLE else GONE; toolbar.visibility = if (detail) GONE else VISIBLE
        if (detail) bar.paint(style.palette(style.page), if (wide) "" else catalog.find(selection.id)?.name.orEmpty(), "Volver")
        val key = "${selection.screen}|${labels["title"]}|${labels["create"]}"
        if (toolbar.tag != key) {
            toolbar.tag = key
            toolbar.removeAllViews(); toolbar.setPadding(style.dp(20), style.dp(8), style.dp(16), style.dp(10))
            if (selection.screen == "list") {
                toolbar.addView(StaySungText(ui).apply {
                    text = labels["title"] ?: "Playlists"; textSize = 34f; letterSpacing = -.035f; includeFontPadding = false
                    typeface = style.text("", 34f, 700).typeface; sing(!style.lightweight)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                toolbar.addView(icon("add", labels["create"] ?: "Crear playlist") { emit("openCreate") })
            } else toolbar.addView(icon("back", "Volver") { emit("back") })
        }
        for (i in 0 until toolbar.childCount) when (val child = toolbar.getChildAt(i)) { is TextView -> child.setTextColor(style.ink); is FrameLayout -> paintIcon(child, false) }
    }
    private fun schedule() { generation++; main.removeCallbacks(refresh); if (isAttachedToWindow) main.post(refresh) }
    private fun project() {
        val revision = generation; val source = raw
        work?.cancel(true)
        work = worker?.submit {
            val result = runCatching { PlaylistCatalog(source) }
            main.post {
                if (!isAttachedToWindow || revision != generation) return@post
                result.onSuccess {
                    catalog = it
                    if (selection.screen == "detail" && catalog.find(selection.id)?.readonly != false) { closeMenus(); closeSheet() }
                    if (selection.screen == "detail") {
                        val now = catalog.find(selection.id)?.entries?.mapTo(HashSet()) { entry -> entry.memberId }.orEmpty()
                        val before = members
                        if (before != null) { arrivals.addAll(now - before); arrivals.retainAll(now) }
                        members = now
                    } else if (rows.itemCount == 0) entranceUntil = android.os.SystemClock.uptimeMillis() + 650L
                    rebuild(); paint(); sheet?.panel?.refresh()
                }.onFailure { rows.submitList(listOf(Item("error"))) }
            }
        }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); worker = Executors.newSingleThreadExecutor(); schedule() }
    override fun onDetachedFromWindow() {
        scrollState = list.layoutManager?.onSaveInstanceState(); generation++
        main.removeCallbacksAndMessages(null); work?.cancel(true); worker?.shutdownNow(); worker = null
        closeMenus(); closeSheet()
        super.onDetachedFromWindow()
    }
    private fun emit(action: String, id: String = "", memberId: String = "", targetId: String = "", name: String = "",
        description: String = "", artwork: String = "", requestId: String = "") {
        catalog.action(selection, action, id, memberId, targetId, name, description, artwork, requestId, query)?.let { onAction(it.payload()) }
    }
    private fun emit(action: String, entry: Entry) = emit(action, entry.song.id, entry.memberId)
    private fun column() = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun gap(size: Int) = View(ui).apply { layoutParams = LinearLayout.LayoutParams(1, style.dp(size)); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private fun paintIcon(view: FrameLayout, fill: Boolean) {
        (view.getChildAt(0) as? PlaylistGlyph)?.ink = if (fill) style.onPrimary else style.primary
        view.background = if (fill) style.shape(style.primary, 36)
            else if (style.dark) style.shape(style.alpha(style.surface, 220), 24)
            else style.shape(style.variant, 24, style.outlineVariant)
        view.foreground = style.ripple(36, onDark = if (fill) !style.dark else style.dark)
    }
    private fun songs(count: Int) = "$count ${if (count == 1) "canción" else "canciones"}"
    private fun icon(kind: String, label: String, fill: Boolean = false, click: () -> Unit): FrameLayout = FrameLayout(ui).apply {
        layoutParams = LinearLayout.LayoutParams(style.dp(if (fill) 72 else 48), style.dp(if (fill) 72 else 48))
        addView(PlaylistGlyph(style, kind, if (fill) style.onPrimary else style.primary), FrameLayout.LayoutParams(style.dp(if (fill) 30 else 24), style.dp(if (fill) 30 else 24), Gravity.CENTER))
        paintIcon(this, fill); contentDescription = label; isClickable = true; isFocusable = true
        setOnClickListener { click() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = "android.widget.Button"
            }
        }
    }
    private fun rebuild() {
        if (selection.screen == "create") {
            if (creator == null) {
                creator = Creator(); body.removeAllViews()
                body.addView(ScrollView(ui).apply { isFillViewport = true; addView(creator) }, FrameLayout.LayoutParams(-1, -1)); applyInsets()
            }
            return
        }
        val content = buildList {
            if (selection.screen == "list") {
                if (catalog.playlists.isEmpty()) add(Item("emptyPlaylists"))
                catalog.playlists.forEachIndexed { index, p -> add(Item(if (index == 0) "featured" else "playlist", p.id, playlist = p)) }
            } else {
                val p = catalog.find(selection.id)
                if (p == null) add(Item("notFound")) else {
                    if (!wide) add(Item("hero", p.id, playlist = p))
                    if (p.entries.isEmpty()) add(Item("emptyTracks"))
                    p.entries.forEachIndexed { index, e -> add(Item("track", e.memberId, entry = e, index = index)) }
                }
            }
        }
        val wanted = if (selection.screen != "list") 1 else if (wide) 4 else 2
        if (((list.layoutManager as? androidx.recyclerview.widget.GridLayoutManager)?.spanCount ?: 1) != wanted) list.layoutManager = layoutFor(selection.screen)
        bindPane(if (selection.screen == "detail") catalog.find(selection.id) else null)
        // Nothing is drawn between laying the page out and its first pose.
        val arriving = selection.screen == "detail" && !entered && catalog.find(selection.id) != null
        if (arriving) { list.alpha = 0f; pane.alpha = 0f }
        rows.submitList(content) {
            scrollState?.let { list.layoutManager?.onRestoreInstanceState(it); scrollState = null }
            if (arriving) list.post {
                hero()?.takeIf { isAttachedToWindow && it.width > 0 }?.let { entered = true; it.enter(list) }
                followScroll(); list.alpha = 1f; pane.alpha = 1f
            }
        }
    }
    private companion object { const val STATE = "state" }
    private data class Item(val kind: String, val id: String = "", val playlist: LocalPlaylist? = null, val entry: Entry? = null, val index: Int = 0)
    private inner class Rows : ListAdapter<Item, Holder>(object : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(a: Item, b: Item) = a.kind == b.kind && a.id == b.id
        override fun areContentsTheSame(a: Item, b: Item) = a == b
    }) {
        override fun getItemViewType(position: Int) = when (getItem(position).kind) { "hero" -> 1; "track" -> 2; "featured" -> 3; "playlist" -> 4; else -> 0 }
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Holder(when (type) { 1 -> StayHero(ui); 2 -> SongRow(); 3 -> Shelf(true); 4 -> Shelf(false); else -> column() })
        override fun onBindViewHolder(holder: Holder, position: Int) { holder.bind(getItem(position)); holder.enter(position) }
        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            val row = holder.itemView as? SongRow
            if (payloads.isNotEmpty() && row != null) row.state() else onBindViewHolder(holder, position)
        }
        override fun onViewRecycled(holder: Holder) { if (holder.itemView !is StayHero) { Motion.rest(holder.itemView); stayStill(holder.itemView) }; super.onViewRecycled(holder) }
    }
    private inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        init { itemView.layoutParams = RecyclerView.LayoutParams(-1, -2) }
        /** The first rows of a freshly opened screen rise in one after another. */
        fun enter(position: Int) {
            if (itemView is StayHero) return
            val row = itemView as? SongRow
            if (row?.arriving == true) return
            // The detail page brings its own rows in, under the name.
            if (row != null) return
            if (!motion() || android.os.SystemClock.uptimeMillis() > entranceUntil || position > 11) Motion.rest(itemView)
            else Motion.enter(itemView, position, style.dp(18).toFloat())
        }
        fun bind(item: Item) {
            when (val view = itemView) {
                is StayHero -> item.playlist?.let { bindHero(view, it) }
                is Shelf -> item.playlist?.let(view::bind)
                is SongRow -> item.entry?.let { view.bind(it, item.index) }
                is LinearLayout -> {
                    view.removeAllViews()
                    run {
                        val empty = StayEmpty(ui)
                        when (item.kind) {
                            "emptyPlaylists" -> empty.show(style.palette(style.background), labels["emptyTitle"] ?: "Aún no hay playlists",
                                action = labels["create"] ?: "Crear playlist") { emit("openCreate") }
                            "notFound" -> empty.show(style.palette(style.background), "Esta playlist ya no existe", action = "Volver") { emit("back") }
                            "error" -> empty.show(style.palette(style.background), "No se pudo cargar la playlist", action = "Reintentar") { schedule() }
                            else -> empty.show(style.palette(style.background), "Playlist vacía")
                        }
                        view.addView(empty, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(if (item.kind == "emptyTracks") 8 else 96) })
                    }
                }
            }
        }
    }
    /** A playlist as a record: the latest at full width, the others two to a row. */
    private inner class Shelf(private val large: Boolean) : StayPressRow(ui, ::motion) {
        private val art = StaySleeveView(ui).apply { rest = .8f }
        private val name = style.text("", if (large) 30f else 16f, if (large) 700 else 600).apply { maxLines = 2; letterSpacing = if (large) -.03f else -.012f }
        private val count = style.text("", if (large) 14.5f else 13f, 400).apply { maxLines = 1 }
        private var shown: LocalPlaylist? = null
        init {
            orientation = VERTICAL; gravity = Gravity.START; sleeve = art
            setPadding(style.dp(10), style.dp(if (large) 6 else 10), style.dp(10), style.dp(if (large) 22 else 14))
            addView(art, LayoutParams(-1, 0)); addView(name, LayoutParams(-1, -2).apply { topMargin = style.dp(if (large) 16 else 12) })
            addView(count, LayoutParams(-1, -2).apply { topMargin = style.dp(if (large) 7 else 5) })
            setOnClickListener { shown?.let { StayFlight.take(art); emit("open", it.id) } }
        }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val wide = if (large) room.coerceAtMost(style.dp(380)) else room
            art.layoutParams.width = wide; art.layoutParams.height = (wide * if (large) .7f else .84f).toInt()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        fun bind(p: LocalPlaylist) {
            shown = p; art.dress(style.palette(style.background)); art.bind(p.id, p.artwork, "", p.name)
            name.text = p.name; name.setTextColor(style.ink); count.text = songs(p.count); count.setTextColor(style.subtle)
            contentDescription = "${p.name}, ${songs(p.count)}"
        }
    }
    /** One song of the playlist. Its children persist, so a progress tick only cuts the record a little further. */
    private inner class SongRow : StayPressRow(ui, ::motion) {
        private val art = StaySleeveView(ui).apply { onPressed = StayFlight::toLibrary }
        private val title = style.text("", 16f, 600).apply { maxLines = 1; letterSpacing = -.012f }
        private val artist = style.text("", 13.5f, 400).apply { maxLines = 1 }
        private val copy = column()
        private val ring = expo.modules.playerchrome.DownloadStateButton(ui).apply { quiet = true }
        private val more = icon("more", "") { entry?.let(::trackMenu) }
        private var entry: Entry? = null
        private var lastKey = ""
        private var lastStatus = ""
        var arriving = false; private set
        init {
            minimumHeight = style.dp(66); sleeve = art
            layoutParams = RecyclerView.LayoutParams(-1, -2)
            setPadding(style.dp(20), style.dp(6), style.dp(8), style.dp(6))
            addView(art, LinearLayout.LayoutParams(style.dp(72), style.dp(54)))
            copy.addView(title); copy.addView(artist, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(5) })
            copy.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(copy, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = style.dp(10) })
            art.onPull = { out -> copy.translationX = -style.dp(12) * (1f - out) }
            addView(FrameLayout(ui).apply {
                addView(ring, FrameLayout.LayoutParams(-1, -1)); addView(more, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(style.dp(48), style.dp(48)))
            setOnClickListener { entry?.let { emit("play", it) } }
            setOnLongClickListener { entry?.let(::trackMenu) != null }
            ring.setOnClickListener {
                val e = entry ?: return@setOnClickListener
                if (e.song.remote) emit("download", e) else trackMenu(e)
            }
        }
        fun bind(next: Entry, index: Int) {
            entry = next
            val song = next.song
            title.text = song.title; artist.text = song.subtitle
            artist.setTextColor(style.subtle)
            art.dress(style.palette(style.page)); art.bind(next.memberId, song.artwork, "", StayCover.seed(song.title, song.artist)); foreground = style.ripple()
            more.background = null
            more.foreground = style.ripple(24)
            (more.getChildAt(0) as? PlaylistGlyph)?.ink = style.subtle
            more.contentDescription = "Opciones de ${song.title}"
            ring.accent = style.primary; ring.errorInk = style.color("error", if (style.dark) 0xFFFFB4AB.toInt() else 0xFFC62828.toInt())
            state()
            arriving = next.memberId in arrivals && sheet == null
            if (arriving) { arrivals.remove(next.memberId); arrive() }
        }
        /** Everything that changes while the row is on screen: now-playing and the download. */
        fun state() {
            val e = entry ?: return
            val song = e.song
            val current = isCurrent(song)
            art.play(current, current && playback.optBoolean("playing", true))
            title.setTextColor(if (current) style.primary else style.ink)
            val presence = if (song.playable) 1f else .45f
            title.alpha = presence; artist.alpha = presence; art.alpha = presence

            val transfer = transfers[e.memberId]
            // A finished download keeps its check until the row is bound to another song.
            val status = if (song.remote) transfer.status.takeUnless { it == "done" } ?: "idle"
                else if (transfer.status == "done" || (lastKey == e.memberId && lastStatus == "done")) "done" else ""
            ring.visibility = if (status.isEmpty()) GONE else VISIBLE
            more.visibility = if (status.isEmpty()) VISIBLE else GONE
            if (status.isNotEmpty()) {
                ring.isEnabled = song.playable
                ring.contentDescription = when (status) {
                    "downloading" -> "Cancelar descarga de ${song.title}, ${transfer.progress}%"
                    "queued" -> "En cola: ${song.title}. Quitar de la cola"
                    "done" -> "Descargada: ${song.title}. Opciones"
                    "error" -> "Reintentar descarga de ${song.title}"
                    else -> "Descargar ${song.title}"
                }
                ring.bind(e.memberId, status, transfer.progress)
            }
            art.download(e.memberId, status.ifEmpty { "idle" }, transfer.progress)
            lastKey = e.memberId; lastStatus = status
            contentDescription = "${song.title}, ${song.artist}" + (if (current) ", Reproduciéndose ahora" else "") +
                if (song.remote) ", sin descargar" else ""
        }
        /** A soft accent wash crosses the row: a download landed or the song just joined. */
        private fun wash() {
            if (!motion() || width == 0) return
            val light = style.shape(style.alpha(style.primary, 40), 16).apply { setBounds(style.dp(8), 0, width - style.dp(8), height); alpha = 0 }
            overlay.add(light)
            Motion.run(1100L, Motion.STANDARD, end = { overlay.remove(light) }) { light.alpha = (255 * kotlin.math.sin(Math.PI * it)).toInt() }
        }
        private fun arrive() {
            if (!motion()) { arriving = false; return }
            animate().cancel()
            alpha = 0f; translationX = style.dp(36).toFloat(); translationY = 0f
            animate().alpha(1f).translationX(0f).setStartDelay(140L)
                .setDuration(640L).setInterpolator(Spring(.62f)).withEndAction { arriving = false }.start()
            post { wash() }
        }
    }
    private fun closeMenus() {
        editor?.abandon(); editor = null
        menu?.dispose(); menu = null; trackSheet?.dispose(); trackSheet = null
    }
    private fun confirm(title: String, message: String, label: String, action: () -> Unit) {
        closeMenus()
        menu = StaySheet.confirm(context, style.palette(), title, message, label, destructive = true, onConfirm = action)
    }
    private fun trackMenu(entry: Entry) {
        val song = entry.song
        closeMenus()
        trackSheet = TrackActionsSheet(expo.modules.playerchrome.stayThemeContext(context, style.dark), song.title, song.artist, song.artwork, "",
            style.surface, style.ink, style.subtle, style.primary, "Cerrar", motion(), buildList {
                if (song.playable) add(TrackActionsSheet.Action("Agregar a cola", "queue") { emit("queue", entry) })
                if (song.remote && song.playable) add(TrackActionsSheet.Action("Descargar", "download") { emit("download", entry) })
                if (!song.remote) add(TrackActionsSheet.Action("Agregar a playlist", "playlist-add") { choosePlaylist(entry) })
                if (catalog.find(selection.id)?.readonly == false) add(TrackActionsSheet.Action("Quitar de la playlist", "close") { emit("remove", entry) })
                if (!song.remote) {
                    add(TrackActionsSheet.Action("Quitar de la biblioteca", "trash", destructive = true) {
                        confirm("Quitar de la biblioteca", "“${song.title}” sale de tu biblioteca. El archivo se queda en tu teléfono.", "Quitar") { emit("deleteTrack", entry) }
                    })
                    add(TrackActionsSheet.Action("Borrar del dispositivo", "trash", destructive = true) {
                        confirm("Borrar del dispositivo", "“${song.title}” se borra de tu teléfono y no se puede recuperar.", "Borrar") { emit("deleteFile", entry) }
                    })
                }
            }).also { it.show() }
    }
    private fun choosePlaylist(entry: Entry) {
        closeMenus()
        menu = StaySheet.addToPlaylist(context, style.palette(), catalog.playlists.filter { !it.readonly && it.id != selection.id }.map { it.id to it.name },
            "Agregar a playlist", "Nueva playlist", "Nombre de la playlist", "Crear", "Cerrar",
            { emit("addToPlaylist", entry.song.id, entry.memberId, it) }) { emit("newWithTrack", entry.song.id, entry.memberId, name = it) }
    }
    private fun editPlaylist() {
        val p = catalog.find(selection.id)?.takeUnless { it.readonly } ?: return
        closeMenus(); editor = Editor(p).also { it.show() }
    }
    private inner class Editor(private val p: LocalPlaylist) {
        val requestId = UUID.randomUUID().toString()
        private var artwork = p.artwork
        private var name = p.name
        private var description = p.description
        private var committed = false
        private var cover: PlaylistArtwork? = null
        private var remove: StayButton? = null
        private val sheet = StaySheet(context, style.palette())
        fun setCover(uri: String) { artwork = uri; cover?.bind(uri, p.name); remove?.visibility = if (uri.isEmpty()) GONE else VISIBLE }
        /** The screen went away with the editor open: a picked photo nobody saved is cleaned up. */
        fun abandon() { if (!committed) { committed = true; emit("cancelCover", requestId = requestId) }; sheet.dispose() }
        fun show() {
            sheet.onClosed {
                if (!committed) { committed = true; emit("cancelCover", requestId = requestId) }
                if (editor === this) editor = null
            }
            form(); sheet.show()
        }
        private fun form() { sheet.page("Editar playlist") {
            val head = row()
            cover = PlaylistArtwork(style, 16).also { head.addView(it, LinearLayout.LayoutParams(style.dp(88), style.dp(88))) }
            head.addView(column().apply {
                addView(StayButton(context, palette, "Cambiar foto", StayButton.Kind.TONAL) { emit("pickCover", requestId = requestId) }.apply { minimumHeight = style.dp(44) }, LinearLayout.LayoutParams(-2, style.dp(44)))
                remove = StayButton(context, palette, "Quitar foto", StayButton.Kind.PLAIN) { setCover("") }.apply { minimumHeight = style.dp(44) }
                addView(remove, LinearLayout.LayoutParams(-2, style.dp(44)))
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = style.dp(16) })
            body.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = style.dp(20) })
            setCover(artwork)
            val title = field("Nombre", name); val about = field("Descripción", description, multiline = true)
            fun submit() {
                if (title.text.isBlank()) { title.error = "Escribe un nombre"; return }
                committed = true
                finish { emit("edit", name = title.text, description = about.text, artwork = artwork, requestId = requestId) }
            }
            buttons(button("Guardar") { submit() }, button("Eliminar playlist", StayButton.Kind.PLAIN) {
                name = title.text; description = about.text; hideKeyboard(); page("Eliminar playlist", back = ::form) {
                    note("“${p.name}” desaparece. Sus canciones se quedan en tu biblioteca.")
                    buttons(button("Eliminar", StayButton.Kind.DANGER) { committed = true; finish { emit("cancelCover", requestId = requestId); emit("deletePlaylist") } },
                        button("Cancelar", StayButton.Kind.PLAIN) { form() })
                }
            })
        } }
    }
    /** A new playlist, empty or brought over from Spotify. Both live under the same title; the switch slides between them. */
    private inner class Creator : LinearLayout(ui) {
        private var path = "manual"
        private var loading = false
        private val title = style.text("Nueva playlist", 30f, 700).apply { letterSpacing = -.03f }
        private val palette = style.palette(style.background)
        private val picker = StaySegments(ui, palette, listOf("Vacía", "De Spotify"), 0) { select(if (it == 0) "manual" else "spotify") }
        private val manual = column()
        private val spotify = column()
        private val name = StayField(ui, palette, "Nombre")
        private val url = StayField(ui, palette, "Enlace de la playlist")
        private val create = StayButton(ui, palette, "Crear") { submitName() }
        private val importButton = StayButton(ui, palette, "Importar") { submitUrl() }
        init {
            orientation = VERTICAL
            addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(12); bottomMargin = style.dp(20) })
            addView(picker, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = style.dp(28) })
            manual.addView(name); manual.addView(create, LinearLayout.LayoutParams(-1, style.dp(52)).apply { topMargin = style.dp(20) })
            spotify.addView(url); spotify.addView(importButton, LinearLayout.LayoutParams(-1, style.dp(52)).apply { topMargin = style.dp(20) })
            addView(manual); addView(spotify); spotify.visibility = GONE
            url.input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            url.input.hint = "open.spotify.com/playlist/…"; url.input.setHintTextColor(style.alpha(style.subtle, 150))
            name.onDone(::submitName); url.onDone(::submitUrl)
        }
        fun paint() { title.setTextColor(style.ink); val next = style.palette(style.background); picker.paint(next); create.paint(next); importButton.paint(next); name.paint(next); url.paint(next) }
        private fun validUrl() = Regex("(spotify\\.com/playlist/|spotify:playlist:)", RegexOption.IGNORE_CASE).containsMatchIn(url.text)
        private fun submitName() {
            if (loading || create.busy) return
            if (name.text.isBlank()) { name.error = "Escribe un nombre"; return }
            create.busy = true; emit("create", name = name.text)
        }
        private fun submitUrl() {
            if (loading) return
            if (!validUrl()) { url.error = "Pega el enlace de una playlist pública de Spotify"; return }
            url.error = ""; setLoading(true); emit("import", name = url.text)
        }
        private fun select(next: String) {
            if (loading) { picker.select(if (path == "manual") 0 else 1); return }
            show(next)
            if (next == "spotify") emit("clipboard")
        }
        private fun show(next: String) {
            if (path == next) return
            path = next
            manual.visibility = if (next == "manual") VISIBLE else GONE; spotify.visibility = if (next == "spotify") VISIBLE else GONE
            stayArrive(if (next == "manual") manual else spotify, 10f, motion())
        }
        private fun setLoading(value: Boolean) { loading = value; importButton.busy = value; url.isEnabled = !value }
        fun importResponse(response: JSONObject) {
            show("spotify"); picker.select(1)
            if (response.has("url")) url.input.setText(response.optString("url"))
            url.error = response.optString("error"); setLoading(response.optBoolean("loading"))
        }
    }
}
