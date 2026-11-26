package expo.modules.homeview

import expo.modules.playerchrome.StayIconView
import android.animation.ValueAnimator
import android.os.Build
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.facebook.react.common.assets.ReactFontManager

/** The existing Home's type and shape tokens, in sp/dp rather than pixels. */
internal class HomeStyle(val context: Context) {
    var lightweight = false
    val motionEnabled get() = !lightweight && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())
    var colors = emptyMap<String, String>()
    var labels = emptyMap<String, String>()
    fun dp(value: Float) = (value * context.resources.displayMetrics.density).toInt()
    fun dp(value: Int) = dp(value.toFloat())
    fun label(key: String) = labels[key].orEmpty()
    fun color(key: String, fallback: Int = Color.TRANSPARENT): Int =
        runCatching { Color.parseColor(colors[key]) }.getOrDefault(fallback)
    val background get() = color("background", if (expo.modules.playerchrome.staySystemIsDark(context)) Color.BLACK else Color.WHITE)
    val dark get() = expo.modules.playerchrome.stayIsDark(colors, background)
    val primary get() = expo.modules.playerchrome.stayReadableAccent(color("primary", if (dark) Color.WHITE else Color.rgb(17, 17, 19)), background, dark)
    val ink get() = color("onSurface", if (dark) Color.WHITE else Color.rgb(11, 11, 12))
    val secondary get() = color("onSurfaceVariant", if (dark) Color.LTGRAY else Color.rgb(94, 94, 100))
    val surface get() = color("surfaceVariant", if (dark) Color.DKGRAY else Color.rgb(242, 242, 243))
    val panel get() = if (dark) ColorUtils.blendARGB(background, surface, .55f) else color("surface", Color.WHITE)
    /** Hairlines and tile outlines: a whisper of ink on the page. */
    val line get() = ColorUtils.blendARGB(background, ink, if (dark) .12f else .10f)
    /** Ink for primary controls. The page stays monochrome; album colour lives in the artwork. */
    val onInk get() = background
    fun outlined(radius: Int) = GradientDrawable().apply {
        setColor(Color.TRANSPARENT); cornerRadius = dp(radius).toFloat(); setStroke(dp(1f).coerceAtLeast(1), line)
    }
    // Playback artwork supplies the accent; choose the matching readable play glyph.
    val onAccent: Int get() = expo.modules.playerchrome.stayContrastInk(primary)
    fun text(size: Float, weight: Int = 500) = TextView(context).apply {
        textSize = size
        includeFontPadding = false
        typeface = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
        setTextColor(ink)
        ellipsize = TextUtils.TruncateAt.END
    }
    fun shape(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
    }
    fun ripple(radius: Int = 12, onDark: Boolean = dark) =
        expo.modules.playerchrome.stayRipple(primary, dp(radius).toFloat(), onDark)
}

internal class HomeArtwork(private val style: HomeStyle, private val circle: Boolean, private val radius: Int = 16) : FrameLayout(style.context) {
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    // No artwork → a StaySound cover under the image; Glide paints over it when art arrives.
    private val fallback = View(context)
    private val ring = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE }
        private val rect = RectF()
        override fun onDraw(canvas: Canvas) {
            if (hero) {
                paint.color = ColorUtils.setAlphaComponent(style.ink, 36)
                paint.strokeWidth = 1f
                canvas.drawCircle(width / 2f, height / 2f, width / 2f - paint.strokeWidth / 2, paint)
            } else if (circle) {
                paint.color = ColorUtils.setAlphaComponent(style.ink, 45); paint.strokeWidth = 1f
                canvas.drawCircle(width / 2f, height / 2f, width / 2f - .5f, paint)
            } else if (!style.dark) {
                paint.color = ColorUtils.setAlphaComponent(style.ink, 24)
                paint.strokeWidth = style.dp(1f).coerceAtLeast(1).toFloat()
                val inset = paint.strokeWidth / 2f
                rect.set(inset, inset, width - inset, height - inset)
                val r = style.dp(radius).toFloat()
                canvas.drawRoundRect(rect, r, r, paint)
            }
        }
    }
    var hero = false
    private var coverSeed = ""
    private var primaryUri = ""
    private var fallbackUri = ""
    private var imageSize = 0
    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (circle) outline.setOval(0, 0, width, height)
                else outline.setRoundRect(0, 0, width, height, style.dp(radius).toFloat())
            }
        }
        addView(fallback, LayoutParams(-1, -1))
        addView(image, LayoutParams(-1, -1))
        addView(ring, LayoutParams(-1, -1))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    fun bind(item: HomeItem, size: Int, large: Boolean = false) {
        hero = large
        val seed = expo.modules.playerchrome.StayCover.seed(item.title, item.artist)
        if (seed != coverSeed) { coverSeed = seed; fallback.background = expo.modules.playerchrome.StayCoverDrawable(seed) }
        val first = item.displayArtwork
        val second = item.fallbackThumbnail
        if (primaryUri != first || fallbackUri != second || imageSize != size) {
            primaryUri = first; fallbackUri = second; imageSize = size
            if (isAttachedToWindow) load()
        }
        paint()
    }
    fun paint() { setBackgroundColor(style.surface); ring.invalidate() }
    private fun load() {
        val glide = Glide.with(context.applicationContext)
        val placeholder = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        val request = glide.load(primaryUri.ifEmpty { null }).override(imageSize.coerceAtLeast(1))
            .centerCrop().placeholder(placeholder)
        if (style.motionEnabled) request.transition(DrawableTransitionOptions.withCrossFade(180))
        else request.dontAnimate()
        if (fallbackUri.isNotEmpty() && fallbackUri != primaryUri) {
            request.error(glide.load(fallbackUri).override(imageSize.coerceAtLeast(1)).centerCrop().dontAnimate())
        }
        request.into(image)
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); load() }
    override fun onDetachedFromWindow() { Glide.with(context.applicationContext).clear(image); super.onDetachedFromWindow() }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); invalidateOutline() }
}

/** Same filled Play silhouette as the app's SVG. Disc fallback stays vector-native. */
/** Catalogue icon (StayIcons): the play wedge, or the disc used as an artwork fallback. */
internal class HomeGlyph(style: HomeStyle, play: Boolean) : StayIconView(style.context, if (play) "play" else "disc") {
    var tint by this::ink
    init { ink = style.ink; interactive = play }
}
