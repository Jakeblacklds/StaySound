package expo.modules.homeview

import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import expo.modules.playerchrome.StayIconView

/** A section title, with an optional plain-text link on the right. */
internal class HomeSectionHeader(private val style: HomeStyle, private val seeAll: (String) -> Unit) : LinearLayout(style.context) {
    private val title = style.text(19f, 700)
    private val more = style.text(14f, 600)
    private var key = ""
    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(style.dp(16), style.dp(22), style.dp(8), style.dp(4))
        title.letterSpacing = -.38f / 19f; title.maxLines = 1
        ViewCompat.setAccessibilityHeading(title, true)
        addView(title, LayoutParams(0, -2, 1f))
        more.gravity = Gravity.CENTER
        more.minWidth = style.dp(48); more.minHeight = style.dp(44)
        more.setPadding(style.dp(8), 0, style.dp(8), 0)
        more.isFocusable = true
        more.setOnClickListener { seeAll(key) }
        addView(more, LayoutParams(-2, -2))
    }
    fun bind(sectionKey: String) { key = sectionKey; paint() }
    fun paint() {
        title.text = style.label(key); title.setTextColor(style.ink)
        more.text = style.label("seeAll"); more.setTextColor(style.secondary); more.background = style.ripple()
        more.contentDescription = "${style.label("seeAll")}: ${style.label(key)}"
    }
}

/** "Hoy", "Ayer", "12 nov": the day a group of songs arrived. */
internal class HomeDayHeader(private val style: HomeStyle) : FrameLayout(style.context) {
    private val label = style.text(13f, 600)
    init {
        setPadding(style.dp(16), style.dp(12), style.dp(16), style.dp(2))
        addView(label, LayoutParams(-1, -2))
    }
    fun bind(text: String) { label.text = text; paint() }
    fun paint() { label.setTextColor(style.secondary) }
}

/** A song row: cover, title, artist with its quality, length, and the options button. */
internal class HomeTrackRow(
    private val style: HomeStyle,
    private val action: (HomeItem, Boolean) -> Unit,
) : HomePressLayout(style) {
    private val art = HomeArtwork(style, false, 7)
    private val title = style.text(15f, 600)
    private val artist = style.text(13f)
    private val badge = style.text(10.5f, 700)
    private val duration = style.text(13f)
    private val more = FrameLayout(context)
    private val moreIcon = StayIconView(context, "more-vertical")
    private var bound: HomeItem? = null
    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = style.dp(60)
        setPadding(style.dp(16), style.dp(6), style.dp(4), style.dp(6))
        addView(art, LayoutParams(style.dp(48), style.dp(48)))
        val meta = LinearLayout(context).apply { orientation = VERTICAL }
        title.maxLines = 1; title.letterSpacing = -.15f / 15f
        meta.addView(title, LayoutParams(-1, -2))
        val sub = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        artist.maxLines = 1
        sub.addView(artist, LayoutParams(0, -2, 1f).apply { weight = 0f; width = -2 })
        badge.letterSpacing = .04f
        badge.setPadding(style.dp(5), style.dp(1), style.dp(5), style.dp(1))
        sub.addView(badge, LayoutParams(-2, -2).apply { marginStart = style.dp(6) })
        meta.addView(sub, LayoutParams(-1, -2).apply { topMargin = style.dp(2) })
        addView(meta, LayoutParams(0, -2, 1f).apply { marginStart = style.dp(12); marginEnd = style.dp(8) })
        duration.fontFeatureSettings = "tnum"
        addView(duration, LayoutParams(-2, -2))
        more.addView(moreIcon, FrameLayout.LayoutParams(style.dp(20), style.dp(20), Gravity.CENTER))
        more.isFocusable = true; more.isClickable = true
        more.setOnClickListener { bound?.let { action(it, true) } }
        addView(more, LayoutParams(style.dp(40), style.dp(48)))
        isFocusable = true; isClickable = true
        setOnClickListener { bound?.let { action(it, false) } }
        setOnLongClickListener { bound?.let { action(it, true) }; true }
        listOf<TextView>(title, artist, badge, duration).forEach { it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    }
    fun bind(item: HomeItem) {
        bound = item
        art.bind(item, style.dp(48))
        title.text = item.title; artist.text = item.artist
        badge.text = item.qualityBadge; badge.visibility = if (item.qualityBadge.isEmpty()) GONE else VISIBLE
        duration.text = item.durationLabel
        paint()
    }
    fun paint() {
        art.paint()
        title.setTextColor(style.ink); artist.setTextColor(style.secondary)
        badge.setTextColor(style.secondary); badge.background = style.outlined(4)
        duration.setTextColor(androidx.core.graphics.ColorUtils.blendARGB(style.secondary, style.background, if (style.dark) .3f else .12f))
        moreIcon.ink = style.secondary
        more.background = style.ripple(20); more.contentDescription = style.label("options")
        foreground = style.ripple(0)
        bound?.let { contentDescription = listOf(it.title, it.artist, it.qualityBadge, it.durationLabel).filter(String::isNotEmpty).joinToString(", ") }
    }
}

/** Two albums side by side; Home shows two such rows. */
internal class HomeAlbumPair(
    private val style: HomeStyle,
    private val open: (HomeItem) -> Unit,
) : LinearLayout(style.context) {
    private val cells = List(2) { Cell() }
    init {
        setPadding(style.dp(16), style.dp(6), style.dp(16), style.dp(8))
        cells.forEachIndexed { index, cell ->
            addView(cell.root, LayoutParams(0, -2, 1f).apply { if (index == 0) marginEnd = style.dp(12) })
        }
    }
    fun bind(items: List<HomeItem>) {
        cells.forEachIndexed { index, cell -> cell.bind(items.getOrNull(index)) }
    }
    fun paint() = cells.forEach { it.paint() }
    private inner class Cell {
        val root = HomePressLayout(style)
        private val art = HomeArtwork(style, false, 10)
        private val title = style.text(14f, 600)
        private val artist = style.text(13f)
        private var bound: HomeItem? = null
        init {
            root.orientation = VERTICAL
            root.addView(art, LayoutParams(-1, 0))
            title.maxLines = 1; artist.maxLines = 1
            root.addView(title, LayoutParams(-1, -2).apply { topMargin = style.dp(8) })
            root.addView(artist, LayoutParams(-1, -2).apply { topMargin = style.dp(1) })
            root.isFocusable = true; root.isClickable = true
            root.setOnClickListener { bound?.let(open) }
            root.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
                val side = r - l
                if (side > 0 && art.layoutParams.height != side) { art.layoutParams.height = side; art.requestLayout(); bound?.let { art.bind(it, side) } }
            }
            title.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            artist.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        fun bind(item: HomeItem?) {
            bound = item
            root.visibility = if (item == null) INVISIBLE else VISIBLE
            item ?: return
            art.bind(item, art.layoutParams.height.takeIf { it > 0 } ?: style.dp(160))
            title.text = item.title; artist.text = item.artist
            paint()
        }
        fun paint() {
            art.paint(); title.setTextColor(style.ink); artist.setTextColor(style.secondary)
            root.foreground = style.ripple(10)
            bound?.let { root.contentDescription = "${it.title}, ${it.artist}" }
        }
    }
}
