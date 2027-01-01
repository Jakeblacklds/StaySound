package expo.modules.libraryview

import expo.modules.playerchrome.stayIcon
import expo.modules.playerchrome.StayButton
import expo.modules.playerchrome.StayEmpty
import expo.modules.playerchrome.StayOption
import expo.modules.playerchrome.StayPalette
import expo.modules.playerchrome.StaySheet
import expo.modules.playerchrome.StaySpinner
import expo.modules.playerchrome.TrackActionsSheet
import expo.modules.playerchrome.stayArrive
import android.animation.ValueAnimator
import android.os.Build
import androidx.core.view.ViewCompat
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import com.facebook.react.common.assets.ReactFontManager
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import expo.modules.playerchrome.PlayDisc
import expo.modules.playerchrome.StayCrate
import expo.modules.playerchrome.StayFlight
import expo.modules.playerchrome.StayHero
import expo.modules.playerchrome.StayIndexRail
import expo.modules.playerchrome.StayRound
import expo.modules.playerchrome.StaySleeveView
import expo.modules.playerchrome.StayWords
import expo.modules.playerchrome.stayCascade
import expo.modules.playerchrome.stayMono
import expo.modules.playerchrome.stayStill
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/** A native island: only catalog revisions and explicit user actions cross into JS. */
class LibraryView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val ui = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val main = Handler(Looper.getMainLooper())
    private var worker: ExecutorService? = null
    private var work: Future<*>? = null
    private var generation = 0
    private var rawCatalog = "{}"
    private var catalog = LibraryCatalog()
    private data class ParsedCatalog(val raw: String, val locale: String, val catalog: LibraryCatalog)
    // Detach/reattach may overlap a cancelled worker. Each worker owns its cache.
    private val parsed = ThreadLocal<ParsedCatalog>()
    private var labels = emptyMap<String, String>()
    private var colors = emptyMap<String, String>()
    private data class SongPalette(val fill: Int, val title: Int, val secondary: Int,
        val activeTitle: Int, val activeSecondary: Int, val favorite: Int, val activeFavorite: Int)
    private var songPalette = buildSongPalette()
    private var tab = "songs"
    private var query = ""
    private var currentTrack = ""
    private var scanning = false
    private var playbackOptions = emptyMap<String, Any>()
    private var loadFailed = false
    private var filtering = false
    private var sectionTransition = false
    private val motionEnabled get() = colors["motion"] != "off" && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())
    private var searchOpen = false
    private var resetScroll = false
    private var sheet: StaySheet? = null
    private var trackSheet: TrackActionsSheet? = null
    private val toolbar = LinearLayout(ui)
    private val words = StayWords(ui) { selectTab(TABS[it]) }
    private val search = EditText(ui)
    private val searchToggle = ImageButton(ui)
    private val content = Pager()
    private val layout = GridLayoutManager(ui, 1)
    private val rows = LibraryAdapter()
    private val list = RecyclerView(ui)
    private val rail = StayIndexRail(ui, ::jumpTo).apply { visibility = GONE }
    private var playing = false
    /** Which way the next section comes in from: 1 from the right, -1 from the left. */
    private var direction = 1
    private var arrived = false
    private val loadingIndicator = StaySpinner(ui).apply { visibility = GONE }
    private val showLoading = Runnable {
        if (filtering && rows.itemCount == 0 && isAttachedToWindow) loadingIndicator.visibility = VISIBLE
    }
    private val empty = FrameLayout(ui)
    private val emptyState = StayEmpty(ui)
    private val submitWork = Runnable { filter() }
    // Picking songs to pass on: a long press starts it, taps add or remove, the bar takes the toolbar's place.
    private val selected = LinkedHashSet<String>()
    private val selecting get() = selected.isNotEmpty()
    private val selectionBar = LinearLayout(ui)
    private val selectionClose = ImageButton(ui)
    private val selectionCount = text(17f, true)
    private val selectionAll = TextView(ui)
    private val selectionPass by lazy { StayButton(ui, palette(pageColor), label("pass"), icon = "phone") { passSelection() } }
    /** Back stops choosing before it leaves the page. */
    private val selectionBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = clearSelection()
    }

    init {
        orientation = VERTICAL
        toolbar.gravity = Gravity.CENTER_VERTICAL
        toolbar.setPadding(dp(20), dp(18), dp(10), dp(10))
        toolbar.minimumHeight = dp(80)
        toolbar.addView(words, LayoutParams(0, -2, 1f))
        search.apply {
            visibility = GONE
            setSingleLine(true)
            textSize = 16f
            setPadding(dp(14), 0, dp(14), 0)
            minimumHeight = dp(48)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s?.toString().orEmpty()
                    resetScroll = true
                    scheduleFilter(100)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
            setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        }
        toolbar.addView(search, LayoutParams(0, -2, 1f))
        searchToggle.setPadding(dp(13), dp(13), dp(13), dp(13))
        searchToggle.setOnClickListener { toggleSearch() }
        toolbar.addView(searchToggle, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) })
        addView(toolbar, LayoutParams(-1, -2))
        selectionBar.apply {
            visibility = GONE
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(18), dp(16), dp(10)); minimumHeight = dp(80)
            selectionClose.setPadding(dp(13), dp(13), dp(13), dp(13))
            selectionClose.setOnClickListener { clearSelection() }
            addView(selectionClose, LayoutParams(dp(48), dp(48)))
            addView(selectionCount, LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            selectionAll.apply {
                textSize = 14f; typeface = font(600); gravity = Gravity.CENTER
                minHeight = dp(48); setPadding(dp(14), 0, dp(14), 0)
                setOnClickListener { selectAllSongs() }
            }
            addView(selectionAll, LayoutParams(-2, -2))
            addView(selectionPass, LayoutParams(-2, dp(48)).apply { marginStart = dp(4) })
        }
        addView(selectionBar, LayoutParams(-1, -2))
        list.layoutManager = layout
        list.adapter = rows
        list.itemAnimator = null // No change animation competes with a fling or playback highlight.
        list.clipToPadding = false
        list.setPadding(dp(SIDE), 0, dp(SIDE), dp(120))
        list.setHasFixedSize(true)
        layout.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() { override fun getSpanSize(position: Int) = spanOf(position) }
        list.isVerticalScrollBarEnabled = false
        content.addView(list, FrameLayout.LayoutParams(-1, -1))
        content.addView(rail, FrameLayout.LayoutParams(dp(150), -1, Gravity.END))
        empty.addView(emptyState, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        content.addView(empty, FrameLayout.LayoutParams(-1, -1))
        content.addView(loadingIndicator, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        addView(content, LayoutParams(-1, 0, 1f))
        updateChrome()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun font(weight: Int) = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
    private fun text(size: Float, bold: Boolean = false) = TextView(ui).apply {
        textSize = size
        includeFontPadding = false
        typeface = font(if (bold) 700 else 500)
    }
    private fun label(key: String) = labels[key].orEmpty()
    private fun color(key: String, fallback: Int = Color.TRANSPARENT): Int =
        runCatching { Color.parseColor(colors[key]) }.getOrDefault(fallback)
    private fun readable(ink: Int, background: Int): Int {
        val opaqueInk = ColorUtils.setAlphaComponent(ink, 255)
        if (ColorUtils.calculateContrast(opaqueInk, background) >= 4.5) return opaqueInk
        val target = if (ColorUtils.calculateContrast(Color.WHITE, background) >=
            ColorUtils.calculateContrast(Color.BLACK, background)) Color.WHITE else Color.BLACK
        for (step in 1..20) {
            val candidate = ColorUtils.blendARGB(opaqueInk, target, step / 20f)
            if (ColorUtils.calculateContrast(candidate, background) >= 4.5) return candidate
        }
        return target
    }
    private val isDark get() = expo.modules.playerchrome.stayIsDark(colors, color("background", if (expo.modules.playerchrome.staySystemIsDark(context)) Color.BLACK else Color.WHITE))
    private fun buildSongPalette(): SongPalette {
        val background = ColorUtils.setAlphaComponent(color("background", if (isDark) Color.BLACK else Color.WHITE), 255)
        // Light mode needs stronger container opacity so playing/selected rows stay unmistakable on white.
        val fill = ColorUtils.setAlphaComponent(color("primaryContainer", color("surfaceVariant", Color.DKGRAY)), if (isDark) 102 else 185)
        val activeBackground = ColorUtils.compositeColors(fill, background)
        val title = readable(color("onSurface", if (isDark) Color.WHITE else Color.rgb(11, 11, 12)), background)
        val secondary = color("onSurfaceVariant", title)
        return SongPalette(fill, title, readable(secondary, background),
            readable(color("onPrimaryContainer", title), activeBackground),
            readable(secondary, activeBackground),
            readable(color("primary", title), background),
            readable(color("primary", title), activeBackground))
    }
    private fun shape(fill: Int, radius: Int = 24, stroke: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke != Color.TRANSPARENT) setStroke(dp(1).coerceAtLeast(1), stroke)
    }
    private fun ripple(fill: Int, radius: Int = 12): RippleDrawable {
        val bg = color("background", if (isDark) Color.BLACK else Color.WHITE)
        val tint = expo.modules.playerchrome.stayReadableAccent(color("primary", color("onSurface", Color.GRAY)), bg, isDark)
        return RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(tint, if (isDark) 38 else 28)),
            shape(fill, radius), shape(Color.WHITE, radius),
        )
    }
    private val pageColor get() = color("background", if (isDark) Color.BLACK else Color.WHITE)
    private val sheetColor get() = if (isDark) ColorUtils.blendARGB(color("background"), color("surfaceVariant"), .55f) else color("surface", Color.WHITE)
    private fun palette(on: Int) = StayPalette(on, color("onSurface", if (isDark) Color.WHITE else Color.rgb(11, 11, 12)),
        color("onSurfaceVariant", if (isDark) Color.LTGRAY else Color.rgb(94, 94, 100)), color("primary", if (isDark) Color.WHITE else Color.BLACK), isDark, motion = motionEnabled)
    private fun open(next: StaySheet) { sheet?.dispose(); sheet = next }
    private fun emit(action: String, id: String = "", value: String = "") {
        onAction(mapOf("action" to action, "id" to id, "value" to value))
    }

    fun setCatalog(value: String) { rawCatalog = value; scheduleFilter() }
    fun setPlaybackOptions(value: Map<String, Any>) { playbackOptions = value }
    fun setLabels(value: Map<String, String>) {
        labels = value
        updateChrome()
        rows.notifyItemRangeChanged(0, rows.itemCount, "appearance")
        scheduleFilter()
    }
    // Album palettes ease across the page instead of repainting in a single frame.
    private val appearance = expo.modules.playerchrome.AppearanceTween(this) { applyAppearance(it) }
    fun setAppearance(value: Map<String, String>) = appearance.set(value)
    private fun applyAppearance(value: Map<String, String>) {
        colors = value
        setBackgroundColor(color("background", if (isDark) Color.BLACK else Color.WHITE))
        if (!motionEnabled) {
            list.animate().cancel(); list.alpha = 1f; list.translationX = 0f
            search.animate().cancel(); search.alpha = 1f; search.translationX = 0f
        }
        songPalette = buildSongPalette()
        updateChrome()
        rows.notifyItemRangeChanged(0, rows.itemCount, "appearance")
    }
    fun setScanning(value: Boolean) {
        val finished = scanning && !value
        scanning = value
        updateEmpty()
        if (finished && tab == "artists") emit("artistsVisible")
    }
    private var topInset = 0
    fun setTopInset(value: Double) {
        topInset = dp(value.toInt().coerceAtLeast(0))
        toolbar.setPadding(toolbar.paddingLeft, topInset + dp(18), toolbar.paddingRight, toolbar.paddingBottom)
        toolbar.minimumHeight = topInset + dp(80)
        selectionBar.setPadding(selectionBar.paddingLeft, topInset + dp(18), selectionBar.paddingRight, selectionBar.paddingBottom)
        selectionBar.minimumHeight = topInset + dp(80)
    }
    fun setBottomInset(value: Double) {
        val bottom = dp(value.toInt().coerceAtLeast(0))
        list.setPadding(dp(SIDE), 0, dp(SIDE), bottom)
        rail.setPadding(0, 0, 0, 0)
        (rail.layoutParams as FrameLayout.LayoutParams).bottomMargin = bottom; rail.requestLayout()
        empty.setPadding(0, dp(16), 0, bottom)
    }
    /** Paused, the record stays out of its sleeve but stops turning. */
    fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        rows.currentList.forEachIndexed { index, item -> if (item.type == LibraryRow.SONG && item.id == currentTrack) rows.notifyItemChanged(index, "playing") }
    }
    fun setCurrentTrack(value: String) {
        val previous = currentTrack
        currentTrack = value
        // A playback change only rebinds the old and new rows, not the catalog.
        rows.currentList.forEachIndexed { index, item ->
            if (item.type == LibraryRow.SONG && (item.id == previous || item.id == value))
                rows.notifyItemChanged(index, "playing")
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        worker = Executors.newSingleThreadExecutor()
        runCatching { LibraryPlaybackController.instance?.connect() }
        (appContext.currentActivity as? androidx.activity.ComponentActivity)?.let { it.onBackPressedDispatcher.addCallback(it, selectionBack) }
        scheduleFilter()
    }
    override fun onDetachedFromWindow() {
        selectionBack.remove()
        generation++
        list.animate().cancel(); list.alpha = 1f; list.translationX = 0f
        search.animate().cancel(); search.alpha = 1f; search.translationX = 0f
        main.removeCallbacksAndMessages(null)
        work?.cancel(true)
        worker?.shutdownNow()
        worker = null
        sheet?.dispose(); sheet = null
        trackSheet?.dispose(); trackSheet = null
        super.onDetachedFromWindow()
    }

    private fun scheduleFilter(delay: Long = 0) {
        filtering = true
        generation++ // Invalidate in-flight work immediately, including during debounce.
        main.removeCallbacks(submitWork)
        if (isAttachedToWindow) {
            main.postDelayed(submitWork, delay)
            main.removeCallbacks(showLoading)
            if (rows.itemCount == 0) main.postDelayed(showLoading, 180L)
        }
    }
    private fun filter() {
        val version = generation
        val snapshot = rawCatalog
        val selectedTab = tab
        val searchQuery = query
        val localeTag = labels["locale"] ?: "es-MX"
        work?.cancel(true)
        work = worker?.submit {
            try {
                val cached = parsed.get()
                val nextCatalog = if (cached?.raw == snapshot && cached.locale == localeTag) cached.catalog
                    else LibraryCatalog.parse(snapshot, Locale.forLanguageTag(localeTag)).also {
                        parsed.set(ParsedCatalog(snapshot, localeTag, it))
                    }
                val result = LibraryCatalog.rows(selectedTab, nextCatalog.search(selectedTab, searchQuery), searchQuery.isBlank())
                val letters = result.filter { it.type == LibraryRow.LETTER }.map { it.letter }
                main.post {
                    if (version != generation || !isAttachedToWindow) return@post
                    catalog = nextCatalog
                    loadFailed = false
                    rows.submitList(result) {
                        if (version == generation) {
                            rail.setLetters(letters)
                            if (resetScroll) list.scrollToPosition(0)
                            resetScroll = false
                            filtering = false
                            updateEmpty()
                            if (sectionTransition || !arrived) {
                                val section = sectionTransition
                                sectionTransition = false; arrived = arrived || result.isNotEmpty()
                                list.animate().cancel(); list.alpha = 1f; list.translationX = 0f
                                if (motionEnabled && result.isNotEmpty()) {
                                    // The new section slides in from the side its word is on, and its rows settle one by one.
                                    if (section) {
                                        list.alpha = 0f; list.translationX = direction * width * .22f
                                        list.animate().alpha(1f).translationX(0f).setDuration(420L).setInterpolator(LibraryPressRow.SETTLE).start()
                                    }
                                    list.post { stayCascade(list, 0L, if (section) 18f else 36f) }
                                }
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // Detach or a newer catalog superseded this work.
            } catch (_: Exception) {
                main.post {
                    if (version == generation && isAttachedToWindow) {
                        loadFailed = true
                        filtering = false; sectionTransition = false
                        updateEmpty()
                    }
                }
            }
        }
    }

    private var tabRequest = ""
    /** Home's shortcuts open the library on a tab: "albums#3". The suffix makes repeats count. */
    fun requestTab(value: String) {
        if (value == tabRequest) return
        tabRequest = value
        value.substringBefore('#').takeIf { it in setOf("songs", "albums", "artists") }?.let { selectTab(it) }
    }
    private fun selectTab(value: String) {
        if (tab == value) { words.select(TABS.indexOf(tab), motionEnabled); return }
        clearSelection()
        direction = if (TABS.indexOf(value) > TABS.indexOf(tab)) 1 else -1
        tab = value
        sectionTransition = true; filtering = true
        list.animate().cancel()
        resetScroll = true
        words.select(TABS.indexOf(value), motionEnabled)
        // Clear before changing the span count so song holders never render as grid cards.
        rows.submitList(null); rail.setLetters(emptyList()); rail.visibility = GONE
        applyColumns(width)
        updateChrome()
        scheduleFilter()
        if (tab == "artists") emit("artistsVisible")
    }
    private fun applyColumns(pixels: Int) {
        layout.spanCount = when (tab) { "songs" -> songColumns(pixels); "albums" -> gridColumns(pixels); else -> artistColumns(pixels) }
    }
    /** Unfolded, songs read as two columns of rows instead of one line stretched across the screen. */
    private fun songColumns(pixels: Int) = if (pixels / resources.displayMetrics.density >= 600f) 2 else 1
    private fun artistColumns(pixels: Int) = if (pixels / resources.displayMetrics.density >= 600f) 12 else 6
    private fun gridColumns(pixels: Int): Int {
        val widthDp = pixels / resources.displayMetrics.density
        val minimumCardWidth = 156f * resources.configuration.fontScale.coerceAtLeast(1f)
        return ((widthDp - 32f) / minimumCardWidth).toInt().coerceAtLeast(1)
    }
    private fun spanOf(position: Int): Int {
        val row = rows.currentList.getOrNull(position) ?: return 1
        return when (row.type) {
            LibraryRow.SONG, LibraryRow.ALBUM -> 1
            LibraryRow.ARTIST -> row.span.coerceIn(1, layout.spanCount)
            else -> layout.spanCount
        }
    }
    private fun jumpTo(letter: String) {
        val at = rows.currentList.indexOfFirst { it.type == LibraryRow.LETTER && it.letter == letter }
        if (at >= 0) { list.stopScroll(); layout.scrollToPositionWithOffset(at, 0) }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyColumns(w)
    }

    /** Dragging the page sideways moves to the next section, and the title is sung along with the finger. */
    private inner class Pager : FrameLayout(ui) {
        private val slop = android.view.ViewConfiguration.get(context).scaledPagingTouchSlop
        private var downX = 0f; private var downY = 0f; private var allowed = false; private var dragging = false
        private var tracker: android.view.VelocityTracker? = null
        private fun crateUnder(y: Float): Boolean {
            for (i in 0 until list.childCount) { val child = list.getChildAt(i); if (child is StayCrate && y < child.bottom) return true }
            return false
        }
        override fun onInterceptTouchEvent(event: android.view.MotionEvent): Boolean {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = event.x; downY = event.y; dragging = false
                    tracker?.recycle(); tracker = android.view.VelocityTracker.obtain().also { it.addMovement(event) }
                    allowed = !searchOpen && !selecting && !crateUnder(event.y) && event.x > dp(24) && event.x < width - dp(28)
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(event)
                    val dx = event.x - downX; val dy = event.y - downY
                    if (allowed && kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.6f) {
                        dragging = true; downX = event.x; parent?.requestDisallowInterceptTouchEvent(true); return true
                    }
                }
            }
            return false
        }
        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (!dragging) return super.onTouchEvent(event)
            tracker?.addMovement(event)
            val index = TABS.indexOf(tab); val dx = event.x - downX
            val blocked = (index == 0 && dx > 0) || (index == TABS.lastIndex && dx < 0)
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    list.translationX = dx * if (blocked) .18f else .5f
                    if (!blocked) { list.alpha = 1f - .5f * (kotlin.math.abs(dx) / width).coerceIn(0f, 1f); words.drag(index - dx / width) }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    tracker?.computeCurrentVelocity(1000); val speed = tracker?.xVelocity ?: 0f
                    tracker?.recycle(); tracker = null; dragging = false
                    val goes = event.actionMasked == android.view.MotionEvent.ACTION_UP && !blocked &&
                        (kotlin.math.abs(dx) > width * .3f || (kotlin.math.abs(speed) > dp(500) && speed * dx > 0))
                    if (goes) { performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); selectTab(TABS[index + if (dx < 0) 1 else -1]) }
                    else {
                        words.select(index, motionEnabled)
                        list.animate().translationX(0f).alpha(1f).setDuration(if (motionEnabled) 320L else 0L).setInterpolator(LibraryPressRow.SETTLE).start()
                    }
                }
            }
            return true
        }
    }
    private fun toggleSearch() {
        searchOpen = !searchOpen
        search.visibility = if (searchOpen) VISIBLE else GONE
        words.visibility = if (searchOpen) GONE else VISIBLE
        if (!searchOpen) stayArrive(words, 0f, motionEnabled)
        search.animate().cancel(); search.alpha = 1f; search.translationX = 0f
        if (searchOpen) {
            if (motionEnabled) {
                search.alpha = .7f; search.translationX = dp(8).toFloat()
                search.animate().alpha(1f).translationX(0f).setDuration(220L)
                    .setInterpolator(LibraryPressRow.SETTLE).start()
            }
            search.requestFocus()
            search.post { (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(search, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            search.setText("")
            search.clearFocus()
            hideKeyboard()
        }
        updateChrome()
    }
    private fun hideKeyboard() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
    }
    private fun toggleSelection(entry: LibraryEntry) {
        if (entry.kind != "songs") return
        if (!selected.remove(entry.id)) selected += entry.id
        if (selected.size <= 1) list.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        updateChrome()
        // Starting or ending a selection repaints every row (the options buttons step aside); otherwise only this one.
        if (selected.size <= 1) rows.notifyItemRangeChanged(0, rows.itemCount, "selection")
        else rows.currentList.forEachIndexed { index, item -> if (item.id == entry.id && item.type == LibraryRow.SONG) rows.notifyItemChanged(index, "selection") }
    }
    /** Leaving the page (another tab, the player) ends the choosing. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) clearSelection()
    }
    /** Every song showing now, so a search narrows what "Todas" means. */
    private fun selectAllSongs() {
        val showing = rows.currentList.filter { it.type == LibraryRow.SONG }.map { it.id }
        if (showing.all { it in selected }) selected.removeAll(showing.toSet()) else selected += showing
        updateChrome()
        rows.notifyItemRangeChanged(0, rows.itemCount, "selection")
    }
    private fun clearSelection() {
        if (!selecting) return
        selected.clear()
        updateChrome()
        rows.notifyItemRangeChanged(0, rows.itemCount, "selection")
    }
    private fun passSelection() {
        if (!selecting) return
        emit("nearbySend", value = selected.joinToString(","))
        clearSelection()
    }
    private fun paintSelection() {
        selectionCount.text = label(if (selected.size == 1) "selectedOne" else "selectedMany").replace("{n}", selected.size.toString())
        val showing = rows.currentList.filter { it.type == LibraryRow.SONG }
        selectionAll.text = label(if (showing.isNotEmpty() && showing.all { it.id in selected }) "selectNone" else "selectAll")
    }
    private fun updateChrome() {
        val bg = color("background", if (isDark) Color.BLACK else Color.WHITE)
        val ink = color("onSurface", if (isDark) Color.WHITE else Color.rgb(11, 11, 12))
        val muted = color("onSurfaceVariant", if (isDark) Color.LTGRAY else Color.rgb(94, 94, 100))
        val safePrimary = expo.modules.playerchrome.stayReadableAccent(color("primary", ink), bg, isDark)
        val hairline = color("outlineVariant", expo.modules.playerchrome.stayHairline(ink, isDark))
        selectionBack.isEnabled = selecting
        if (selecting != (selectionBar.visibility == VISIBLE)) {
            toolbar.visibility = if (selecting) GONE else VISIBLE
            selectionBar.visibility = if (selecting) VISIBLE else GONE
            // The bar drops into the toolbar's place, and the toolbar comes back up into its own.
            stayArrive(if (selecting) selectionBar else toolbar, if (selecting) -8f else 8f, motionEnabled)
        }
        selectionClose.setImageDrawable(ui.stayIcon("close"))
        selectionClose.imageTintList = ColorStateList.valueOf(ink)
        selectionClose.background = ripple(Color.TRANSPARENT, 24)
        selectionClose.contentDescription = label("cancelSelection")
        selectionCount.setTextColor(ink)
        selectionAll.setTextColor(safePrimary)
        selectionAll.background = ripple(Color.TRANSPARENT, 16)
        selectionPass.label = label("pass"); selectionPass.paint(palette(bg))
        if (selecting) paintSelection()
        words.setWords(TABS.map { label(it) })
        words.ink = color("onBackground", ink); words.muted = ColorUtils.blendARGB(bg, muted, .72f); words.motion = motionEnabled
        rail.ink = ink; rail.muted = muted; rail.fill = ColorUtils.blendARGB(bg, ink, if (isDark) .16f else .10f)
        search.hint = label("search")
        search.setTextColor(ink)
        search.setHintTextColor(muted)
        search.background = shape(color("surfaceVariant"), 16, if (isDark) Color.TRANSPARENT else hairline)
        searchToggle.setImageDrawable(ui.stayIcon(if (searchOpen) "close" else "search"))
        searchToggle.imageTintList = ColorStateList.valueOf(ink)
        searchToggle.background = ripple(Color.TRANSPARENT, 24)
        searchToggle.contentDescription = label(if (searchOpen) "closeSearch" else "search")
        loadingIndicator.ink = muted
        updateEmpty()
    }
    private fun updateEmpty() {
        if (!filtering) {
            main.removeCallbacks(showLoading)
            loadingIndicator.visibility = GONE
        }
        val show = loadFailed || rows.itemCount == 0
        empty.visibility = if (show && !filtering) VISIBLE else GONE
        list.visibility = if (show) GONE else VISIBLE
        if (show) rail.visibility = GONE
        val noEntries = catalog.entries(tab).isEmpty()
        emptyState.show(palette(pageColor), label(if (loadFailed) "loadError" else if (noEntries) "$tab.none.title" else "noResults"),
            action = if (loadFailed) label("retry") else if (noEntries) label("scan") else "", busy = scanning && !loadFailed) {
            if (loadFailed) scheduleFilter() else showScanFolders()
        }
    }
    private fun showScanFolders() {
        // "pick" asks JS to open the system folder picker; a folder picked before is offered again by name.
        val paths = mutableListOf("/storage/emulated/0/Download/", "/storage/emulated/0/Music/", "")
        val names = mutableListOf(label("downloads"), label("music"), label("allFolders"))
        val current = labels["scanFolder"]
        if (current != null && current !in paths) { paths += current; names += label("scanFolderName") }
        paths += "pick"; names += label("pickFolder")
        open(StaySheet.choose(context, palette(sheetColor), label("scanWhere"), paths.mapIndexed { index, path ->
            StayOption(names[index], selected = path == current) { emit("scan", value = path) }
        }, label("cancel")))
    }
    private fun showActions(entry: LibraryEntry) {
        trackSheet?.dispose()
        val themed = expo.modules.playerchrome.stayThemeContext(context, isDark)
        trackSheet = TrackActionsSheet(themed, entry.title, entry.subtitle, entry.displayArtwork, entry.fallbackThumbnail,
            sheetColor,
            color("onSurface"), color("onSurfaceVariant"), color("primary"), label("cancel"), motionEnabled,
            listOf("queue", "playlist", "remove", "deleteFile").map { action ->
                TrackActionsSheet.Action(label(action), when (action) {
                    "queue" -> "queue"; "playlist" -> "playlist-add"; else -> "trash"
                },
                    destructive = action == "remove" || action == "deleteFile") {
                when (action) {
                    "queue" -> emit("queue", entry.id)
                    "playlist" -> showPlaylists(entry)
                    else -> confirmRemoval(entry, action == "deleteFile")
                }
            } }, entry.coverSeed).also { it.show() }
    }
    private fun showPlaylists(entry: LibraryEntry) = open(StaySheet.addToPlaylist(context, palette(sheetColor),
        catalog.playlists.map { it.id to it.name }, label("playlist"), label("newPlaylist"), label("playlistName"),
        label("create"), label("cancel"), { emit("playlist", entry.id, it) }) { emit("createPlaylist", entry.id, it) })
    private fun confirmRemoval(entry: LibraryEntry, file: Boolean) {
        val action = if (file) "deleteFile" else "remove"
        open(StaySheet.confirm(context, palette(sheetColor), label(action),
            label(if (file) "deleteFileMessage" else "removeMessage").replace("{title}", entry.title),
            label(if (file) "delete" else "take"), label("cancel"), destructive = true) { emit(action, entry.id) })
    }

    private fun playSong(id: String) {
        val options = playbackOptions
        val shuffle = options["shuffle"] as? Boolean ?: false
        val playableSongs = catalog.songs.mapNotNull { it.playback?.takeIf(PlaybackTrack::playable) }
        val signature = "library:${playableSongs.size}:${playableSongs.firstOrNull()?.id.orEmpty()}:${playableSongs.lastOrNull()?.id.orEmpty()}"
        LibraryPlaybackController.instance?.play(
            origin = "library",
            targetId = id,
            contextSignature = signature,
            shuffle = shuffle,
            lastPlayableId = playableSongs.lastOrNull()?.id,
            resolveSingleTrack = { catalog.songs.firstOrNull { it.id == id }?.playback },
        ) {
            PlaybackPlan.create(playableSongs, id,
                shuffle,
                (options["contextLimit"] as? Number)?.toInt() ?: 700,
                (options["recentIds"] as? List<*>)?.filterIsInstance<String>() ?: emptyList())
        }
    }
    private fun openEntry(entry: LibraryEntry, sleeve: StaySleeveView) { StayFlight.take(sleeve); emit(entry.kind, entry.id) }
    /** The crate holds a different dozen every day, so old records come back to the front. */
    private fun crateOfTheDay(): List<LibraryEntry> {
        val day = System.currentTimeMillis() / 86_400_000L
        return catalog.albums.shuffled(kotlin.random.Random(day)).sortedBy { if (it.displayArtwork.isEmpty()) 1 else 0 }.take(12)
    }

    private inner class LibraryAdapter : ListAdapter<LibraryRow, RecyclerView.ViewHolder>(object : DiffUtil.ItemCallback<LibraryRow>() {
        override fun areItemsTheSame(a: LibraryRow, b: LibraryRow) = a.type == b.type && a.id == b.id
        override fun areContentsTheSame(a: LibraryRow, b: LibraryRow) = a == b && a.type != LibraryRow.HEAD && a.type != LibraryRow.CRATE
    }) {
        override fun getItemViewType(position: Int) = getItem(position).type
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = when (viewType) {
            LibraryRow.LETTER -> Letter(); LibraryRow.HEAD -> Head(); LibraryRow.CRATE -> Crate(); else -> Holder(viewType)
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = when (holder) {
            is Holder -> holder.bind(getItem(position).entry!!)
            is Letter -> holder.bind(getItem(position).letter)
            is Head -> holder.bind()
            is Crate -> holder.bind()
            else -> Unit
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty() || holder !is Holder) onBindViewHolder(holder, position) else holder.paint(getItem(position).entry!!)
        }
        override fun onViewRecycled(holder: RecyclerView.ViewHolder) { stayStill(holder.itemView); if (holder is Holder) { holder.bound = null; holder.root.resetMotion() } }
    }

    private inner class Letter : RecyclerView.ViewHolder(text(24f, true)) {
        private val view = itemView as TextView
        init { view.layoutParams = RecyclerView.LayoutParams(-1, -2); view.setPadding(dp(8), dp(22), 0, dp(6)); view.letterSpacing = -.02f; ViewCompat.setAccessibilityHeading(view, true) }
        fun bind(letter: String) { view.text = letter; view.setTextColor(songPalette.secondary) }
    }
    /** How many songs there are, and the way to hear them all. */
    private inner class Head : RecyclerView.ViewHolder(LinearLayout(ui)) {
        private val count = ui.stayMono("", 13f)
        private val mix = StayRound(ui)
        private val play = PlayDisc(ui)
        init {
            (itemView as LinearLayout).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(10), 0); clipChildren = false
                addView(count, LayoutParams(0, -2, 1f)); addView(mix, LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(10) }); addView(play, LayoutParams(dp(56), dp(56)))
            }
        }
        fun bind() {
            val p = palette(pageColor); val total = catalog.songs.size
            count.text = label(if (total == 1) "selectedOne" else "selectedMany").replace("{n}", "%,d".format(Locale.forLanguageTag(labels["locale"] ?: "es-MX"), total)); count.setTextColor(p.muted)
            mix.bind(p, StayHero.Action("shuffle", label("shuffle")) { emit("shuffle") })
            play.bind(p, StayHero.Action("play", label("play")) { catalog.songs.firstOrNull { it.playback?.playable == true }?.let { playSong(it.id) } })
        }
    }
    private inner class Crate : RecyclerView.ViewHolder(StayCrate(ui) { id, sleeve -> catalog.albums.firstOrNull { it.id == id }?.let { openEntry(it, sleeve) } }) {
        private val crate = itemView as StayCrate
        init { crate.layoutParams = RecyclerView.LayoutParams(-1, -2); crate.setPadding(dp(8), dp(22), dp(8), dp(34)) }
        fun bind() {
            crate.bind(crateOfTheDay().map { StayCrate.Item(it.id, it.title, it.subtitle, it.displayArtwork, it.fallbackThumbnail, it.coverSeed) }, palette(pageColor))
            crate.post { if (crate.isAttachedToWindow) crate.deal() }
        }
    }

    private inner class Holder(val kind: Int) : RecyclerView.ViewHolder(LibraryPressRow(ui) { motionEnabled }) {
        val song = kind == LibraryRow.SONG
        val artist = kind == LibraryRow.ARTIST
        val root = itemView as LibraryPressRow
        val sleeve = StaySleeveView(ui).apply { round = artist; if (kind == LibraryRow.ALBUM) rest = .8f }
        val media = object : FrameLayout(ui) {
            override fun onMeasure(w: Int, h: Int) {
                // Albums leave room beside the sleeve for the record; artists are round and fill their place.
                val wide = MeasureSpec.getSize(w)
                super.onMeasure(w, if (song) h else MeasureSpec.makeMeasureSpec(if (artist) wide else (wide * .84f).toInt(), MeasureSpec.EXACTLY))
            }
        }
        val name = text(if (song) 16.5f else 15.5f, true)
        val subtitle = text(if (artist) 12f else 13.5f)
        val heart = ImageView(ui)
        val more = ImageButton(ui)
        val check = ImageView(ui)
        var bound: LibraryEntry? = null
        init {
            root.orientation = if (song) HORIZONTAL else VERTICAL
            root.gravity = if (artist) Gravity.BOTTOM else Gravity.CENTER_VERTICAL
            root.setPadding(dp(8), dp(if (song) 7 else 8), dp(if (song) 10 else 8), dp(if (song) 7 else 22))
            root.layoutParams = RecyclerView.LayoutParams(-1, -2)
            root.minimumHeight = dp(if (song) 74 else 48)
            root.isFocusable = true
            root.clipToOutline = song
            root.sleeve = sleeve
            media.addView(sleeve, FrameLayout.LayoutParams(-1, -1))
            root.addView(media, LayoutParams(if (song) dp(80) else -1, if (song) dp(60) else -2))
            val copy = LinearLayout(ui).apply {
                orientation = VERTICAL
                setPadding(if (song) dp(10) else 0, if (song) 0 else dp(12), if (song) dp(8) else 0, 0)
            }
            // Discs in a row share a floor even when one name needs a second line.
            if (artist) copy.minimumHeight = (72 * resources.displayMetrics.scaledDensity).toInt()
            name.typeface = font(600)
            name.maxLines = if (song) 1 else 2
            name.letterSpacing = -0.012f
            name.ellipsize = TextUtils.TruncateAt.END
            subtitle.maxLines = 1
            subtitle.ellipsize = TextUtils.TruncateAt.END
            subtitle.setPadding(0, dp(5), 0, 0)
            listOf(name, subtitle, heart).forEach { it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
            copy.addView(name, LayoutParams(-1, -2))
            copy.addView(subtitle, LayoutParams(-1, -2))
            root.addView(copy, if (song) LayoutParams(0, -2, 1f) else LayoutParams(-1, -2))
            if (song) {
                // The words step aside as the record comes out, and close up again when it goes home.
                sleeve.onPull = { copy.translationX = -dp(16) * (1f - it) }
                heart.setImageDrawable(context.stayIcon("heart", 14f, interactive = false)); root.addView(heart, LayoutParams(dp(14), dp(14)))
                more.setImageDrawable(ui.stayIcon("more-vertical"))
                more.setPadding(dp(14), dp(14), dp(14), dp(14))
                root.addView(more, LayoutParams(dp(48), dp(48)))
                more.setOnClickListener { bound?.let(::showActions) }
                // A long press starts picking songs to pass on; the options stay on the row's button.
                root.setOnLongClickListener { bound?.let(::toggleSelection); true }
                check.setImageDrawable(ui.stayIcon("check"))
                check.setPadding(dp(16), dp(16), dp(16), dp(16))
                check.visibility = GONE
                media.addView(check, FrameLayout.LayoutParams(dp(60), dp(60)))
            }
            root.setOnClickListener { bound?.let { entry ->
                if (selecting && entry.kind == "songs") toggleSelection(entry)
                else if (entry.kind != "songs") openEntry(entry, sleeve)
                else playSong(entry.id)
            } }
        }
        fun paint(entry: LibraryEntry) {
            val picked = song && entry.id in selected
            // While picking, the chosen rows take the highlight; playback steps back.
            val current = song && currentTrack == entry.id && !selecting
            root.background = ripple(if (picked) songPalette.fill else Color.TRANSPARENT, 16)
            sleeve.surface = pageColor; sleeve.ink = songPalette.title; sleeve.accent = songPalette.favorite
            sleeve.hairline = if (isDark) 0 else 0x14000000; sleeve.motionAllowed = motionEnabled
            if (song) {
                sleeve.play(current, current && playing)
                more.visibility = if (selecting) INVISIBLE else VISIBLE
                check.visibility = if (picked) VISIBLE else GONE
                check.background = shape(ColorUtils.setAlphaComponent(color("primary"), 225), 4)
                check.imageTintList = ColorStateList.valueOf(color("onPrimary"))
                heart.visibility = if (entry.favorite) VISIBLE else GONE
                heart.imageTintList = ColorStateList.valueOf(songPalette.favorite)
            }
            // The record out of its sleeve says what is playing; the title only takes the song's color.
            name.setTextColor(if (picked) songPalette.activeTitle else if (current) songPalette.favorite else songPalette.title)
            subtitle.setTextColor(if (picked) songPalette.activeSecondary else songPalette.secondary)
            more.imageTintList = ColorStateList.valueOf(if (picked) songPalette.activeSecondary else songPalette.secondary)
            more.background = ripple(Color.TRANSPARENT, 24)
            more.contentDescription = "${label("options")}: ${entry.title}"
            if (artist) {
                subtitle.text = "${entry.count} ${label(if (entry.count == 1) "album" else "albums").lowercase()}"
            }
            root.isActivated = current
            root.isSelected = picked || current
            root.contentDescription = listOfNotNull(
                entry.title, subtitle.text.toString(),
                if (entry.favorite) label("favorite") else null,
                if (current) label("nowPlaying") else null,
                if (picked) label("picked") else null,
            ).joinToString(", ")
        }
        fun bind(entry: LibraryEntry) {
            root.resetMotion()
            bound = entry
            name.text = entry.title
            subtitle.text = entry.subtitle
            // No artwork → a StaySound cover, the same one every time for this entry.
            sleeve.bind("${entry.kind}:${entry.id}", entry.displayArtwork, entry.fallbackThumbnail, entry.coverSeed)
            paint(entry)
        }
    }
    private companion object { val TABS = listOf("songs", "albums", "artists"); const val SIDE = 12 }
}
