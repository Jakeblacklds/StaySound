package expo.modules.tidaldetailview

import android.content.Context
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.playerchrome.DownloadStateButton
import expo.modules.playerchrome.StayButton
import expo.modules.playerchrome.StayCover
import expo.modules.playerchrome.StayEmpty
import expo.modules.playerchrome.StayFlight
import expo.modules.playerchrome.StayHero
import expo.modules.playerchrome.StaySleeveView
import expo.modules.playerchrome.StayTopBar
import expo.modules.playerchrome.TrackActionsSheet
import expo.modules.playerchrome.stayLift
import expo.modules.playerchrome.stayMotionEnabled
import expo.modules.playerchrome.stayStill

class TidalDetailView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val ui = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val s = TidalStyle(ui)
    private val root = FrameLayout(ui)
    private val list = RecyclerView(ui)
    // Unfolded: the cover, its copy and the actions stay put on the left while the tracks scroll.
    private val pane = ScrollView(ui).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; visibility = GONE }
    private val paneHero by lazy { StayHero(ui).apply { contained = true }.also { pane.addView(it, FrameLayout.LayoutParams(-1, -2)) } }
    private var wide = false
    private var paneWidth = 0
    private val bar = StayTopBar(ui) { emit("back") }
    private val state = DetailListState()
    private var model = TidalDetailModel()
    private val adapter = DetailAdapter()
    private var topInset = 0
    private var bottomInset = 140
    /** The heading already made its entrance on this page. */
    private var entered = false
    private var posed = ""
    private var menu: TrackActionsSheet? = null
    private var lastRaw = ""

    init {
        addView(root, LayoutParams(-1, -1))
        list.layoutManager = LinearLayoutManager(ui)
        list.adapter = adapter; list.itemAnimator = null; list.clipToPadding = false
        list.isVerticalScrollBarEnabled = false
        root.addView(list, FrameLayout.LayoutParams(-1, -1))
        root.addView(pane, FrameLayout.LayoutParams(0, -1))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2))
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = updateScroll()
        })
        updateAppearance(); render()
    }
    fun setModel(raw: String) {
        if (raw == lastRaw) return
        lastRaw = raw
        val next = TidalDetailModel.parse(raw)
        val changed = next.screenKey != model.screenKey
        model = next; state.accept(next)
        updateWide(width)
        if (changed) {
            closeMenu(); entered = false; hero()?.renew()
            list.layoutManager = if (model.kind == DetailKind.genre) StaggeredGridLayoutManager(2, RecyclerView.VERTICAL) else LinearLayoutManager(ui)
        }
        updateAppearance()
        render()
    }
    // Rows are rebuilt on bind, so the palette eases at ~20 fps rather than every frame.
    private val appearance = expo.modules.playerchrome.AppearanceTween(this, frameMs = 48) { value ->
        if (s.colors != value) { s.colors = value; updateAppearance(); adapter.notifyItemRangeChanged(0, adapter.itemCount) }
    }
    fun setAppearance(value: Map<String, String>) = appearance.set(value)
    fun setTopInset(value: Double) { topInset = value.toInt().coerceAtLeast(0); updateInsets(); adapter.notifyItemRangeChanged(0, adapter.itemCount) }
    fun setBottomInset(value: Double) { bottomInset = value.toInt().coerceAtLeast(0); updateInsets() }
    private fun updateInsets() {
        bar.setInset(s.dp(topInset))
        val side = if (model.kind == DetailKind.genre) s.dp(10) else 0
        list.setPadding(side, if (wide) s.dp(topInset + 64) else 0, side, s.dp(bottomInset))
        pane.setPadding(0, 0, 0, s.dp(bottomInset + 16)); hero()?.setHead(s.dp(topInset))
    }
    private fun updateAppearance() {
        root.setBackgroundColor(s.background)
        bar.paint(s.palette(), if (wide) "" else model.title, "Volver")
        updateInsets()
    }
    private fun hero(): StayHero? = if (wide) paneHero else (0 until list.childCount).firstNotNullOfOrNull { (list.getChildAt(it) as? FrameLayout)?.getChildAt(0) as? StayHero }
    private fun updateScroll() {
        // The pane already names the page; the bar stays clear over the split.
        if (wide) { bar.reveal(0f); return }
        if (model.kind == DetailKind.genre) { bar.reveal((list.computeVerticalScrollOffset() - s.dp(60)) / s.dp(40).toFloat()); return }
        val hero = hero()
        if (hero == null) { bar.reveal(if (list.canScrollVertically(-1)) 1f else 0f); return }
        val offset = -(hero.parent as View).top.toFloat(); hero.scrolled(offset)
        bar.reveal((offset + bar.barHeight - hero.titleBottom) / s.dp(36))
    }
    /** The cover lands as soon as there is a page; the name and the songs wait for their data. */
    private fun enter() {
        val hero = hero()?.takeIf { it.isAttachedToWindow && it.width > 0 } ?: return
        if (state.phase(model) == "loading") hero.arrive()
        else if (!entered) { entered = true; hero.enter(list) }
    }
    private fun bindHero(hero: StayHero) {
        val artist = model.kind == DetailKind.artist; val waiting = state.phase(model) == "loading"
        val ready = model.tracks.isNotEmpty() && model.preparing.isEmpty()
        hero.setHead(s.dp(topInset))
        hero.bind(s.palette(), artist, model.title, model.subtitle,
            listOf(model.meta, model.quality, if (model.explicit) "E" else "").filter { it.isNotEmpty() }.joinToString(" · "), model.description,
            model.artwork, "", if (model.title.isEmpty()) "" else StayCover.seed(model.title, model.subtitle),
            play = if (waiting) null else StayHero.Action("play", "Reproducir", model.preparing == "play", ready) { emit("playAll") },
            actions = if (waiting) emptyList() else listOf(
                StayHero.Action("shuffle", if (model.preparing == "shuffle") "Reproducción aleatoria, preparando" else "Reproducción aleatoria", model.preparing == "shuffle", ready) { emit("shuffle") },
                StayHero.Action("download", if (model.downloadingAll) "Descargar todo, preparando" else "Descargar todo", model.downloadingAll, model.tracks.isNotEmpty() && !model.downloadingAll) { emit("downloadAll") }),
            lineAction = model.artistLink?.let { link -> { navigate(link) } })
        val active = model.tracks.firstOrNull { it.active }
        hero.playing(active != null, active?.playing == true)
    }
    private fun emit(action: String, id: String = "", kind: String = "") {
        DetailActions.create(model, action, id, kind)?.let { onAction(it.payload()) }
    }
    private fun navigate(link: DetailLink) = emit("navigate", link.id, link.kind.name)
    private fun column() = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
    private fun line() = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun label(value: String, size: Float, weight: Int = 500, color: Int = s.ink, lines: Int = 1) = s.text(value, size, weight, color).apply { maxLines = lines }
    private fun heading(title: String, top: Int = 32) = label(title, 24f, 700, lines = 2).apply {
        setPadding(s.dp(20), s.dp(top), s.dp(20), s.dp(14)); letterSpacing = -.02f
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); if (w != oldw) updateWide(w) }
    private fun updateWide(widthPx: Int) {
        val widthDp = widthPx / resources.displayMetrics.density
        val next = widthDp >= 600f && model.kind != DetailKind.genre
        val nextPane = if (next) (widthDp * .4f).coerceIn(300f, 420f).toInt() else 0
        if (next == wide && nextPane == paneWidth) return
        wide = next; paneWidth = nextPane
        (pane.layoutParams as FrameLayout.LayoutParams).width = s.dp(paneWidth)
        (list.layoutParams as FrameLayout.LayoutParams).leftMargin = s.dp(paneWidth)
        pane.requestLayout(); list.requestLayout()
        // Rows read [wide] while binding, so re-render after the switch has settled.
        post { updateAppearance(); render() }
    }
    private data class Row(val key: String, val type: Int, val data: Any? = null)
    private data class TrackRow(val track: DetailTrack, val index: Int, val first: Boolean, val last: Boolean)
    private fun render() {
        val rows = mutableListOf<Row>()
        when (state.phase(model)) {
            "loading" -> {
                if (!wide && model.kind != DetailKind.genre) rows.add(heroRow())
                rows.add(Row("loading", 0))
            }
            "error" -> rows.add(Row("error", 1, model.error))
            else -> {
                if (!wide) rows.add(heroRow())
                if (model.kind == DetailKind.genre) {
                    state.grid(model).forEachIndexed { index, link -> rows.add(Row("grid:${link.kind}:${link.id}", 7, index to link)) }
                    if (state.visibleCount < model.grid.size) rows.add(Row("more", 8, state.visibleCount to model.grid.size))
                } else {
                    if (model.kind == DetailKind.artist && model.tracks.isNotEmpty()) rows.add(Row("tracksTitle", 4, "Populares"))
                    val tracks = state.tracks(model)
                    tracks.forEachIndexed { i, track -> rows.add(Row("track:$i:${track.id}", 5, TrackRow(track, i, i == 0, i == tracks.lastIndex))) }
                    if (model.kind == DetailKind.artist && model.tracks.size > 8) rows.add(Row("expand", 9, state.expanded to model.tracks.size))
                    model.sections.filter { it.items.isNotEmpty() }.forEachIndexed { index, section ->
                        rows.add(Row("sectionTitle:$index", 4, section.title)); rows.add(Row("rail:$index", 6, section))
                    }
                    state.about(model)?.let { about ->
                        rows.add(Row("aboutTitle", 4, "Biografía"))
                        rows.add(Row("about", 11, about to state.aboutExpanded))
                    }
                }
                if (state.phase(model) == "empty") rows.add(Row("empty", 10))
            }
        }
        // A new page stays unseen until its first pose. Once its cover is in place it must never blink,
        // so the songs that arrive later are posed right before they are first drawn.
        val settled = entered || model.kind == DetailKind.genre
        if (!settled && posed != model.screenKey) { list.alpha = 0f; pane.alpha = 0f }
        posed = model.screenKey
        val content = wide && state.phase(model) != "error"
        pane.visibility = if (content) VISIBLE else GONE
        (list.layoutParams as FrameLayout.LayoutParams).leftMargin = if (content) s.dp(paneWidth) else 0
        if (content) bindHero(paneHero)
        adapter.submitList(rows) {
            fun pose() { if (isAttachedToWindow) { enter(); updateScroll() }; list.alpha = 1f; pane.alpha = 1f }
            if (!settled) androidx.core.view.OneShotPreDrawListener.add(list) { pose() }
            list.post(::pose)
        }
    }
    private fun heroRow() = Row("hero", 2, model.copy(tracks = model.tracks.filter { it.active }, grid = emptyList(), sections = emptyList()) to model.tracks.size)
    private fun genreTitle() = label(model.title, 40f, 700, lines = 3).apply { setPadding(s.dp(10), s.dp(topInset + 72), s.dp(10), s.dp(22)); letterSpacing = -.03f; androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) }
    private fun moreButton(title: String, click: () -> Unit) = FrameLayout(ui).apply {
        setPadding(s.dp(20), s.dp(12), s.dp(20), s.dp(4))
        addView(StayButton(ui, s.palette(), title, StayButton.Kind.TONAL, action = click), FrameLayout.LayoutParams(-1, s.dp(48)))
    }
    private fun closeMenu() { menu?.dispose(); menu = null }
    private fun showOptions(track: DetailTrack) {
        val screenKey = model.screenKey
        fun run(action: String) { if (screenKey == model.screenKey) emit(action, track.id) }
        closeMenu()
        menu = TrackActionsSheet(expo.modules.playerchrome.stayThemeContext(context, s.dark), track.title, track.artist, track.artwork, model.artwork,
            if (s.dark) androidx.core.graphics.ColorUtils.blendARGB(s.background, s.surface, .55f) else Color.WHITE,
            s.ink, s.subtle, s.primary, "Cerrar", s.colors["motion"] != "off", buildList {
                add(TrackActionsSheet.Action("Reproducir", "play") { run("play") })
                add(TrackActionsSheet.Action("Agregar a cola", "queue") { run("queue") })
                when (track.status) {
                    "downloading" -> add(TrackActionsSheet.Action("Cancelar descarga", "close") { run("cancelDownload") })
                    "done" -> Unit
                    "error" -> add(TrackActionsSheet.Action("Reintentar descarga", "refresh") { run("download") })
                    else -> add(TrackActionsSheet.Action("Descargar", "download") { run("download") })
                }
            }).also { it.show() }
    }
    private inner class TrackHolder(val panel: LinearLayout) : RecyclerView.ViewHolder(panel) {
        private val row = expo.modules.playerchrome.StayPressRow(ui) { s.palette().motion }
        private val sleeve = StaySleeveView(ui).apply { onPressed = StayFlight::toLibrary }
        private val title = label("", 16f, 600).apply { letterSpacing = -.012f }
        private val subtitle = label("", 13.5f, 400, s.subtle)
        private val copy = column()
        private val download = DownloadStateButton(ui).apply { quiet = true }
        private val more = TidalGlyph(s, "more", s.subtle).apply {
            contentDescription = "Opciones de canción"; setPadding(s.dp(13), s.dp(13), s.dp(13), s.dp(13))
            isFocusable = true; setOnClickListener { current?.let(::showOptions) }
        }
        private var current: DetailTrack? = null
        init {
            panel.addView(row, LinearLayout.LayoutParams(-1, -2))
            row.minimumHeight = s.dp(66); row.setPadding(s.dp(20), s.dp(6), s.dp(8), s.dp(6))
            row.sleeve = sleeve; row.addView(sleeve, LinearLayout.LayoutParams(s.dp(72), s.dp(54)))
            copy.addView(title); copy.addView(subtitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.dp(5) })
            row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = s.dp(10) })
            row.addView(download, LinearLayout.LayoutParams(s.dp(48), s.dp(48)))
            row.addView(more, LinearLayout.LayoutParams(s.dp(48), s.dp(48)))
            row.foreground = s.ripple(); row.isFocusable = true
            row.setOnClickListener { current?.let { emit("play", it.id) } }
            row.setOnLongClickListener { current?.let(::showOptions); true }
            download.setOnClickListener { current?.let { emit(if (it.status == "downloading") "cancelDownload" else "download", it.id) } }
        }
        fun bind(value: TrackRow) {
            val t = value.track; current = t
            title.text = t.title; title.setTextColor(if (t.active) s.primary else s.ink)
            val seconds = t.durationMs / 1000
            subtitle.text = t.artist + if (seconds > 0) " · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}" else ""
            subtitle.setTextColor(s.subtle)
            more.ink = s.subtle; more.foreground = s.ripple(24)
            row.foreground = s.ripple(0)
            val album = model.kind == DetailKind.album
            val p = s.palette()
            // On an album every song shares the cover above, so its place in the order stands in for it.
            sleeve.number = if (album) value.index + 1 else 0; sleeve.dress(p)
            sleeve.layoutParams.width = s.dp(if (album) 32 else 72)
            sleeve.onPull = if (album) null else { out -> copy.translationX = -s.dp(12) * (1f - out) }
            if (album) copy.translationX = 0f
            sleeve.bind(t.id, t.artwork, "", StayCover.seed(t.title, t.artist))
            sleeve.play(t.active, t.active)
            sleeve.download(t.id, t.status, (t.progress * 100).toInt())
            row.contentDescription = "${t.title}, ${t.artist}" + if (t.active) ", ${if (t.playing) "Reproduciendo" else "Preparando"}" else ""
            download.isEnabled = t.status != "done"
            download.contentDescription = when (t.status) { "downloading" -> "Cancelar descarga, ${(t.progress * 100).toInt()} por ciento"; "done" -> "Descargada"; "error" -> "Reintentar descarga"; else -> "Descargar" }
            download.accent = if (t.status == "idle") s.subtle else s.primary; download.errorInk = s.palette().error
            download.bind(t.id, t.status, (t.progress * 100).toInt())
        }
    }
    private fun card(link: DetailLink, size: Int, circle: Boolean): View = column().apply {
        val p = s.palette()
        val cover = StaySleeveView(ui).apply {
            round = circle; rest = .8f; dress(p)
            bind("${link.kind}:${link.id}", link.artwork, "", StayCover.seed(link.title, link.subtitle))
        }
        // size 0: as wide as its column.
        addView(object : FrameLayout(ui) {
            override fun onMeasure(w: Int, h: Int) { val wide = MeasureSpec.getSize(w); super.onMeasure(w, MeasureSpec.makeMeasureSpec(if (circle) wide else (wide * .85f).toInt(), MeasureSpec.EXACTLY)) }
        }.apply { addView(cover, FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(if (size > 0) s.dp(size) else -1, -2))
        addView(label(link.title, 15f, 600, lines = 2), LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.dp(12) })
        if (link.subtitle.isNotEmpty()) addView(label(link.subtitle, 13f, 400, s.subtle), LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.dp(4) })
        stayLift(this); isFocusable = true
        contentDescription = listOf(link.title, link.subtitle).filter { it.isNotEmpty() }.joinToString(", "); setOnClickListener { StayFlight.take(cover); navigate(link) }
    }
    private fun rail(section: DetailSection): View = RecyclerView(ui).apply {
        // Room for the record beside each sleeve.
        val extra = if (section.circle) 0 else 26
        layoutManager = LinearLayoutManager(ui, RecyclerView.HORIZONTAL, false)
        setPadding(s.dp(20), 0, s.dp(4), 0); clipToPadding = false; isHorizontalScrollBarEnabled = false
        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = section.items.size
            override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : RecyclerView.ViewHolder(FrameLayout(ui).apply {
                layoutParams = RecyclerView.LayoutParams(s.dp(section.size + extra + 12), -1); setPadding(0, 0, s.dp(12), 0)
            }) {}
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                (holder.itemView as FrameLayout).apply { removeAllViews(); addView(card(section.items[position], section.size + extra, section.circle), FrameLayout.LayoutParams(-1, -2)) }
            }
        }
        layoutParams = FrameLayout.LayoutParams(-1, s.dp(section.size + 92))
    }
    private fun about(about: DetailAbout, expanded: Boolean) = column().apply {
        setPadding(s.dp(4), 0, s.dp(4), 0)
        addView(label(about.biography, 15.5f, 400, s.subtle, if (expanded) Int.MAX_VALUE else 4).apply { setLineSpacing(0f, 1.4f) }, LinearLayout.LayoutParams(-1, -2))
        addView(line().apply {
            minimumHeight = s.dp(48)
            addView(label(if (expanded) "Leer menos" else "Leer más", 14f, 700, s.primary), LinearLayout.LayoutParams(0, -2, 1f))
            addView(label("Wikipedia", 12f, 400, s.subtle))
        })
        isFocusable = true
        contentDescription = "Acerca de ${model.title}. ${about.biography}"
        setOnClickListener { state.toggleAbout(); render() }
    }
    /** The songs' outline while they load, breathing slowly; the cover above is already in its place. */
    private fun loading() = column().apply {
        val genre = model.kind == DetailKind.genre
        setPadding(s.dp(if (genre) 10 else 20), s.dp(if (genre) topInset + 72 else 4), s.dp(if (genre) 10 else 20), 0)
        contentDescription = "Cargando"
        fun bone(width: Int, height: Int, radius: Int) = View(ui).apply { background = s.shape(s.palette().fill, radius); layoutParams = LinearLayout.LayoutParams(if (width < 0) -1 else s.dp(width), s.dp(height)) }
        fun gap(height: Int) = View(ui).apply { layoutParams = LinearLayout.LayoutParams(1, s.dp(height)) }
        if (genre) {
            addView(bone(180, 36, 10)); addView(gap(28))
            repeat(3) { addView(line().apply { repeat(2) { addView(bone(0, 150, 4).apply { layoutParams = LinearLayout.LayoutParams(0, s.dp(150), 1f).apply { marginEnd = s.dp(28) } }) } }); addView(gap(52)) }
        } else repeat(6) { i -> addView(line().apply {
            minimumHeight = s.dp(66); addView(if (model.kind == DetailKind.album) bone(20, 14, 5) else bone(54, 54, 4))
            addView(column().apply { setPadding(s.dp(16), 0, 0, 0); addView(bone(listOf(170, 132, 196)[i % 3], 14, 7)); addView(gap(9)); addView(bone(104, 11, 6)) })
        }) }
        if (s.colors["motion"] != "off" && stayMotionEnabled()) addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            private val breath = android.animation.ObjectAnimator.ofFloat(this@apply, "alpha", 1f, .5f).apply { duration = 900; repeatCount = -1; repeatMode = android.animation.ValueAnimator.REVERSE }
            override fun onViewAttachedToWindow(v: View) = breath.start()
            override fun onViewDetachedFromWindow(v: View) = breath.cancel()
        })
    }
    private inner class DetailAdapter : ListAdapter<Row, RecyclerView.ViewHolder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.key == b.key && a.type == b.type
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }) {
        override fun getItemViewType(position: Int) = getItem(position).type
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            if (type == 5) return TrackHolder(column().apply { layoutParams = RecyclerView.LayoutParams(-1, -2) })
            return object : RecyclerView.ViewHolder(FrameLayout(ui).apply { layoutParams = RecyclerView.LayoutParams(-1, -2) }) {}
        }
        override fun onViewRecycled(holder: RecyclerView.ViewHolder) = stayStill(holder.itemView)
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = getItem(position)
            if (holder is TrackHolder) { holder.bind(row.data as TrackRow); return }
            val container = holder.itemView as FrameLayout
            if (row.type == 2 && model.kind != DetailKind.genre) {
                // One heading for the whole visit: its cover, record and entrance survive every update.
                val hero = container.getChildAt(0) as? StayHero ?: StayHero(ui).also { container.addView(it, FrameLayout.LayoutParams(-1, -2)) }
                container.clipChildren = false; bindHero(hero); return
            }
            container.removeAllViews(); container.setPadding(0, 0, 0, 0)
            if (model.kind == DetailKind.genre) container.layoutParams = StaggeredGridLayoutManager.LayoutParams(-1, -2).apply { isFullSpan = row.type != 7 }
            val view = when (row.type) {
                0 -> loading()
                1 -> StayEmpty(ui).apply {
                    setPadding(s.dp(32), s.dp(topInset + 160), s.dp(32), s.dp(30))
                    show(s.palette(), "${when (model.kind) { DetailKind.artist -> "Artista"; DetailKind.playlist -> "Playlist"; DetailKind.genre -> "Género"; else -> "Álbum" }} no disponible", model.error, "Volver") { emit("back") }
                }
                2 -> genreTitle()
                4 -> heading(row.data.toString(), if (row.key == "tracksTitle") 0 else 32)
                6 -> rail(row.data as DetailSection)
                7 -> {
                    val link = (row.data as Pair<*, *>).second as DetailLink
                    container.setPadding(s.dp(10), 0, s.dp(6), s.dp(24)); card(link, 0, link.kind == DetailKind.artist)
                }
                8 -> moreButton("Cargar más") { state.loadMore(model.grid.size); render() }
                11 -> { val (about, expanded) = row.data as Pair<*, *>; container.setPadding(s.dp(16), 0, s.dp(16), s.dp(8)); about(about as DetailAbout, expanded as Boolean) }
                9 -> moreButton(if (state.expanded) "Mostrar menos" else "Ver ${model.tracks.size - 8} más") { state.toggleTracks(); render() }
                else -> StayEmpty(ui).apply { show(s.palette(), if (model.kind == DetailKind.genre) "Sin resultados" else "Sin canciones") }
            }
            if (view.layoutParams == null) view.layoutParams = FrameLayout.LayoutParams(-1, -2)
            container.addView(view)
        }
    }
    override fun onDetachedFromWindow() { closeMenu(); super.onDetachedFromWindow() }
}
