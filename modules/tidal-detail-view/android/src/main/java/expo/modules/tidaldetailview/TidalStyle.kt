package expo.modules.tidaldetailview

import expo.modules.playerchrome.StayIconView
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.facebook.react.common.assets.ReactFontManager

internal class TidalStyle(val context: Context) {
    var colors = emptyMap<String, String>()
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun color(key: String, fallback: Int) = runCatching {
        val raw = colors[key]
        if (raw.isNullOrBlank()) fallback else Color.parseColor(raw)
    }.getOrDefault(fallback)
    private val base get() = color("background", if (expo.modules.playerchrome.staySystemIsDark(context)) Color.BLACK else Color.WHITE)
    /** One solid tone with a breath of the page's color, like the library's own albums and artists. */
    val background get() = expo.modules.playerchrome.stayPage(base, color("primary", base), expo.modules.playerchrome.stayIsDark(colors, base), lightweight)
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
    fun palette(on: Int = background) = expo.modules.playerchrome.StayPalette(on, ink, subtle, color("primary", ink), dark,
        color("error", if (dark) 0xFFFFB4AB.toInt() else 0xFFC62828.toInt()), colors["motion"] != "off")
    fun text(value: String, size: Float, weight: Int = 500, color: Int = ink) = TextView(context).apply {
        text = value; textSize = size; includeFontPadding = false; setTextColor(color)
        typeface = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
        ellipsize = TextUtils.TruncateAt.END
    }
}

/** Catalogue icon (StayIcons). Status marks sit inside pressable rows, so they stay still. */
internal class TidalGlyph(style: TidalStyle, kind: String, tint: Int = style.ink) : StayIconView(style.context, glyphName(kind)) {
    init { ink = tint; interactive = kind !in STATIC }
    private companion object {
        val STATIC = setOf("done", "error", "playing", "pause", "playlist", "album")
        fun glyphName(kind: String) = when (kind) { "more" -> "more-vertical"; "album" -> "disc"; else -> kind }
    }
}
