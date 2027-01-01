package expo.modules.homeview

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.playerchrome.StayEmpty
import expo.modules.playerchrome.StaySheet
import expo.modules.playerchrome.TrackActionsSheet
import org.json.JSONArray
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Native Home island. Only catalog revisions and explicit actions cross the Expo bridge. */
class HomeView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val ui = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val style = HomeStyle(ui)
    private val main = Handler(Looper.getMainLooper())
    private var worker: ExecutorService? = null
    private var work: Future<*>? = null
    private var generation = 0
    private var rawCatalog = "{}"
    private var rawRecent = "[]"
    private var seed = System.currentTimeMillis()
    private var lastSongCount = -1
    private data class Cache(val raw: String, val seed: Long, val catalog: HomeCatalog)
    private data class RecentCache(val raw: String, val items: List<HomeItem>)
    // A detached worker can finish late; its cache is never shared with a new attachment.
    private val parsed = ThreadLocal<Cache>()
    private val parsedRecent = ThreadLocal<RecentCache>()
    private var catalog: HomeCatalog? = null
    private var scanning = false
    private var currentId = ""
    private var playing = false
    private var lightweight = false
    private var userName = ""
    private var avatar = ""
    private var topInset = 0
    private var bottomInset = style.dp(180)
    private var sheet: StaySheet? = null
    private var trackSheet: TrackActionsSheet? = null
    private val railPositions = mutableMapOf<String, Parcelable?>()
    private val list = RecyclerView(ui)
    private val rows = Rows()
    private val submitWork = Runnable { project() }
    private var scrollState: Parcelable? = null
    private var entered = false

    /** First appearance: sections settle up one after another, top to bottom. */
    private fun cascade() {
        if (!style.motionEnabled) return
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i)
            child.alpha = 0f; child.translationY = style.dp(16).toFloat()
            child.animate().alpha(1f).translationY(0f).setStartDelay(30L + i * 45L).setDuration(400)
                .setInterpolator(HomePressMotion.SETTLE).start()
        }
    }

    init {
        orientation = VERTICAL
        list.layoutManager = LinearLayoutManager(ui)
        list.adapter = rows; list.itemAnimator = null
        list.isVerticalScrollBarEnabled = false
        list.clipChildren = false
        list.clipToPadding = false
        list.setPadding(0, style.dp(6), 0, bottomInset)
        addView(list, LayoutParams(-1, -1))
    }

    fun setCatalog(value: String) { if (rawCatalog != value) { rawCatalog = value; schedule() } }
    fun setRecentlyPlayed(value: String) { if (rawRecent != value) { rawRecent = value; schedule() } }
    // Album palettes ease across the page instead of repainting in a single frame.
    private val appearance = expo.modules.playerchrome.AppearanceTween(this) { style.colors = it; repaint() }
    fun setAppearance(value: Map<String, String>) = appearance.set(value)
    fun setLabels(value: Map<String, String>) { style.labels = value; repaint() }
    fun setUserName(value: String) { userName = value; refreshHero() }
    fun setAvatar(value: String) { avatar = value; refreshHero() }
    private fun refreshHero() { if (rows.itemCount > 0) rows.notifyItemChanged(0) }
    fun setCurrentTrackId(value: String) { if (currentId != value) { currentId = value; follow() } }
    fun setPlaying(value: Boolean) { if (playing != value) { playing = value; follow() } }
    /** Only the records react; nothing is bound again. */
    private fun follow() { for (i in 0 until list.childCount) (list.getChildViewHolder(list.getChildAt(i)) as? Holder)?.follow() }
    fun setScanning(value: Boolean) { scanning = value; repaint() }
    fun setLightweight(value: Boolean) {
        if (lightweight != value) { lightweight = value; style.lightweight = value; schedule(); repaint() }
    }
    fun setTopInset(value: Double) { topInset = style.dp(value.toFloat().coerceAtLeast(0f)); applyInsets() }
    fun setBottomInset(value: Double) { bottomInset = style.dp(value.toFloat().coerceAtLeast(0f)); applyInsets() }
    private fun applyInsets() { list.setPadding(0, topInset + style.dp(6), 0, bottomInset) }

    private fun repaint() {
        setBackgroundColor(style.background)
        rows.notifyItemRangeChanged(0, rows.itemCount, "appearance")
    }

    private fun emit(action: String, id: String = "", value: String = "") {
        onAction(mapOf("action" to action, "id" to id, "value" to value))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        worker = Executors.newSingleThreadExecutor()
        schedule()
    }

    override fun onDetachedFromWindow() {
        generation++
        scrollState = list.layoutManager?.onSaveInstanceState()
        main.removeCallbacksAndMessages(null); work?.cancel(true); worker?.shutdownNow(); worker = null
        sheet?.dispose(); sheet = null
        trackSheet?.dispose(); trackSheet = null
        super.onDetachedFromWindow()
    }

    private fun schedule() {
        generation++
        main.removeCallbacks(submitWork)
        if (isAttachedToWindow) main.post(submitWork)
    }

    private fun project() {
        val revision = generation
        val raw = rawCatalog; val history = rawRecent; val light = lightweight; val currentSeed = seed
        work?.cancel(true)
        work = worker?.submit {
            val result = runCatching {
                val cached = parsed.get()?.takeIf { it.raw == raw && it.seed == currentSeed }?.catalog
                val snapshot = cached ?: HomeCatalog(raw, currentSeed).also { parsed.set(Cache(raw, currentSeed, it)) }
                val recent = parsedRecent.get()?.takeIf { it.raw == history }?.items
                    ?: HomeItem.parseList(JSONArray(history)).also { parsedRecent.set(RecentCache(history, it)) }
                snapshot to snapshot.rows(recent, light)
            }
            main.post {
                if (!isAttachedToWindow || revision != generation) return@post
                result.onSuccess { (snapshot, content) ->
                    if (lastSongCount != -1 && snapshot.songs.size != lastSongCount) {
                        seed = System.currentTimeMillis()
                    }
                    lastSongCount = snapshot.songs.size
                    catalog = snapshot
                    rows.submitList(content) {
                        scrollState?.let { list.layoutManager?.onRestoreInstanceState(it); scrollState = null }
                        if (!entered && content.size > 1) { entered = true; androidx.core.view.OneShotPreDrawListener.add(list) { cascade() } }
                    }
                }.onFailure {
                    rows.submitList(listOf(HomeRow("hero"), HomeRow("error")))
                }
            }
        }
    }

    private fun trackAction(item: HomeItem, longPress: Boolean) {
        if (longPress) showActions(item) else emit("play", item.id)
    }

    private fun showActions(item: HomeItem) {
        val local = catalog?.songs?.any { it.id == item.id } == true
        val actions = if (local) listOf("queue", "playlist", "remove", "deleteFile") else listOf("queue", "playlist")
        trackSheet?.dispose()
        val themed = expo.modules.playerchrome.stayThemeContext(context, style.dark)
        trackSheet = TrackActionsSheet(themed, item.title, item.artist, item.displayArtwork, item.fallbackThumbnail,
            style.panel, style.ink, style.secondary, style.primary, style.label("cancel"), style.motionEnabled,
            actions.map { action ->
                TrackActionsSheet.Action(style.label(action), when (action) {
                    "queue" -> "queue"; "playlist" -> "playlist-add"; else -> "trash"
                },
                    destructive = action == "remove" || action == "deleteFile") {
                when (action) {
                    "queue" -> emit(action, item.id)
                    "playlist" -> showPlaylists(item)
                    else -> confirmRemoval(item, action == "deleteFile")
                }
            } }).also { it.show() }
    }

    private fun palette(surface: Int) = style.palette(surface)
    private fun open(next: StaySheet) { sheet?.dispose(); sheet = next }

    private fun showPlaylists(item: HomeItem) = open(StaySheet.addToPlaylist(context, palette(style.panel),
        catalog?.playlists.orEmpty().map { it.id to it.name }, style.label("playlist"), style.label("newPlaylist"), style.label("playlistName"),
        style.label("create"), style.label("cancel"), { emit("playlist", item.id, it) }) { emit("createPlaylist", item.id, it) })

    private fun confirmRemoval(item: HomeItem, file: Boolean) {
        val action = if (file) "deleteFile" else "remove"
        open(StaySheet.confirm(context, palette(style.panel), style.label(action),
            style.label(if (file) "deleteFileMessage" else "removeMessage").replace("{title}", item.title),
            style.label(if (file) "delete" else "take"), style.label("cancel"), destructive = true) { emit(action, item.id) })
    }

    private inner class Rows : ListAdapter<HomeRow, Holder>(object : DiffUtil.ItemCallback<HomeRow>() {
        override fun areItemsTheSame(a: HomeRow, b: HomeRow) = a.key == b.key
        override fun areContentsTheSame(a: HomeRow, b: HomeRow) = a == b
    }) {
        override fun getItemViewType(position: Int) = when (getItem(position).key) {
            "hero" -> 0
            "albumsSection" -> 2
            "empty", "error" -> 3
            else -> 1
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(viewType)
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) holder.bind(getItem(position)) else holder.paint()
        }
        override fun onViewRecycled(holder: Holder) { holder.savePosition() }
    }

    private inner class Holder(kind: Int) : RecyclerView.ViewHolder(when (kind) {
        0 -> HomeHero(style, ::trackAction) { emit("settings") }
        1 -> HomeRail(style, album = false, action = ::trackAction) { emit("library") }
        2 -> HomeRail(style, album = true, action = { item, _ -> emit("album", item.id) }) { emit("albums") }
        else -> Empty()
    }) {
        init { itemView.layoutParams = RecyclerView.LayoutParams(-1, -2) }
        fun savePosition() { (itemView as? HomeRail)?.let { railPositions[it.key] = it.saveScroll() } }
        fun follow() {
            (itemView as? HomeHero)?.playing(currentId, playing); (itemView as? HomeRail)?.playing(currentId, playing)
        }
        fun bind(row: HomeRow) {
            follow()
            when (val view = itemView) {
                is HomeHero -> view.bind(row.items, userName, avatar)
                is HomeRail -> {
                    if (view.key != row.key) savePosition()
                    view.bind(row, railPositions[row.key])
                }
                is Empty -> view.bind(row.key == "error")
            }
        }
        fun paint() {
            when (val view = itemView) {
                is HomeHero -> view.paint()
                is HomeRail -> view.paint()
                is Empty -> view.paint()
            }
        }
    }

    private inner class Empty : FrameLayout(ui) {
        private val state = StayEmpty(ui)
        private var error = false
        init { minimumHeight = style.dp(300); addView(state, LayoutParams(-1, -2, Gravity.CENTER)) }
        fun bind(failed: Boolean) { error = failed; paint() }
        fun paint() = state.show(palette(style.background), style.label(if (error) "loadError" else "emptyTitle"),
            action = style.label(if (error) "retry" else "scan"), busy = !error && scanning) { if (error) schedule() else if (!scanning) emit("scan") }
    }
}
