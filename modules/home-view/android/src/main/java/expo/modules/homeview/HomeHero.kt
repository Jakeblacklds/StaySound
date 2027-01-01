package expo.modules.homeview

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import expo.modules.playerchrome.PlayDisc
import expo.modules.playerchrome.StayCover
import expo.modules.playerchrome.StayHero
import expo.modules.playerchrome.StayIconView
import expo.modules.playerchrome.StaySleeveView
import expo.modules.playerchrome.StaySungText
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Brand row geometry, in dp below the top inset. The first-launch intro lands its disc and
 * wordmark here: keep in sync with src/features/intro/homeHeaderGeometry.ts.
 */
internal object HomeBrand {
    const val TOP = 8
    const val ROW = 44
    const val SIDE = 16
    const val DISC = 28
    const val GAP = 10
    const val WORD_SP = 18f
}

/**
 * The top of Home: brand row with the Settings avatar, the greeting, and today's picks as records.
 * Each pick stands in its sleeve with the disc out; turning the page slides the disc home and rolls
 * the next one out.
 */
internal class HomeHero(
    private val style: HomeStyle,
    private val action: (HomeItem, Boolean) -> Unit,
    private val openSettings: () -> Unit,
) : LinearLayout(style.context) {
    private val brandRow = LinearLayout(context)
    private val disc = HomeBrandDisc(style)
    private val word = style.text(HomeBrand.WORD_SP, 700)
    private val avatar = FrameLayout(context)
    private val avatarImage = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val avatarInitial = style.text(15f, 700)
    private val avatarIcon = StayIconView(context, "settings").apply { interactive = false }

    private val greetingBlock = LinearLayout(context)
    private val greeting = style.text(15f, 500)
    private val name = StaySungText(context).apply { textSize = 34f; typeface = style.text(34f, 700).typeface; includeFontPadding = false; ellipsize = android.text.TextUtils.TruncateAt.END }

    private val pager = RecyclerView(context)
    private val manager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
    private val pages = Pages()
    private val dots = Dots()

    private var pageWidth = 0
    private var username = ""
    private var avatarUri = ""
    private var introduced = false
    private var currentId = ""
    private var playing = false

    private val fontScale get() = resources.configuration.fontScale
    private val roomy get() = pageWidth / resources.displayMetrics.density >= 600f
    private val cardWidth get() = if (roomy) (pageWidth * .6f).toInt() else pageWidth
    /** The sleeve's side: as large as the page allows while two thirds of the disc still fit beside it. */
    private val sleeve get() = ((cardWidth - style.dp(20)) * .62f).toInt().coerceIn(style.dp(180), style.dp(280))
    private val stageHeight get() = sleeve + style.dp(106 + ((fontScale - 1f).coerceAtLeast(0f) * 90).toInt())
    private val peek get() = (pageWidth - cardWidth).coerceAtLeast(0)

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false

        // Brand row (matches HomeBrand constants for FirstSpinIntro handoff)
        brandRow.gravity = Gravity.CENTER_VERTICAL
        brandRow.setPadding(style.dp(HomeBrand.SIDE), style.dp(HomeBrand.TOP), style.dp(HomeBrand.SIDE), 0)
        brandRow.addView(disc, LayoutParams(style.dp(HomeBrand.DISC), style.dp(HomeBrand.DISC)))
        word.letterSpacing = -0.3f / HomeBrand.WORD_SP
        word.text = "StaySound"
        brandRow.addView(word, LayoutParams(0, -2, 1f).apply { marginStart = style.dp(HomeBrand.GAP) })

        avatar.clipToOutline = true
        avatar.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        avatar.addView(avatarInitial, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        avatar.addView(avatarIcon, FrameLayout.LayoutParams(style.dp(18), style.dp(18), Gravity.CENTER))
        avatar.addView(avatarImage, FrameLayout.LayoutParams(-1, -1))
        avatar.isFocusable = true; avatar.isClickable = true
        avatar.setOnClickListener { openSettings() }
        brandRow.addView(avatar, LayoutParams(style.dp(40), style.dp(40)))
        addView(brandRow, LayoutParams(-1, style.dp(HomeBrand.TOP + HomeBrand.ROW)))

        // Personal greeting
        greetingBlock.orientation = VERTICAL
        greetingBlock.setPadding(style.dp(20), style.dp(18), style.dp(20), style.dp(18))
        name.letterSpacing = -.035f
        name.maxLines = 1
        ViewCompat.setAccessibilityHeading(name, true)
        greetingBlock.addView(greeting, LayoutParams(-1, -2))
        greetingBlock.addView(name, LayoutParams(-1, -2).apply { topMargin = style.dp(2) })
        addView(greetingBlock, LayoutParams(-1, -2))

        // Open circular hero carousel
        pager.layoutManager = manager
        pager.adapter = pages
        pager.itemAnimator = null
        pager.setItemViewCacheSize(4)
        pager.isHorizontalScrollBarEnabled = false
        pager.overScrollMode = OVER_SCROLL_NEVER
        pager.isNestedScrollingEnabled = false
        pager.clipChildren = true
        pager.clipToPadding = false
        HeroStartSnap().attachToRecyclerView(pager)
        pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = updateProgress()
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) updateProgress()
            }
        })
        addView(pager, LayoutParams(-1, stageHeight))

        dots.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(dots, LayoutParams(-1, style.dp(4)).apply { leftMargin = style.dp(20); topMargin = style.dp(14); bottomMargin = style.dp(10) })
    }

    fun bind(value: List<HomeItem>, user: String, avatarPath: String) {
        val selected = pages.currentList.getOrNull(manager.findFirstVisibleItemPosition())?.id
        username = user
        if (avatarPath != avatarUri) {
            avatarUri = avatarPath
            if (avatarPath.isEmpty()) Glide.with(context.applicationContext).clear(avatarImage)
            else Glide.with(context.applicationContext).load(avatarPath).circleCrop().into(avatarImage)
        }
        val hasPicks = value.isNotEmpty()
        pager.visibility = if (hasPicks) VISIBLE else GONE
        dots.visibility = if (value.size > 1) VISIBLE else GONE
        pager.layoutParams = (pager.layoutParams as LayoutParams).apply { height = stageHeight }
        pages.submitList(value) {
            if (selected != null && value.any { it.id == selected }) {
                manager.scrollToPositionWithOffset(value.indexOfFirst { it.id == selected }, 0)
            }
            dots.count = value.size
            androidx.core.view.OneShotPreDrawListener.add(pager) { if (isAttachedToWindow) { updateProgress(); introduce() } }
            pager.post { if (isAttachedToWindow) updateProgress() }
        }
        paint()
    }

    fun playing(id: String, on: Boolean) {
        currentId = id; playing = on
        for (i in 0 until pager.childCount) (pager.getChildViewHolder(pager.getChildAt(i)) as Page).follow()
    }

    fun paint() {
        val locale = Locale.forLanguageTag(style.label("locale").ifEmpty { "es" })
        disc.invalidate()
        word.setTextColor(style.ink)

        avatar.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(style.surface)
            setStroke(style.dp(1f).coerceAtLeast(1), style.line)
        }
        val initial = username.trim().firstOrNull()?.uppercase(locale).orEmpty()
        avatarInitial.text = initial
        avatarInitial.setTextColor(style.ink)
        avatarInitial.visibility = if (initial.isEmpty() || avatarUri.isNotEmpty()) GONE else VISIBLE
        avatarIcon.visibility = if (initial.isEmpty() && avatarUri.isEmpty()) VISIBLE else GONE
        avatarIcon.ink = style.secondary
        avatar.contentDescription = style.label("settings")
        avatar.foreground = style.circleRipple()

        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val rawGreeting = style.label(when (hour) { in 6..11 -> "morning"; in 12..17 -> "afternoon"; else -> "night" })
        val trimmedUser = username.trim()
        if (trimmedUser.isNotEmpty()) {
            greeting.visibility = VISIBLE
            greeting.text = rawGreeting
            greeting.setTextColor(style.secondary)
            name.text = trimmedUser
            name.textSize = 34f
        } else {
            // Avoid repeating "StaySound" right under the brand row.
            greeting.visibility = GONE
            name.text = rawGreeting
            name.textSize = 34f
        }
        name.setTextColor(style.color("onBackground", style.ink))

        pages.notifyItemRangeChanged(0, pages.itemCount, "appearance")
        dots.invalidate()
        if (!style.motionEnabled) {
            pager.animate().cancel(); pager.alpha = 1f; pager.translationY = 0f
        }
        updateProgress()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && w != pageWidth) {
            val selected = manager.findFirstVisibleItemPosition().coerceAtLeast(0)
            pageWidth = w
            pager.setPadding(0, 0, peek, 0)
            post {
                pager.layoutParams = (pager.layoutParams as LayoutParams).apply { height = stageHeight }
            }
            pages.notifyItemRangeChanged(0, pages.itemCount)
            manager.scrollToPositionWithOffset(selected, 0)
        }
    }

    private fun updateProgress() {
        val width = cardWidth.takeIf { it > 0 } ?: return
        val first = manager.findFirstVisibleItemPosition()
        val firstView = manager.findViewByPosition(first) ?: return
        val progress = first - firstView.left.toFloat() / width
        dots.position = progress
        val motion = style.motionEnabled
        for (index in 0 until pager.childCount) {
            val child = pager.getChildAt(index)
            val holder = pager.getChildViewHolder(child) as Page
            val rawLeft = child.left.toFloat()
            val offset = (rawLeft / width).coerceIn(-1f, 1f)
            val distance = abs(offset)
            holder.art.rest = if (motion) OUT * (1f - distance * 1.5f).coerceIn(0f, 1f) else OUT
            holder.art.scrub = if (motion) -offset * 220f else 0f
            // The words clear before the next song's arrive.
            holder.copy.translationX = if (motion && !roomy) -rawLeft * .3f else 0f
            holder.copy.alpha = if (motion) (1f - distance / if (roomy) 1.6f else .6f).coerceIn(0f, 1f) else 1f
        }
    }

    private fun introduce() {
        if (introduced || pages.itemCount == 0 || !isAttachedToWindow) return
        introduced = true
        if (!style.motionEnabled) return
        name.sing()
        (pager.findViewHolderForAdapterPosition(0) as? Page)?.art?.apply { shut(); postDelayed({ open() }, 220L) }
    }

    override fun onDetachedFromWindow() {
        pager.animate().cancel(); pager.alpha = 1f; pager.translationY = 0f
        super.onDetachedFromWindow()
    }

    private inner class Pages : ListAdapter<HomeItem, Page>(object : DiffUtil.ItemCallback<HomeItem>() {
        override fun areItemsTheSame(a: HomeItem, b: HomeItem) = a.id == b.id
        override fun areContentsTheSame(a: HomeItem, b: HomeItem) = a == b
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Page()
        override fun onBindViewHolder(holder: Page, position: Int) = holder.bind(getItem(position))
        override fun onBindViewHolder(holder: Page, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) holder.bind(getItem(position)) else holder.paint()
        }
    }

    private inner class Page : RecyclerView.ViewHolder(HomePressFrame(style)) {
        private val root = itemView as HomePressFrame
        val art = StaySleeveView(context).apply { spinDegrees = 74f; rest = OUT }
        val copy = LinearLayout(context)
        private val words = LinearLayout(context).apply { orientation = VERTICAL }
        private val title = style.text(26f, 700)
        private val artist = style.text(15.5f, 500)
        private val play = PlayDisc(context)
        private var bound: HomeItem? = null

        init {
            root.sleeve = art
            root.clipChildren = false; root.clipToPadding = false
            title.maxLines = 2; title.letterSpacing = -.03f; title.setLineSpacing(0f, 1.02f)
            artist.maxLines = 1
            words.addView(title, LayoutParams(-1, -2)); words.addView(artist, LayoutParams(-1, -2).apply { topMargin = style.dp(6) })
            words.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            copy.gravity = Gravity.CENTER_VERTICAL
            copy.addView(words, LayoutParams(0, -2, 1f)); copy.addView(play, LayoutParams(style.dp(60), style.dp(60)).apply { marginStart = style.dp(14) })
            root.addView(art); root.addView(copy)
            root.isFocusable = true; root.isClickable = true
            root.setOnClickListener { bound?.let { action(it, false) } }
            root.setOnLongClickListener { bound?.let { action(it, true) }; true }
        }

        fun bind(item: HomeItem) {
            bound = item
            val width = cardWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            root.layoutParams = RecyclerView.LayoutParams(width, -1)
            // The disc reaches the edge of the card, so what fits of it is always the same.
            art.layoutParams = FrameLayout.LayoutParams(width - style.dp(20 + if (roomy) 24 else 0), sleeve).apply { marginStart = style.dp(20) }
            copy.layoutParams = FrameLayout.LayoutParams(-1, stageHeight - sleeve).apply { topMargin = sleeve; marginStart = style.dp(20); marginEnd = style.dp(20) }
            art.dress(style.palette())
            art.bind(item.id, item.displayArtwork, item.fallbackThumbnail, StayCover.seed(item.title, item.artist))
            title.text = item.title; artist.text = item.artist
            copy.alpha = 1f; copy.translationX = 0f
            paint()
        }
        fun follow() {
            val item = bound ?: return
            val on = item.id == currentId
            art.play(on, on && playing)
            play.bind(style.palette(), StayHero.Action(if (on && playing) "pause" else "play", "${style.label("play")}: ${item.title}") { action(item, false) })
            title.setTextColor(if (on) style.primary else style.color("onBackground", style.ink))
        }
        fun paint() {
            art.dress(style.palette())
            artist.setTextColor(style.secondary)
            bound?.let { item -> root.contentDescription = "${item.title}, ${item.artist}" }
            follow()
        }
    }

    /** Where you are among the picks: slim marks cut at the logo's 40 degrees. */
    private inner class Dots : View(context) {
        var count = 0
            set(value) { field = value; invalidate() }
        var position = 0f
            set(value) { field = value; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        override fun onDraw(canvas: Canvas) {
            if (count <= 1) return
            val gap = style.dpF(4f); val lean = height * .84f
            var x = 0f
            for (index in 0 until count) {
                val amount = (1f - abs(position - index)).coerceIn(0f, 1f)
                val w = style.dpF(14f + 16f * amount)
                paint.color = ColorUtils.setAlphaComponent(style.ink, ((.2f + .8f * amount) * 255).roundToInt())
                path.rewind(); path.moveTo(x + lean, 0f); path.lineTo(x + w, 0f); path.lineTo(x + w - lean, height.toFloat()); path.lineTo(x, height.toFloat()); path.close()
                canvas.drawPath(path, paint)
                x += w + gap
            }
        }
    }
    private companion object { const val OUT = .9f }
}

/** One pick per fling like PagerSnapHelper, aligned to the start edge. */
private class HeroStartSnap : PagerSnapHelper() {
    override fun calculateDistanceToFinalSnap(layoutManager: RecyclerView.LayoutManager, targetView: View) =
        intArrayOf(targetView.left - layoutManager.paddingLeft, 0)
    override fun findSnapView(layoutManager: RecyclerView.LayoutManager): View? =
        (0 until layoutManager.childCount).mapNotNull { layoutManager.getChildAt(it) }
            .minByOrNull { abs(it.left - layoutManager.paddingLeft) }
}

/** The intro's record at rest: a disc with grooves, its label and the S. */
internal class HomeBrandDisc(private val style: HomeStyle) : View(style.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val s: Path = PathParser.createPathFromPathData(S_PATH)
    private val sized = Path()
    private val matrix = Matrix()
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val k = width / 2f / 92f
        val dark = ColorUtils.calculateLuminance(style.background) < .5
        val discColor = if (dark) style.ink else Color.parseColor("#0A0A0A")
        paint.style = Paint.Style.FILL; paint.color = discColor
        canvas.drawCircle(cx, cy, 92f * k, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = (1.1f * k).coerceAtLeast(.6f)
        paint.color = if (dark) Color.argb(41, 0, 0, 0) else Color.argb(46, 255, 255, 255)
        for (r in floatArrayOf(48f, 64f, 78f)) canvas.drawCircle(cx, cy, r * k, paint)
        paint.style = Paint.Style.FILL; paint.color = style.background
        canvas.drawCircle(cx, cy, 31f * k, paint)
        matrix.reset()
        matrix.postTranslate(-503f, -511f); matrix.postScale(.07f * k, .07f * k); matrix.postTranslate(cx, cy)
        s.transform(matrix, sized)
        paint.color = style.ink
        canvas.drawPath(sized, paint)
    }
    companion object {
        const val S_PATH = "M198 510C250 508 280 500 300 490C380 440 430 340 580 320L808 320L715 400C700 412 680 418 660 418" +
            "L515 418C470 418 452 448 458 470C462 486 478 493 495 493L690 493C715 495 722 515 715 535" +
            "C700 570 650 640 560 680C520 698 470 702 430 702L232 702L365 592L490 592C540 592 568 565 572 540" +
            "C574 522 560 512 540 512L198 512Z"
    }
}
