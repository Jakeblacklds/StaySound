package expo.modules.homeview

import android.os.Parcelable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

/**
 * Horizontal music rail: circular covers for tracks (matching StaySound's hero disc grammar)
 * and crisp rounded squares for albums so tracks and albums read distinctly at a glance.
 */
internal class HomeRail(
    private val style: HomeStyle,
    private val album: Boolean,
    private val action: (HomeItem, Boolean) -> Unit,
    private val seeAll: (() -> Unit)?,
) : LinearLayout(style.context) {
    private val title = style.text(19f, 700)
    private val more = style.text(13.5f, 600)
    private val rail = RecyclerView(context)
    private val manager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
    private val cards = Cards()
    private val wide = resources.configuration.screenWidthDp >= 600
    private val cardSize = ((if (album) 144 else 108) * if (wide) 1.2f else 1f).toInt()
    var key = ""
        private set

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        setPadding(0, style.dp(18), 0, style.dp(6))

        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(style.dp(20), 0, style.dp(12), style.dp(10))
        }
        title.letterSpacing = -0.38f / 19f
        title.maxLines = 1
        ViewCompat.setAccessibilityHeading(title, true)
        header.addView(title, LayoutParams(0, -2, 1f))

        more.gravity = Gravity.CENTER
        more.minWidth = style.dp(56); more.minHeight = style.dp(48)
        more.setPadding(style.dp(8), 0, style.dp(8), 0)
        more.isFocusable = true
        more.setOnClickListener { seeAll?.invoke() }
        more.visibility = if (seeAll == null) GONE else VISIBLE
        header.addView(more, LayoutParams(-2, -2))
        addView(header, LayoutParams(-1, -2))

        rail.layoutManager = manager
        rail.adapter = cards
        rail.itemAnimator = null
        rail.isNestedScrollingEnabled = false
        rail.isHorizontalScrollBarEnabled = false
        rail.overScrollMode = OVER_SCROLL_NEVER
        rail.clipChildren = false
        rail.clipToPadding = false
        // Top/bottom padding gives circular artwork elevation room so shadows are never clipped.
        rail.setPadding(style.dp(20), style.dp(6), style.dp(6), style.dp(6))
        val captionDp = ((if (album) 64 else 48) * resources.configuration.fontScale).toInt()
        addView(rail, LayoutParams(-1, style.dp(cardSize + 18 + captionDp)))
    }

    fun bind(row: HomeRow, saved: Parcelable?) {
        val changed = key != row.key
        key = row.key
        cards.submitList(row.items) {
            if (changed) {
                if (saved != null) manager.onRestoreInstanceState(saved) else manager.scrollToPositionWithOffset(0, 0)
            }
        }
        paint()
    }

    fun saveScroll(): Parcelable? = manager.onSaveInstanceState()

    fun paint() {
        title.text = style.label(key)
        title.setTextColor(style.color("onBackground", style.ink))
        more.text = style.label("seeAll")
        more.setTextColor(style.secondary)
        more.background = style.ripple(10)
        more.contentDescription = "${style.label("seeAll")}: ${style.label(key)}"
        cards.notifyItemRangeChanged(0, cards.itemCount, "appearance")
    }

    private inner class Cards : ListAdapter<HomeItem, Card>(object : DiffUtil.ItemCallback<HomeItem>() {
        override fun areItemsTheSame(a: HomeItem, b: HomeItem) = a.id == b.id
        override fun areContentsTheSame(a: HomeItem, b: HomeItem) = a == b
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Card()
        override fun onBindViewHolder(holder: Card, position: Int) = holder.bind(getItem(position))
        override fun onBindViewHolder(holder: Card, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) holder.bind(getItem(position)) else holder.paint()
        }
    }

    private inner class Card : RecyclerView.ViewHolder(HomePressLayout(style)) {
        private val root = itemView as LinearLayout
        private val art = HomeArtwork(style, circle = !album, radius = 12)
        private val name = style.text(if (album) 14f else 13.5f, 600)
        private val artist = style.text(if (album) 12.5f else 12f, 400)
        private var bound: HomeItem? = null

        init {
            root.orientation = VERTICAL
            root.clipChildren = false
            root.gravity = if (album) Gravity.START else Gravity.CENTER_HORIZONTAL
            root.layoutParams = RecyclerView.LayoutParams(style.dp(cardSize), -2).apply {
                marginEnd = style.dp(if (album) 14 else 16)
            }
            val size = style.dp(cardSize)
            root.addView(art, LayoutParams(size, size).apply { bottomMargin = style.dp(10) })
            name.maxLines = if (album) 2 else 1
            artist.maxLines = 1
            name.gravity = if (album) Gravity.START else Gravity.CENTER_HORIZONTAL
            artist.gravity = name.gravity
            name.letterSpacing = -0.14f / (if (album) 14f else 13.5f)
            root.addView(name, LayoutParams(-1, -2))
            root.addView(artist, LayoutParams(-1, -2).apply { topMargin = style.dp(2) })
            root.isFocusable = true
            root.isClickable = true
            root.setOnClickListener { bound?.let { action(it, false) } }
            if (!album) root.setOnLongClickListener { bound?.let { action(it, true) }; true }
            name.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            artist.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun bind(item: HomeItem) {
            bound = item
            name.text = item.title
            artist.text = item.artist
            art.bind(item, style.dp(cardSize))
            paint()
        }

        fun paint() {
            art.paint()
            art.foreground = if (album) style.ripple(12) else style.circleRipple()
            name.setTextColor(style.ink)
            artist.setTextColor(style.secondary)
            bound?.let { root.contentDescription = "${it.title}, ${it.artist}" }
        }
    }
}
