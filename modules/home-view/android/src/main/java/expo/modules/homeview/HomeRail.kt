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
import expo.modules.playerchrome.StayCover
import expo.modules.playerchrome.StayFlight
import expo.modules.playerchrome.StayPressRow
import expo.modules.playerchrome.StaySleeveView

/** A shelf of records. Albums stand larger than single songs, and the one playing has its disc out. */
internal class HomeRail(
    private val style: HomeStyle,
    private val album: Boolean,
    private val action: (HomeItem, Boolean) -> Unit,
    private val seeAll: (() -> Unit)?,
) : LinearLayout(style.context) {
    private val title = style.text(24f, 700)
    private val more = style.text(13.5f, 600)
    private val rail = RecyclerView(context)
    private val manager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
    private val cards = Cards()
    private val wide = resources.configuration.screenWidthDp >= 600
    private val cardSize = ((if (album) 152 else 124) * if (wide) 1.2f else 1f).toInt()
    /** What the disc needs beside its sleeve. */
    private val room = (cardSize * .2f).toInt()
    private var currentId = ""
    private var playing = false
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
        title.letterSpacing = -.02f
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

    fun playing(id: String, on: Boolean) {
        currentId = id; playing = on
        for (i in 0 until rail.childCount) (rail.getChildViewHolder(rail.getChildAt(i)) as Card).follow()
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

    private inner class Card : RecyclerView.ViewHolder(StayPressRow(context) { style.motionEnabled }) {
        private val root = itemView as StayPressRow
        private val art = StaySleeveView(context).apply { rest = .8f }
        private val name = style.text(if (album) 15.5f else 14.5f, 600)
        private val artist = style.text(13f, 400)
        private var bound: HomeItem? = null

        init {
            root.orientation = VERTICAL; root.gravity = Gravity.START
            root.clipChildren = false
            root.sleeve = art
            root.layoutParams = RecyclerView.LayoutParams(style.dp(cardSize + room), -2).apply { marginEnd = style.dp(8) }
            root.addView(art, LayoutParams(style.dp(cardSize + room), style.dp(cardSize)).apply { bottomMargin = style.dp(11) })
            name.maxLines = if (album) 2 else 1
            artist.maxLines = 1
            name.letterSpacing = -.012f
            root.addView(name, LayoutParams(style.dp(cardSize), -2))
            root.addView(artist, LayoutParams(style.dp(cardSize), -2).apply { topMargin = style.dp(4) })
            root.isClickable = true
            root.setOnClickListener { bound?.let { if (album) StayFlight.take(art); action(it, false) } }
            if (!album) root.setOnLongClickListener { bound?.let { action(it, true) }; true }
            name.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            artist.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun bind(item: HomeItem) {
            bound = item
            name.text = item.title
            artist.text = item.artist
            art.dress(style.palette())
            art.bind(item.id, item.displayArtwork, item.fallbackThumbnail, StayCover.seed(item.title, item.artist))
            paint()
        }

        /** An album turns while any of its songs does. */
        fun follow() {
            val item = bound ?: return
            val on = currentId.isNotEmpty() && (item.id == currentId || currentId in item.trackIds)
            art.play(on, on && playing); name.setTextColor(if (on) style.primary else style.ink)
        }
        fun paint() {
            art.dress(style.palette()); follow()
            artist.setTextColor(style.secondary)
            bound?.let { root.contentDescription = "${it.title}, ${it.artist}" }
        }
    }
}
