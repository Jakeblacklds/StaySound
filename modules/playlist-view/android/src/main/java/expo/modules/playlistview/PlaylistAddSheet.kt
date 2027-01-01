package expo.modules.playlistview

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * "Agregar canciones": one search over the listener's library and the catalogue. Library
 * songs join the playlist as they are; catalogue songs join as cloud entries that the
 * playlist can download later. Every add throws the song's disc into the tray at the bottom,
 * which keeps the running count. TypeScript still owns search, playlists and downloads.
 */
internal class AddSongsPanel(
    private val style: PlaylistStyle,
    private val playlistId: String,
    private val catalog: () -> PlaylistCatalog,
    private val act: (action: String, id: String, name: String, requestId: String) -> Unit,
    private val done: () -> Unit,
) : FrameLayout(style.context) {
    private data class Pick(val key: String, val artwork: String, val remote: Boolean)

    private val ui = style.context
    private val main = Handler(Looper.getMainLooper())
    private val session = AddSearch()
    private var filter = "all"
    private var results = emptyList<CatalogSong>()
    private var suggestions = emptyList<CatalogSong>()
    private var suggesting = false
    private var searching = false
    private var error = ""
    private var entranceUntil = 0L
    // The button answers the finger; the store's confirmation arrives a frame or two later.
    private val optimistic = HashMap<String, Boolean>()
    private val picks = ArrayList<Pick>()

    private val column = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
    private val grip = View(ui)
    private val title = style.text("Agregar canciones", 26f, 700).apply { letterSpacing = -.03f; maxLines = 1 }
    private val subtitle = style.text("", 13f, color = style.subtle).apply { maxLines = 1 }
    private val closeGlyph = PlaylistGlyph(style, "down", style.ink)
    private val close = FrameLayout(ui)
    private val dock = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
    private val dockGlyph = PlaylistGlyph(style, "search", style.subtle).apply { interactive = false }
    private val search = EditText(ui)
    private val clearGlyph = PlaylistGlyph(style, "close", style.subtle)
    private val clear = FrameLayout(ui)
    private val filters = Segmented(style, AddSheet.FILTERS) { selectFilter(it, fromChip = true) }
    private val list = RecyclerView(ui)
    private val rows = Rows()
    private val tray = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
    private val stack = FrameLayout(ui)
    private val discs = List(3) { PlaylistArtwork(style, 16) }
    private val count = RollingCount(style, 16f, 700)
    private val countLabel = style.text("", 15f, 700).apply { maxLines = 1 }
    private val pending = style.text("", 12f, color = style.subtle).apply { maxLines = 1 }
    private val finish = style.text("Listo", 14f, 700).apply { gravity = Gravity.CENTER }
    private val ghosts = FrameLayout(ui)
    private var trayUp = false
    private val commit = Runnable { dispatch() }

    init {
        column.addView(FrameLayout(ui).apply {
            addView(grip, LayoutParams(style.dp(36), style.dp(4), Gravity.CENTER))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, LinearLayout.LayoutParams(-1, style.dp(22)))

        val header = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(style.dp(20), style.dp(6), style.dp(10), style.dp(14)) }
        header.addView(LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            addView(title); addView(subtitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(5) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        close.apply {
            addView(closeGlyph, LayoutParams(style.dp(20), style.dp(20), Gravity.CENTER))
            contentDescription = "Cerrar"; isClickable = true; isFocusable = true
            setOnClickListener { done() }
        }
        header.addView(close, LinearLayout.LayoutParams(style.dp(40), style.dp(40)).apply { marginEnd = style.dp(10) })
        column.addView(header, LinearLayout.LayoutParams(-1, -2))

        dock.addView(dockGlyph, LinearLayout.LayoutParams(style.dp(20), style.dp(20)).apply { marginStart = style.dp(16) })
        search.apply {
            hint = "Canción, artista o álbum"
            textSize = 15f; typeface = style.text("", 15f, 600).typeface
            background = null; setSingleLine(true); includeFontPadding = false
            setPadding(style.dp(12), 0, 0, 0)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnFocusChangeListener { _, _ -> paintDock() }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun afterTextChanged(s: Editable?) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { edited(s?.toString().orEmpty()) }
            })
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEARCH) { main.removeCallbacks(commit); dispatch(); hideKeyboard(); true } else false
            }
        }
        dock.addView(search, LinearLayout.LayoutParams(0, -1, 1f))
        clear.apply {
            addView(clearGlyph, LayoutParams(style.dp(18), style.dp(18), Gravity.CENTER))
            contentDescription = "Borrar búsqueda"; isClickable = true; isFocusable = true; visibility = INVISIBLE
            setOnClickListener { search.setText("") }
        }
        dock.addView(clear, LinearLayout.LayoutParams(style.dp(48), style.dp(48)))
        column.addView(dock, LinearLayout.LayoutParams(-1, style.dp(52)).apply { leftMargin = style.dp(20); rightMargin = style.dp(20) })
        column.addView(filters, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = style.dp(20); topMargin = style.dp(14); bottomMargin = style.dp(6)
        })

        list.layoutManager = LinearLayoutManager(ui); list.adapter = rows; list.itemAnimator = null
        list.clipToPadding = false; list.isVerticalScrollBarEnabled = false
        list.setPadding(0, style.dp(4), 0, style.dp(104))
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(view: RecyclerView, state: Int) { if (state == RecyclerView.SCROLL_STATE_DRAGGING) hideKeyboard() }
        })
        column.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(column, LayoutParams(-1, -1))

        discs.forEachIndexed { index, disc ->
            stack.addView(disc, LayoutParams(style.dp(32), style.dp(32), Gravity.CENTER_VERTICAL).apply { marginStart = style.dp(18 * index) })
            disc.visibility = INVISIBLE
        }
        tray.setPadding(style.dp(12), 0, style.dp(10), 0)
        tray.addView(stack, LinearLayout.LayoutParams(style.dp(68), style.dp(36)))
        val words = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        words.addView(LinearLayout(ui).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(count, LinearLayout.LayoutParams(-2, -2)); addView(countLabel, LinearLayout.LayoutParams(-2, -2).apply { marginStart = style.dp(5) })
        })
        words.addView(pending, LinearLayout.LayoutParams(-2, -2).apply { topMargin = style.dp(2) })
        tray.addView(words, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = style.dp(12) })
        finish.apply {
            setPadding(style.dp(20), 0, style.dp(20), 0); isClickable = true; isFocusable = true
            setOnClickListener { done() }
            Motion.lift(this, style.dp(2).toFloat())
        }
        tray.addView(finish, LinearLayout.LayoutParams(-2, style.dp(44)))
        tray.isClickable = true // the list must not scroll through it
        tray.elevation = style.dp(10).toFloat()
        tray.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(tray, LayoutParams(-1, style.dp(64), Gravity.BOTTOM).apply {
            leftMargin = style.dp(16); rightMargin = style.dp(16); bottomMargin = style.dp(16)
        })
        tray.visibility = INVISIBLE
        ghosts.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ghosts, LayoutParams(-1, -1))

        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bottom = maxOf(insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom,
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
            view.setPadding(0, 0, 0, bottom); insets
        }
        paint(); arm(); render()
    }

    // ── state in ────────────────────────────────────────────────────────────

    /** The playlist or library changed underneath the sheet. */
    fun refresh() {
        val playlist = catalog().find(playlistId)
        subtitle.text = playlist?.let { "${it.name} · ${it.entries.size} ${if (it.entries.size == 1) "canción" else "canciones"}" }.orEmpty()
        optimistic.entries.removeAll { (key, value) -> confirmed(key) == value }
        render()
        rows.notifyItemRangeChanged(0, rows.itemCount, STATE)
    }
    fun setDiscover(value: Discover) {
        val offerChanged = suggestions != value.suggestions
        suggestions = value.suggestions; suggesting = value.suggesting
        if (session.accepts(value) && (searching || results != value.results)) {
            results = value.results; searching = false
            error = if (value.status == "error") value.error.ifBlank { "Revisa tu conexión e inténtalo de nuevo." } else ""
            arm(); render(reset = true); return
        }
        if (offerChanged && session.query.isEmpty()) arm()
        render()
    }
    fun paint() {
        setBackgroundColor(style.background)
        grip.background = style.shape(style.alpha(style.ink, 60), 2)
        title.setTextColor(style.ink); subtitle.setTextColor(style.subtle)
        closeGlyph.ink = style.ink
        close.background = style.shape(style.alpha(style.ink, 20), 24); close.foreground = style.ripple(24)
        search.setTextColor(style.ink); search.setHintTextColor(style.subtle)
        clearGlyph.ink = style.subtle; clear.foreground = style.ripple(24)
        paintDock(); filters.repaint()
        val raised = if (style.dark) androidx.core.graphics.ColorUtils.blendARGB(style.background, style.ink, .13f)
            else style.surface
        tray.background = style.shape(raised, 999, if (style.dark) style.alpha(style.ink, 28) else style.outlineVariant)
        tray.elevation = if (style.dark) 0f else style.dp(6).toFloat()
        discs.forEach { it.paint(); it.foreground = style.shape(0, 16, raised).apply { setStroke(style.dp(2), raised) } }
        count.tint(style.ink); countLabel.setTextColor(style.ink); pending.setTextColor(style.subtle)
        finish.background = style.shape(style.primary, 999); finish.foreground = style.ripple(999, onDark = !style.dark); finish.setTextColor(style.onPrimary)
        rows.notifyItemRangeChanged(0, rows.itemCount)
    }
    private fun paintDock() {
        val focused = search.hasFocus()
        val fill = if (style.dark) style.alpha(style.ink, 20) else style.variant
        val border = if (focused) style.primary else if (style.dark) style.alpha(style.ink, 30) else style.outlineVariant
        dock.background = style.shape(fill, 26, border)
        dockGlyph.ink = if (focused) style.primary else style.subtle
    }

    // ── search ──────────────────────────────────────────────────────────────

    private fun edited(text: String) {
        session.edit(text); main.removeCallbacks(commit)
        error = ""; clear.visibility = if (text.isEmpty()) INVISIBLE else VISIBLE
        if (session.query.isEmpty()) { results = emptyList(); searching = false; arm() }
        else { searching = true; main.postDelayed(commit, 300L) }
        render(reset = true)
    }
    private fun dispatch() { if (session.query.isNotEmpty() && session.dispatch()) act("catalogSearch", "", session.query, session.revision.toString()) }
    private fun retry() { session.retry(); searching = true; error = ""; render(); dispatch() }
    private fun selectFilter(id: String, fromChip: Boolean = false) {
        if (!fromChip && !filters.select(id, true)) return
        filter = id; arm(); render(reset = true)
    }
    private fun hideKeyboard() {
        if (!search.hasFocus()) return
        (ui.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(windowToken, 0)
        search.clearFocus()
    }
    private fun focusSearch() {
        search.requestFocus()
        search.post { (ui.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT) }
    }
    /** Rows bound in the next moment rise in one after another instead of appearing at once. */
    private fun arm() { entranceUntil = SystemClock.uptimeMillis() + 650L }
    private fun render(reset: Boolean = false) {
        val next = AddSheet.rows(catalog(), playlistId, session.query, filter, results, searching, error, suggestions, suggesting)
        // Results for the previous query stay readable, settled back, while the next ones load.
        val dim = if (searching && results.isNotEmpty() && filter != "library") .55f else 1f
        if (list.alpha != dim) {
            list.animate().cancel()
            if (Motion.enabled()) list.animate().alpha(dim).setDuration(180L).start() else list.alpha = dim
        }
        rows.submitList(next) { if (reset) list.scrollToPosition(0) }
    }

    // ── adding ──────────────────────────────────────────────────────────────

    private fun confirmed(key: String): Boolean {
        val id = key.substringAfter(':')
        val playlist = catalog().find(playlistId) ?: return false
        return if (key.startsWith("lib:")) playlist.entries.any { it.song.id == id }
            else playlist.entries.any { it.memberId == "tidal_$id" || it.song.tidalId == id }
    }
    private fun added(key: String) = optimistic[key] ?: confirmed(key)
    private fun toggle(row: AddRow, holder: SongHolder) {
        val next = !added(row.key)
        optimistic[row.key] = next
        if (row.song != null) act("toggle", row.song.id, "", "") else act("toggleRemote", row.remote?.id.orEmpty(), "", "")
        holder.state(row)
        if (next) {
            picks.add(Pick(row.key, row.song?.artwork ?: row.remote?.artwork.orEmpty(), row.song == null))
            trayChanged(landing = true); fly(holder.art)
        } else if (picks.removeAll { it.key == row.key }) trayChanged(landing = false)
        // A refused change (playlist became read-only, song vanished) must not leave a false check.
        main.postDelayed({ if (optimistic.remove(row.key) != null) rows.notifyItemRangeChanged(0, rows.itemCount, STATE) }, 2600L)
    }
    private fun trayChanged(landing: Boolean) {
        val total = picks.size
        val remote = picks.count { it.remote }
        count.set(total)
        countLabel.text = if (total == 1) "agregada" else "agregadas"
        pending.text = when (remote) { 0 -> "Ya están en tu playlist"; 1 -> "1 por descargar"; else -> "$remote por descargar" }
        tray.contentDescription = "$total ${countLabel.text}. ${pending.text}"
        val recent = picks.takeLast(discs.size)
        discs.forEachIndexed { index, disc ->
            val pick = recent.getOrNull(index)
            disc.animate().cancel()
            disc.visibility = if (pick == null) INVISIBLE else VISIBLE
            disc.scaleX = 1f; disc.scaleY = 1f; disc.alpha = 1f
            if (pick != null) disc.bind(pick.artwork)
            // The newest disc waits for its ghost to land, then pops into the stack.
            if (pick != null && landing && index == recent.lastIndex && motion()) {
                disc.scaleX = 0f; disc.scaleY = 0f
                disc.animate().scaleX(1f).scaleY(1f).setStartDelay(FLIGHT_MS - 70L).setDuration(420L).setInterpolator(Spring(.5f)).start()
            }
        }
        lift(total > 0)
    }
    private fun motion() = Motion.enabled() && !style.lightweight && isAttachedToWindow
    private fun lift(up: Boolean) {
        if (up == trayUp) return
        trayUp = up
        tray.animate().cancel()
        val hidden = (tray.height + style.dp(40)).toFloat()
        if (!motion()) { tray.visibility = if (up) VISIBLE else INVISIBLE; tray.translationY = 0f; tray.alpha = 1f; return }
        if (up) {
            tray.visibility = VISIBLE; tray.translationY = hidden; tray.alpha = 1f
            tray.animate().translationY(0f).setDuration(560L).setInterpolator(Spring(.62f)).withEndAction(null).start()
        } else tray.animate().translationY(hidden).setDuration(240L).setInterpolator(Motion.EXIT)
            .withEndAction { tray.visibility = INVISIBLE }.start()
    }
    /** The song's disc leaves its row, arcs over the list while it spins and shrinks, and lands on the tray's stack. */
    private fun fly(from: PlaylistArtwork) {
        if (!motion() || !isLaidOut || from.width == 0) return
        val origin = IntArray(2); val base = IntArray(2)
        from.getLocationInWindow(origin); getLocationInWindow(base)
        val size = from.width
        val landed = style.dp(32).toFloat()
        val slot = (picks.size - 1).coerceIn(0, discs.lastIndex)
        val x0 = (origin[0] - base[0]).toFloat(); val y0 = (origin[1] - base[1]).toFloat()
        val x1 = tray.left + stack.left + style.dp(18 * slot) + (landed - size) / 2f
        val y1 = tray.top + stack.top + (stack.height - landed) / 2f + (landed - size) / 2f
        val ghost = ImageView(ui).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(from.image.drawable?.constantState?.newDrawable()?.mutate())
            background = style.shape(style.variant, 999); clipToOutline = true
            elevation = style.dp(12).toFloat()
        }
        ghosts.addView(ghost, LayoutParams(size, size))
        val rise = style.dp(64).toFloat()
        Motion.run(FLIGHT_MS, Motion.STANDARD, end = { ghosts.removeView(ghost) }) { t ->
            ghost.translationX = Motion.arc(t, x0, x1)
            ghost.translationY = Motion.arc(t, y0, y1, rise)
            val scale = Motion.lerp(1f, landed / size, t)
            ghost.scaleX = scale; ghost.scaleY = scale
            ghost.rotation = 200f * t
            ghost.alpha = 1f - Motion.ramp(t, .88f, 1f)
        }
    }

    override fun onDetachedFromWindow() { main.removeCallbacksAndMessages(null); super.onDetachedFromWindow() }

    // ── rows ────────────────────────────────────────────────────────────────

    private inner class SongHolder(val root: LinearLayout, val art: PlaylistArtwork, val name: TextView,
        val detail: TextView, val button: AddStateButton) : RecyclerView.ViewHolder(root) {
        fun state(row: AddRow) {
            val on = added(row.key)
            button.bind(row.key, on)
            art.foreground = if (on) GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(0); setStroke(style.dp(2).coerceAtLeast(1), style.primary)
            } else null
            name.setTextColor(if (on) style.primary else style.ink)
            val label = row.song?.title ?: row.remote?.title.orEmpty()
            button.contentDescription = if (on) "Quitar $label de la playlist" else "Agregar $label a la playlist"
            root.contentDescription = "$label, ${detail.text}" + if (on) ", agregada" else ""
        }
    }
    private inner class PlainHolder(view: View, val name: TextView? = null, val detail: TextView? = null,
        val more: TextView? = null, val skeleton: SkeletonRow? = null) : RecyclerView.ViewHolder(view)

    private inner class Rows : ListAdapter<AddRow, RecyclerView.ViewHolder>(object : DiffUtil.ItemCallback<AddRow>() {
        override fun areItemsTheSame(a: AddRow, b: AddRow) = a.key == b.key
        override fun areContentsTheSame(a: AddRow, b: AddRow) = a == b
    }) {
        override fun getItemViewType(position: Int) = getItem(position).kind
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder = when (type) {
            AddRow.SONG -> {
                val root = LinearLayout(ui).apply {
                    gravity = Gravity.CENTER_VERTICAL; minimumHeight = style.dp(68)
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                    setPadding(style.dp(20), style.dp(8), style.dp(10), style.dp(8)); isFocusable = true
                }
                val art = PlaylistArtwork(style, 4)
                val name = style.text("", 15f, 700).apply { maxLines = 1 }
                val detail = style.text("", 13f, color = style.subtle).apply { maxLines = 1 }
                val button = AddStateButton(style)
                root.addView(art, LinearLayout.LayoutParams(style.dp(48), style.dp(48)))
                root.addView(LinearLayout(ui).apply {
                    orientation = LinearLayout.VERTICAL
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(name, LinearLayout.LayoutParams(-1, -2))
                    addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(4) })
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = style.dp(14); marginEnd = style.dp(8) })
                root.addView(button, LinearLayout.LayoutParams(style.dp(48), style.dp(48)))
                SongHolder(root, art, name, detail, button)
            }
            AddRow.HEADING -> {
                val root = LinearLayout(ui).apply {
                    gravity = Gravity.CENTER_VERTICAL; minimumHeight = style.dp(44)
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                    setPadding(style.dp(20), style.dp(14), style.dp(8), style.dp(2))
                }
                val name = style.text("", 17f, 700).apply { maxLines = 1; ViewCompat.setAccessibilityHeading(this, true) }
                val more = style.text("Ver todo", 13f, 700).apply {
                    setPadding(style.dp(12), style.dp(8), style.dp(12), style.dp(8)); isClickable = true; isFocusable = true
                }
                root.addView(name, LinearLayout.LayoutParams(0, -2, 1f)); root.addView(more, LinearLayout.LayoutParams(-2, -2))
                PlainHolder(root, name, more = more)
            }
            AddRow.SKELETON -> {
                val skeleton = SkeletonRow(style)
                PlainHolder(FrameLayout(ui).apply {
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                    setPadding(style.dp(20), style.dp(10), style.dp(20), style.dp(10))
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(skeleton, LayoutParams(-1, -2))
                }, skeleton = skeleton)
            }
            else -> {
                val root = LinearLayout(ui).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                    setPadding(style.dp(36), style.dp(44), style.dp(36), style.dp(20))
                }
                val name = style.text("", 19f, 700).apply { gravity = Gravity.CENTER; maxLines = 2; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
                val detail = style.text("", 14f, color = style.subtle).apply { gravity = Gravity.CENTER; maxLines = 4; setLineSpacing(0f, 1.25f) }
                val more = style.text("", 14f, 700).apply {
                    gravity = Gravity.CENTER; setPadding(style.dp(22), 0, style.dp(22), 0); isClickable = true; isFocusable = true
                    Motion.lift(this, style.dp(2).toFloat())
                }
                root.addView(name, LinearLayout.LayoutParams(-1, -2))
                root.addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(8) })
                root.addView(more, LinearLayout.LayoutParams(-2, style.dp(44)).apply { topMargin = style.dp(20) })
                PlainHolder(root, name, detail, more)
            }
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) { bind(holder, getItem(position)); enter(holder, position) }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && holder is SongHolder) { holder.state(getItem(position)); return }
            bind(holder, getItem(position)); if (payloads.isEmpty()) enter(holder, position)
        }
        private fun enter(holder: RecyclerView.ViewHolder, position: Int) {
            if (!Motion.enabled() || style.lightweight || SystemClock.uptimeMillis() > entranceUntil || position > 11) Motion.rest(holder.itemView)
            else Motion.enter(holder.itemView, position, style.dp(18).toFloat())
        }
        private fun bind(holder: RecyclerView.ViewHolder, row: AddRow) {
            if (holder is SongHolder) {
                holder.name.text = row.song?.title ?: row.remote?.title.orEmpty()
                holder.detail.text = row.song?.subtitle ?: row.remote?.subtitle.orEmpty()
                holder.detail.setTextColor(style.subtle)
                holder.art.bind(row.song?.artwork ?: row.remote?.artwork.orEmpty(), expo.modules.playerchrome.StayCover.seed(row.song?.title ?: row.remote?.title.orEmpty(), row.song?.artist ?: row.remote?.artist.orEmpty()))
                holder.root.foreground = style.ripple(0)
                holder.state(row)
                holder.root.setOnClickListener { toggle(row, holder) }
                holder.button.setOnClickListener { toggle(row, holder) }
                return
            }
            holder as PlainHolder
            holder.skeleton?.let { it.index = row.index; it.invalidate(); return }
            holder.name?.text = if (row.kind == AddRow.HEADING) row.title.uppercase() else row.title
            holder.name?.setTextColor(if (row.kind == AddRow.HEADING) style.subtle else style.ink)
            holder.detail?.apply { text = row.detail; setTextColor(style.subtle); visibility = if (row.detail.isEmpty()) GONE else VISIBLE }
            holder.more?.apply {
                visibility = if (row.action.isEmpty()) GONE else VISIBLE
                if (row.kind == AddRow.HEADING) {
                    setTextColor(style.ink); foreground = style.ripple(18)
                    contentDescription = "Ver todo: ${row.title}"
                    setOnClickListener { selectFilter(row.action) }
                } else {
                    text = if (row.action == "retry") "Reintentar" else "Buscar en el catálogo"
                    background = style.shape(style.primary, 999); setTextColor(style.onPrimary)
                    setOnClickListener { if (row.action == "retry") retry() else { selectFilter("catalog"); focusSearch() } }
                }
            }
        }
        override fun onViewRecycled(holder: RecyclerView.ViewHolder) { Motion.rest(holder.itemView); super.onViewRecycled(holder) }
    }

    private companion object { const val STATE = "state"; const val FLIGHT_MS = 540L }
}

/** Hosts [AddSongsPanel] as a near-full-height sheet: its own window, so Back and the keyboard behave. */
internal class AddSongsSheet(context: Context, private val style: PlaylistStyle, val panel: AddSongsPanel) : BottomSheetDialog(context) {
    init {
        setContentView(panel, ViewGroup.LayoutParams(-1, -1))
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        behavior.maxWidth = style.dp(640); behavior.skipCollapsed = true
        dismissWithAnimation = Motion.enabled() && !style.lightweight
        setOnShowListener {
            val sheet = findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet) ?: return@setOnShowListener
            paint()
            val parent = sheet.parent as? View
            // Fill the window below the status bar, and follow it when the keyboard resizes it.
            fun fit() {
                val available = parent?.height ?: return
                val top = ViewCompat.getRootWindowInsets(sheet)?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: style.dp(24)
                val height = available - top - style.dp(10)
                if (height > 0 && sheet.layoutParams.height != height) { sheet.layoutParams.height = height; sheet.requestLayout() }
            }
            parent?.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom -> if (bottom - top != oldBottom - oldTop) sheet.post { fit() } }
            fit()
            behavior.peekHeight = parent?.height ?: style.dp(2000)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            ViewCompat.requestApplyInsets(panel)
        }
    }
    fun paint() {
        expo.modules.playerchrome.stayStyleBottomSheet(this, style.background, style.dark, style.dp(28).toFloat())
        findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)?.clipToOutline = true
    }
}
