package expo.modules.playlistview

import expo.modules.playerchrome.StayIconView
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.Glide
import com.facebook.react.common.assets.ReactFontManager

internal class PlaylistStyle(val context: Context) {
    var colors = emptyMap<String, String>()
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun color(key: String, fallback: Int) = runCatching {
        val raw = colors[key]
        if (raw.isNullOrBlank()) fallback else Color.parseColor(raw)
    }.getOrDefault(fallback)
    val background get() = color("background", if (expo.modules.playerchrome.staySystemIsDark(context)) Color.BLACK else Color.WHITE)
    /** A playlist's own page, touched by its cover's color. */
    val page get() = expo.modules.playerchrome.stayPage(background, color("primary", background), dark, lightweight)
    val dark get() = expo.modules.playerchrome.stayIsDark(colors, background)
    val ink get() = color("text", if (dark) Color.WHITE else Color.rgb(11, 11, 12))
    val subtle get() = color("subtle", if (dark) Color.LTGRAY else Color.rgb(94, 94, 100))
    val primary get() = expo.modules.playerchrome.stayReadableAccent(color("primary", if (dark) Color.CYAN else Color.rgb(17, 17, 19)), background, dark)
    val secondary get() = expo.modules.playerchrome.stayReadableAccent(color("secondary", primary), background, dark)
    val surface get() = color("surface", if (dark) Color.DKGRAY else Color.WHITE)
    val variant get() = color("surfaceVariant", if (dark) surface else Color.rgb(242, 242, 243))
    val outline get() = color("outline", subtle)
    val outlineVariant get() = color("outlineVariant", expo.modules.playerchrome.stayHairline(ink, dark))
    val onPrimary get() = expo.modules.playerchrome.stayContrastInk(primary)
    val lightweight get() = colors["lightweight"] == "true"
    fun alpha(color: Int, alpha: Int) = ColorUtils.setAlphaComponent(color, alpha)
    fun shape(fill: Int, radius: Int = 16, border: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1).coerceAtLeast(1), border)
    }
    fun ripple(radius: Int = 16, onDark: Boolean = dark) =
        expo.modules.playerchrome.stayRipple(primary, dp(radius).toFloat(), onDark)
    fun palette(on: Int = surface) = expo.modules.playerchrome.StayPalette(on, ink, subtle, color("primary", ink), dark,
        color("error", if (dark) 0xFFFFB4AB.toInt() else 0xFFC62828.toInt()), !lightweight)
    fun text(value: String, size: Float, weight: Int = 500, color: Int = ink) = TextView(context).apply {
        text = value; textSize = size; includeFontPadding = false; setTextColor(color)
        typeface = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
        ellipsize = TextUtils.TruncateAt.END
    }
}

internal class PlaylistArtwork(private val style: PlaylistStyle, private val radius: Int) : FrameLayout(style.context) {
    val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val clip = Path()
    private var uri = ""
    init {
        background = style.shape(style.variant, radius); clipToOutline = radius > 0
        addView(image, LayoutParams(-1, -1))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private var seed = ""
    fun paint() {
        background = style.shape(style.variant, radius, if (!style.dark && radius > 0) style.outlineVariant else null)
    }
    /** Without artwork, [seed] draws the same StaySound cover every time. */
    fun bind(value: String, seed: String = "") {
        paint()
        if (seed != this.seed) { this.seed = seed; image.background = if (seed.isEmpty()) null else expo.modules.playerchrome.StayCoverDrawable(seed) }
        if (uri == value) return
        uri = value
        if (preview != null || (isAttachedToWindow && width > 0)) load()
    }
    private fun load() {
        preview?.let { image.setImageBitmap(it(uri)); return }
        Glide.with(context.applicationContext).load(uri.ifEmpty { null })
            .override(maxOf(width, height, style.dp(52)))
            .centerCrop().dontAnimate().into(image)
    }
    // Outline clipping lives on the render thread; a software canvas (off-device previews) needs the path.
    override fun dispatchDraw(canvas: Canvas) {
        if (radius <= 0 || canvas.isHardwareAccelerated) { super.dispatchDraw(canvas); return }
        val r = style.dp(radius).toFloat()
        clip.rewind(); clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, Path.Direction.CW)
        canvas.save(); canvas.clipPath(clip); super.dispatchDraw(canvas); canvas.restore()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); if (isAttachedToWindow && w > 0) load() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (width > 0) load() }
    override fun onDetachedFromWindow() { if (preview == null) Glide.with(context.applicationContext).clear(image); super.onDetachedFromWindow() }
    companion object {
        /** Off-device previews paint artwork from here instead of loading it. */
        var preview: ((String) -> Bitmap?)? = null
    }
}

/** Catalogue icon (StayIcons). Status marks sit inside pressable rows, so they stay still. */
internal class PlaylistGlyph(style: PlaylistStyle, kind: String, tint: Int = style.ink) : StayIconView(style.context, glyphName(kind)) {
    init { ink = tint; interactive = kind !in STATIC }
    private companion object {
        val STATIC = setOf("done", "error", "playing", "pause", "playlist", "album")
        fun glyphName(kind: String) = when (kind) { "more" -> "more-vertical"; "album" -> "disc"; else -> kind }
    }
}
