package expo.modules.detailview

import expo.modules.playerchrome.StayIconView
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.View
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.facebook.react.common.assets.ReactFontManager

internal class DetailStyle(val context: Context) {
    var colors = emptyMap<String, String>()
    var labels = emptyMap<String, String>()
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun label(key: String) = labels[key].orEmpty()
    fun color(key: String, fallback: Int) = runCatching {
        val raw = colors[key]
        if (raw.isNullOrBlank()) fallback else Color.parseColor(raw)
    }.getOrDefault(fallback)
    private val base get() = color("background", if (expo.modules.playerchrome.staySystemIsDark(context)) Color.BLACK else Color.WHITE)
    /** The page takes a breath of the cover's color: one solid tone, kept dark enough (or pale enough) to read on. */
    val background: Int get() {
        val tone = color("paletteBackground", base); val night = expo.modules.playerchrome.stayIsDark(colors, base)
        if (lightweight) return base
        for (amount in floatArrayOf(.55f, .35f, .2f, .1f)) {
            val page = ColorUtils.blendARGB(base, tone, amount); val light = ColorUtils.calculateLuminance(page)
            if (if (night) light < .03 else light > .8) return page
        }
        return base
    }
    val dark get() = expo.modules.playerchrome.stayIsDark(colors, background)
    val ink get() = color("text", if (dark) Color.WHITE else Color.rgb(11, 11, 12))
    val subtle get() = ColorUtils.setAlphaComponent(ink, if (dark) 170 else 155)
    val primary get() = expo.modules.playerchrome.stayReadableAccent(color("primary", if (dark) Color.LTGRAY else Color.rgb(17, 17, 19)), background, dark)
    val surface get() = color("surface", if (dark) Color.DKGRAY else Color.rgb(242, 242, 243))
    val outlineVariant get() = color("outlineVariant", expo.modules.playerchrome.stayHairline(ink, dark))
    val onPrimary get() = expo.modules.playerchrome.stayContrastInk(primary)
    val lightweight get() = colors["lightweight"] == "true"
    fun shape(fill: Int, radius: Int, border: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (border != Color.TRANSPARENT) setStroke(dp(1).coerceAtLeast(1), border)
    }
    fun ripple(radius: Int = 16, onDark: Boolean = dark) =
        expo.modules.playerchrome.stayRipple(primary, dp(radius).toFloat(), onDark)
    fun palette(on: Int = background) = expo.modules.playerchrome.StayPalette(on, ink, subtle, color("primary", ink), dark, motion = !lightweight)
    fun text(size: Float, weight: Int = 500) = TextView(context).apply {
        textSize = size; includeFontPadding = false; setTextColor(ink)
        typeface = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
        ellipsize = TextUtils.TruncateAt.END
    }
}

/** Catalogue icon (StayIcons); "album" is the disc. */
internal class DetailGlyph(style: DetailStyle, kind: String) : StayIconView(style.context, glyphName(kind)) {
    var kind = kind
        set(value) { field = value; name = glyphName(value); interactive = value !in PLACEHOLDERS }
    var tint by this::ink
    init { ink = style.ink; interactive = kind !in PLACEHOLDERS }
    private companion object {
        val PLACEHOLDERS = setOf("album", "artist")
        fun glyphName(kind: String) = if (kind == "album") "disc" else kind
    }
}
