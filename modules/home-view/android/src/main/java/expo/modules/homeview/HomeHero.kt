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
import expo.modules.playerchrome.StayIconView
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
 * StaySound's signature Home top: calm brand row with Settings avatar, personal greeting,
 * and the open circular StaySound Picks carousel where the disc floats directly on the canvas.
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
    private val greeting = style.text(11.5f, 600)
    private val name = style.text(28f, 700)

    private val pager = RecyclerView(context)
    private val manager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
    private val pages = Pages()
    private val dots = Dots()

    private var pageWidth = 0
    private var username = ""
    private var avatarUri = ""
    private var introduced = false

    private val fontScale get() = resources.configuration.fontScale
    private val roomy get() = pageWidth / resources.displayMetrics.density >= 600f
    private val stageHeight get() = style.dp((if (roomy) 340 else 316) + ((fontScale - 1f).coerceAtLeast(0f) * 160).toInt())
    private val cardWidth get() = if (roomy) (pageWidth * .72f).toInt() else pageWidth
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
        greetingBlock.setPadding(style.dp(20), style.dp(14), style.dp(20), style.dp(4))
        greeting.letterSpacing = 0.10f
        name.letterSpacing = -0.75f / 28f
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
        addView(dots, LayoutParams(-1, style.dp(18)).apply { topMargin = style.dp(4); bottomMargin = style.dp(6) })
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
            pager.post { if (isAttachedToWindow) { updateProgress(); introduce() } }
        }
        paint()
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
            greeting.text = rawGreeting.uppercase(locale)
            greeting.setTextColor(style.secondary)
            name.text = trimmedUser
            name.textSize = 28f
        } else {
            // Avoid repeating "StaySound" right under the brand row.
            greeting.visibility = GONE
            name.text = rawGreeting
            name.textSize = 25f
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
            if (!motion) {
                holder.art.translationX = 0f; holder.art.rotation = 0f
                holder.art.scaleX = 1f; holder.art.scaleY = 1f; holder.art.alpha = 1f
                holder.copy.translationX = 0f; holder.copy.alpha = 1f
                continue
            }
            if (roomy) {
                holder.art.translationX = -offset * style.dp(24)
                holder.art.rotation = -offset * 14f
                val scale = 1f - 0.08f * distance
                holder.art.scaleX = scale; holder.art.scaleY = scale
                holder.art.alpha = (1f - 0.45f * distance).coerceIn(0f, 1f)
                holder.copy.translationX = -offset * style.dp(12)
                holder.copy.alpha = (1f - 0.55f * distance).coerceIn(0f, 1f)
            } else {
                // Keep the disc anchored near the right vinyl stage as pages cross-glide,
                // rotating gently and melting smoothly to 0 before the page leaves the viewport.
                holder.art.translationX = -rawLeft * 0.82f
                holder.art.rotation = -offset * 24f
                val artFade = smoothstep(1f - distance / 0.78f)
                val scale = 0.86f + 0.14f * artFade
                holder.art.scaleX = scale; holder.art.scaleY = scale
                holder.art.alpha = artFade
                // Copy glides subtly and clears before the next song's title arrives.
                holder.copy.translationX = -rawLeft * 0.25f
                holder.copy.alpha = smoothstep(1f - distance / 0.58f)
            }
        }
    }

    private fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun introduce() {
        if (introduced || pages.itemCount == 0 || !isAttachedToWindow) return
        introduced = true
        if (!style.motionEnabled) return
        pager.alpha = 0f
        pager.translationY = style.dp(12).toFloat()
        pager.animate().alpha(1f).translationY(0f).setDuration(420L)
            .setInterpolator(HomePressMotion.SETTLE).start()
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
        private val root = itemView as FrameLayout
        val art = HomeArtwork(style, circle = true)
        val copy = LinearLayout(context)
        private val kicker = style.text(10.5f, 700)
        private val title = style.text(25f, 700)
        private val artist = style.text(15f, 600)
        private val meta = style.text(12f, 500)
        private val playRow = LinearLayout(context)
        private val playCircle = FrameLayout(context)
        private val playIcon = HomeGlyph(style, play = true)
        private val playLabel = style.text(14f, 600)
        private var bound: HomeItem? = null

        init {
            root.clipChildren = false
            root.clipToPadding = false
            root.addView(art)

            copy.orientation = VERTICAL
            kicker.letterSpacing = 0.12f
            kicker.text = "STAYSOUND PICKS"
            title.maxLines = 3
            title.letterSpacing = -0.65f / 25f
            title.setLineSpacing(0f, 1.04f)
            artist.maxLines = 1
            meta.maxLines = 1

            copy.addView(kicker, LayoutParams(-1, -2))
            copy.addView(title, LayoutParams(-1, -2).apply { topMargin = style.dp(6) })
            copy.addView(artist, LayoutParams(-1, -2).apply { topMargin = style.dp(6) })
            copy.addView(meta, LayoutParams(-1, -2).apply { topMargin = style.dp(6) })

            playRow.gravity = Gravity.CENTER_VERTICAL
            playRow.minimumHeight = style.dp(48)
            playCircle.addView(playIcon, FrameLayout.LayoutParams(style.dp(17), style.dp(17), Gravity.CENTER))
            playRow.addView(playCircle, LayoutParams(style.dp(42), style.dp(42)))
            playRow.addView(playLabel, LayoutParams(-2, -2).apply { marginStart = style.dp(10) })
            copy.addView(playRow, LayoutParams(-2, -2).apply { topMargin = style.dp(18) })

            root.addView(copy)
            root.isFocusable = true
            root.isClickable = true
            root.setOnClickListener { bound?.let { action(it, false) } }
            root.setOnLongClickListener { bound?.let { action(it, true) }; true }
            copy.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun bind(item: HomeItem) {
            bound = item
            val width = cardWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val widthDp = width / resources.displayMetrics.density
            root.layoutParams = RecyclerView.LayoutParams(width, -1)

            // Large circular disc bleeding cleanly off the right edge; left copy stays clear of it.
            val artDp = if (roomy) (widthDp * 0.58f).coerceIn(250f, 320f) else (widthDp * 0.78f).coerceIn(256f, 324f)
            val artPx = style.dp(artDp)
            val bleedPx = (artPx * if (roomy) 0.24f else 0.37f).toInt()
            art.layoutParams = FrameLayout.LayoutParams(artPx, artPx, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                marginEnd = -bleedPx
            }

            val visibleArtWidth = artPx - bleedPx
            val copyMaxWidth = (width - visibleArtWidth - style.dp(34)).coerceAtLeast(style.dp(146))
            copy.layoutParams = FrameLayout.LayoutParams(copyMaxWidth, -2, Gravity.CENTER_VERTICAL or Gravity.START).apply {
                marginStart = style.dp(20)
            }

            art.bind(item, artPx, large = true)
            title.text = item.title
            artist.text = item.artist
            val details = mutableListOf<String>()
            if (item.codec.isNotBlank()) details.add(item.codec.uppercase(Locale.ROOT))
            if (item.sampleRate > 0) {
                val rate = item.sampleRate / 1000.0
                val label = if (rate == rate.toInt().toDouble()) rate.toInt().toString() else String.format(Locale.ROOT, "%.1f", rate)
                details.add("$label kHz")
            }
            if (item.bitDepth > 0) details.add("${item.bitDepth}-bit")
            meta.text = details.joinToString(" · ")
            meta.visibility = if (details.isEmpty()) GONE else VISIBLE

            art.alpha = 1f; copy.alpha = 1f
            art.translationX = 0f; art.rotation = 0f; art.scaleX = 1f; art.scaleY = 1f
            copy.translationX = 0f
            paint()
        }

        fun paint() {
            kicker.setTextColor(ColorUtils.blendARGB(style.secondary, style.background, if (style.dark) 0.16f else 0.08f))
            title.setTextColor(style.color("onBackground", style.ink))
            artist.setTextColor(style.primary)
            meta.setTextColor(style.secondary)
            playCircle.background = style.circle(style.primary)
            playCircle.elevation = style.dpF(3f)
            playIcon.tint = style.onAccent
            playLabel.text = style.label("play")
            playLabel.setTextColor(style.ink)
            art.paint()
            root.foreground = style.ripple(0)
            bound?.let { item -> root.contentDescription = "${style.label("play")}: ${item.title}, ${item.artist}" }
        }
    }

    private inner class Dots : View(context) {
        var count = 0
            set(value) { field = value; invalidate() }
        var position = 0f
            set(value) { field = value; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            if (count <= 1) return
            val gap = style.dpF(7f)
            val h = style.dpF(4.5f)
            var totalWidth = 0f
            for (index in 0 until count) totalWidth += dotWidth(index)
            var x = (width - totalWidth - gap * (count - 1)) / 2f
            val y = (height - h) / 2f
            for (index in 0 until count) {
                val amount = (1f - abs(position - index)).coerceIn(0f, 1f)
                paint.color = ColorUtils.setAlphaComponent(style.primary, ((0.24f + 0.76f * amount) * 255).roundToInt())
                val w = dotWidth(index)
                canvas.drawRoundRect(x, y, x + w, y + h, h / 2f, h / 2f, paint)
                x += w + gap
            }
        }
        private fun dotWidth(index: Int) = style.dpF(5.5f + 14.5f * (1f - abs(position - index)).coerceIn(0f, 1f))
    }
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
