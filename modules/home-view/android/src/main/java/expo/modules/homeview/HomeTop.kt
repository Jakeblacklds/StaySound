package expo.modules.homeview

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.PathParser
import androidx.core.view.ViewCompat
import com.bumptech.glide.Glide
import expo.modules.playerchrome.StayIconView
import java.util.Locale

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
 * Top of Home: brand row with the avatar (opens Settings), the search field, "Seguir escuchando"
 * and four shortcuts that carry real counts. Everything a first-time listener needs is here,
 * labelled, before any scrolling.
 */
internal class HomeTop(
    private val style: HomeStyle,
    private val emit: (String, String) -> Unit,
) : LinearLayout(style.context) {
    private val brandRow = LinearLayout(context)
    private val disc = HomeBrandDisc(style)
    private val word = style.text(HomeBrand.WORD_SP, 700)
    private val avatar = FrameLayout(context)
    private val avatarImage = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val avatarInitial = style.text(15f, 700)
    private val avatarIcon = StayIconView(context, "artist").apply { interactive = false }

    private val search = HomePressLayout(style)
    private val searchIcon = StayIconView(context, "search").apply { interactive = false }
    private val searchText = style.text(15f, 500)

    private val resume = HomePressLayout(style)
    private val resumeArt = HomeArtwork(style, false, 10)
    private val eyebrow = style.text(12f, 600)
    private val resumeTitle = style.text(16f, 700)
    private val resumeArtist = style.text(14f)
    private val bar = HomeProgress(style)
    private val play = FrameLayout(context)
    private val playIcon = StayIconView(context, "play")
    private var now: HomeNowPlaying? = null

    private val tiles = listOf(
        Tile("shuffle", "shuffle", "shuffleAll", "songsCount"),
        Tile("playlists", "tab-playlists", "playlists", "playlistsCount"),
        Tile("albums", "disc", "albums", "albumsCount"),
        Tile("artists", "artist", "artists", "artistsCount"),
    )
    private var counts = HomeCounts(0, 0, 0, 0)
    private var name = ""
    private var avatarUri = ""

    init {
        orientation = VERTICAL
        setPadding(style.dp(HomeBrand.SIDE), style.dp(HomeBrand.TOP), style.dp(HomeBrand.SIDE), 0)

        // brand row
        brandRow.gravity = Gravity.CENTER_VERTICAL
        brandRow.addView(disc, LayoutParams(style.dp(HomeBrand.DISC), style.dp(HomeBrand.DISC)))
        word.letterSpacing = -0.3f / HomeBrand.WORD_SP
        word.text = "StaySound"
        ViewCompat.setAccessibilityHeading(word, true)
        brandRow.addView(word, LayoutParams(0, -2, 1f).apply { marginStart = style.dp(HomeBrand.GAP) })
        avatar.clipToOutline = true
        avatar.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        avatar.addView(avatarInitial, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        avatar.addView(avatarIcon, FrameLayout.LayoutParams(style.dp(18), style.dp(18), Gravity.CENTER))
        avatar.addView(avatarImage, FrameLayout.LayoutParams(-1, -1))
        avatar.isFocusable = true; avatar.isClickable = true
        avatar.setOnClickListener { emit("settings", "") }
        brandRow.addView(avatar, LayoutParams(style.dp(40), style.dp(40)))
        addView(brandRow, LayoutParams(-1, style.dp(HomeBrand.ROW)))

        // search
        search.gravity = Gravity.CENTER_VERTICAL
        search.setPadding(style.dp(14), 0, style.dp(14), 0)
        search.addView(searchIcon, LayoutParams(style.dp(18), style.dp(18)))
        search.addView(searchText, LayoutParams(0, -2, 1f).apply { marginStart = style.dp(10) })
        search.isFocusable = true; search.isClickable = true
        search.setOnClickListener { emit("search", "") }
        addView(search, LayoutParams(-1, style.dp(48)).apply { topMargin = style.dp(10) })

        // resume
        resume.gravity = Gravity.CENTER_VERTICAL
        resume.setPadding(style.dp(12), style.dp(12), style.dp(12), style.dp(12))
        resume.addView(resumeArt, LayoutParams(style.dp(72), style.dp(72)))
        val meta = LinearLayout(context).apply { orientation = VERTICAL }
        resumeTitle.maxLines = 1; resumeArtist.maxLines = 1
        resumeTitle.letterSpacing = -0.16f / 16f
        meta.addView(eyebrow, LayoutParams(-1, -2).apply { bottomMargin = style.dp(3) })
        meta.addView(resumeTitle, LayoutParams(-1, -2))
        meta.addView(resumeArtist, LayoutParams(-1, -2).apply { topMargin = style.dp(1) })
        meta.addView(bar, LayoutParams(-1, style.dp(3)).apply { topMargin = style.dp(10) })
        resume.addView(meta, LayoutParams(0, -2, 1f).apply { marginStart = style.dp(14); marginEnd = style.dp(14) })
        play.addView(playIcon, FrameLayout.LayoutParams(style.dp(18), style.dp(18), Gravity.CENTER))
        play.isFocusable = true; play.isClickable = true
        play.setOnClickListener { togglePlay() }
        resume.addView(play, LayoutParams(style.dp(48), style.dp(48)))
        resume.isFocusable = true; resume.isClickable = true
        resume.setOnClickListener { now?.let { if (it.loaded) emit("openPlayer", "") else emit("play", it.item.id) } }
        addView(resume, LayoutParams(-1, -2).apply { topMargin = style.dp(18) })

        // shortcuts, 2 × 2
        for (row in tiles.chunked(2)) {
            val line = LinearLayout(context)
            row.forEachIndexed { index, tile ->
                line.addView(tile.view, LayoutParams(0, style.dp(64), 1f).apply { if (index == 0) marginEnd = style.dp(8) })
            }
            addView(line, LayoutParams(-1, -2).apply { topMargin = style.dp(8) })
        }
        (getChildAt(childCount - 2).layoutParams as LayoutParams).topMargin = style.dp(10)
    }

    private fun togglePlay() {
        val current = now ?: return
        if (current.loaded) emit("togglePlay", "") else emit("play", current.item.id)
    }

    fun bind(nowPlaying: HomeNowPlaying?, catalogCounts: HomeCounts, userName: String, avatar: String) {
        now = nowPlaying; counts = catalogCounts; name = userName
        if (avatar != avatarUri) {
            avatarUri = avatar
            if (avatar.isEmpty()) Glide.with(context.applicationContext).clear(avatarImage)
            else Glide.with(context.applicationContext).load(avatar).circleCrop().into(avatarImage)
        }
        resume.visibility = if (nowPlaying == null) GONE else VISIBLE
        nowPlaying?.let {
            resumeArt.bind(it.item, style.dp(72))
            resumeTitle.text = it.item.title
            resumeArtist.text = it.item.artist
            bar.progress = it.progress
        }
        paint()
    }

    fun paint() {
        val locale = Locale.forLanguageTag(style.label("locale").ifEmpty { "es" })
        disc.invalidate()
        word.setTextColor(style.ink)
        avatar.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(style.surface)
            if (!style.dark) setStroke(style.dp(1f).coerceAtLeast(1), style.line)
        }
        val initial = name.trim().firstOrNull()?.uppercase(locale).orEmpty()
        avatarInitial.text = initial; avatarInitial.setTextColor(style.secondary)
        avatarInitial.visibility = if (initial.isEmpty()) GONE else VISIBLE
        avatarIcon.visibility = if (initial.isEmpty()) VISIBLE else GONE
        avatarIcon.ink = style.secondary
        avatar.contentDescription = style.label("settings")
        avatar.foreground = style.ripple(20)

        search.background = style.shape(style.surface, 14)
        search.foreground = style.ripple(14)
        searchIcon.ink = style.secondary
        searchText.text = style.label("searchHint"); searchText.setTextColor(style.secondary)
        search.contentDescription = style.label("searchHint")

        resume.background = style.shape(style.surface, 18)
        resume.foreground = style.ripple(18)
        resumeArt.paint()
        eyebrow.text = style.label("continue"); eyebrow.setTextColor(style.secondary)
        resumeTitle.setTextColor(style.ink); resumeArtist.setTextColor(style.secondary)
        bar.invalidate()
        val playing = now?.playing == true
        playIcon.name = if (playing) "pause" else "play"
        playIcon.ink = style.onInk
        play.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(style.ink) }
        play.foreground = style.ripple(24, onDark = !style.dark)
        play.contentDescription = style.label(if (playing) "pause" else "play")
        now?.let { resume.contentDescription = "${style.label("continue")}: ${it.item.title}, ${it.item.artist}" }

        tiles.forEach { it.paint() }
    }

    private inner class Tile(val action: String, icon: String, val titleKey: String, val countKey: String) {
        val view = HomePressLayout(style)
        private val box = FrameLayout(context)
        private val glyph = StayIconView(context, icon).apply { interactive = false }
        private val title = style.text(14.5f, 700)
        private val count = style.text(12.5f)
        init {
            view.gravity = Gravity.CENTER_VERTICAL
            view.setPadding(style.dp(12), 0, style.dp(10), 0)
            box.addView(glyph, FrameLayout.LayoutParams(style.dp(18), style.dp(18), Gravity.CENTER))
            view.addView(box, LayoutParams(style.dp(36), style.dp(36)))
            val text = LinearLayout(context).apply { orientation = VERTICAL }
            title.maxLines = 1; count.maxLines = 1
            text.addView(title, LayoutParams(-1, -2))
            text.addView(count, LayoutParams(-1, -2).apply { topMargin = style.dp(1) })
            view.addView(text, LayoutParams(0, -2, 1f).apply { marginStart = style.dp(12) })
            view.isFocusable = true; view.isClickable = true
            view.setOnClickListener { emit(action, "") }
            title.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            count.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        fun paint() {
            val n = when (action) {
                "shuffle" -> counts.songs; "playlists" -> counts.playlists
                "albums" -> counts.albums; else -> counts.artists
            }
            val locale = Locale.forLanguageTag(style.label("locale").ifEmpty { "es" })
            title.text = style.label(titleKey); title.setTextColor(style.ink)
            count.text = style.label(countKey).replace("{n}", java.text.NumberFormat.getIntegerInstance(locale).format(n))
            count.setTextColor(style.secondary)
            glyph.ink = style.ink
            box.background = style.shape(style.surface, 10)
            view.background = style.outlined(14)
            view.foreground = style.ripple(14)
            view.contentDescription = "${title.text}, ${count.text}"
        }
    }
}

/** Thin listening progress, ink on a faint track. */
internal class HomeProgress(private val style: HomeStyle) : View(style.context) {
    var progress = 0f
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        paint.color = androidx.core.graphics.ColorUtils.setAlphaComponent(style.ink, if (style.dark) 31 else 40)
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        if (progress > 0f) {
            paint.color = style.ink
            canvas.drawRoundRect(0f, 0f, width * progress, height.toFloat(), r, r, paint)
        }
    }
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
        val dark = androidx.core.graphics.ColorUtils.calculateLuminance(style.background) < .5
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
