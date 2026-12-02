package expo.modules.homeview

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.facebook.react.common.assets.ReactFontManager
import expo.modules.playerchrome.StayIconView

/** StaySound Home type, color, and tactile shape tokens. */
internal class HomeStyle(val context: Context) {
    var lightweight = false
    val motionEnabled get() = !lightweight && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())
    var colors = emptyMap<String, String>()
    var labels = emptyMap<String, String>()
    fun dp(value: Float) = (value * context.resources.displayMetrics.density).toInt()
    fun dp(value: Int) = dp(value.toFloat())
    fun dpF(value: Float) = value * context.resources.displayMetrics.density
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
    val line get() = ColorUtils.blendARGB(background, ink, if (dark) .12f else .10f)
    val onAccent: Int get() = expo.modules.playerchrome.stayContrastInk(primary)

    fun text(size: Float, weight: Int = 500) = TextView(context).apply {
        textSize = size
        includeFontPadding = false
        typeface = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
        setTextColor(ink)
        ellipsize = TextUtils.TruncateAt.END
    }

    fun shape(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dpF(radius.toFloat())
    }

    fun circle(fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(fill)
    }

    fun ripple(radius: Int = 12, onDark: Boolean = dark) =
        expo.modules.playerchrome.stayRipple(primary, dpF(radius.toFloat()), onDark)

    /** True circular ripple for circular covers and icon buttons. */
    fun circleRipple(onDark: Boolean = dark): RippleDrawable {
        val base = if (onDark) {
            if (ColorUtils.calculateLuminance(primary) < 0.25) Color.WHITE else primary
        } else {
            if (ColorUtils.calculateLuminance(primary) > 0.72) Color.rgb(11, 11, 12) else primary
        }
        val mask = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        return RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(base, if (onDark) 44 else 28)), null, mask)
    }
}

/**
 * Circular or rounded-square artwork with StaySound's refined optical rim, subtle vinyl sheen
 * on the hero disc, and ambient elevation so dark or white covers never bleed into the page.
 */
internal class HomeArtwork(
    private val style: HomeStyle,
    private val circle: Boolean,
    private val radius: Int = 12,
) : FrameLayout(style.context) {
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val fallback = View(context)
    private val rim = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE }
        private val rect = RectF()
        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val r = minOf(cx, cy)
            val dp1 = style.dpF(1f).coerceAtLeast(1f)
            if (hero) {
                // Restrained vinyl sheen: two ultra-subtle concentric hairlines near the rim.
                paint.strokeWidth = dp1 * 0.75f
                paint.color = Color.argb(if (style.dark) 18 else 14, 255, 255, 255)
                canvas.drawCircle(cx, cy, r * 0.88f, paint)
                canvas.drawCircle(cx, cy, r * 0.78f, paint)
                // Crisp outer optical rim + soft inner highlight bevel.
                paint.strokeWidth = dp1
                paint.color = if (style.dark) Color.argb(46, 255, 255, 255) else Color.argb(30, 11, 11, 12)
                canvas.drawCircle(cx, cy, r - dp1 * 0.5f, paint)
                paint.strokeWidth = dp1 * 0.85f
                paint.color = Color.argb(if (style.dark) 24 else 42, 255, 255, 255)
                canvas.drawCircle(cx, cy, r - dp1 * 1.6f, paint)
            } else if (circle) {
                // Jewel-like circular cover rim: keeps dark covers crisp on OLED black and white covers clean on light.
                paint.strokeWidth = dp1
                paint.color = if (style.dark) Color.argb(40, 255, 255, 255) else Color.argb(26, 11, 11, 12)
                canvas.drawCircle(cx, cy, r - dp1 * 0.5f, paint)
                paint.strokeWidth = dp1 * 0.75f
                paint.color = Color.argb(if (style.dark) 18 else 34, 255, 255, 255)
                canvas.drawCircle(cx, cy, r - dp1 * 1.5f, paint)
            } else {
                paint.strokeWidth = dp1
                paint.color = if (style.dark) Color.argb(24, 255, 255, 255) else Color.argb(24, 11, 11, 12)
                val inset = dp1 * 0.5f
                rect.set(inset, inset, w - inset, h - inset)
                val corner = style.dpF(radius.toFloat())
                canvas.drawRoundRect(rect, corner, corner, paint)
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
                else outline.setRoundRect(0, 0, width, height, style.dpF(radius.toFloat()))
            }
        }
        addView(fallback, LayoutParams(-1, -1))
        addView(image, LayoutParams(-1, -1))
        addView(rim, LayoutParams(-1, -1))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun bind(item: HomeItem, size: Int, large: Boolean = false) {
        hero = large
        val seed = expo.modules.playerchrome.StayCover.seed(item.title, item.artist)
        if (seed != coverSeed) {
            coverSeed = seed
            fallback.background = expo.modules.playerchrome.StayCoverDrawable(seed)
        }
        val first = item.displayArtwork
        val second = item.fallbackThumbnail
        if (primaryUri != first || fallbackUri != second || imageSize != size) {
            primaryUri = first; fallbackUri = second; imageSize = size
            if (isAttachedToWindow) load()
        }
        paint()
    }

    fun paint() {
        setBackgroundColor(style.surface)
        elevation = when {
            hero -> style.dpF(if (style.dark) 12f else 14f)
            circle -> style.dpF(if (style.dark) 4f else 6f)
            else -> style.dpF(if (style.dark) 2f else 4f)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            val shadow = if (style.dark) Color.BLACK else Color.rgb(18, 18, 22)
            outlineSpotShadowColor = shadow
            outlineAmbientShadowColor = shadow
        }
        rim.invalidate()
    }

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

/** Catalogue icon (StayIcons): the play wedge, or the disc used as an artwork fallback. */
internal class HomeGlyph(style: HomeStyle, play: Boolean) : StayIconView(style.context, if (play) "play" else "disc") {
    var tint by this::ink
    init { ink = style.ink; interactive = play }
}
