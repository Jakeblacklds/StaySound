package expo.modules.searchview

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.facebook.react.common.assets.ReactFontManager

internal class SearchStyle(val context: Context) {
    var colors: Map<String, String> = emptyMap()
    val dark: Boolean get() = expo.modules.playerchrome.stayIsDark(
        colors,
        runCatching { Color.parseColor(colors["background"]) }
            .getOrDefault(if (expo.modules.playerchrome.staySystemIsDark(context)) Color.rgb(18, 18, 18) else Color.WHITE),
    )
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun color(key: String): Int = runCatching {
        val raw = colors[key]
        if (raw.isNullOrBlank()) throw IllegalArgumentException()
        Color.parseColor(raw)
    }.getOrDefault(
        if (dark) when (key) {
            "background", "surface" -> Color.rgb(18, 18, 18)
            "surfaceVariant" -> Color.rgb(38, 38, 38)
            "primary" -> Color.rgb(177, 205, 247)
            "onPrimary" -> Color.BLACK
            "error" -> Color.rgb(255, 180, 171)
            "outline", "outlineVariant" -> Color.rgb(64, 68, 78)
            else -> Color.WHITE
        } else when (key) {
            "background", "surface" -> Color.WHITE
            "surfaceVariant" -> Color.rgb(242, 242, 243)
            "primary" -> Color.rgb(17, 17, 19)
            "onPrimary" -> Color.WHITE
            "error" -> Color.rgb(198, 40, 40)
            "outline" -> Color.rgb(199, 199, 204)
            "outlineVariant" -> Color.rgb(230, 230, 232)
            "onSurfaceVariant" -> Color.rgb(94, 94, 100)
            else -> Color.rgb(11, 11, 12)
        })
    fun ink(key: String = "onSurface", surface: String = "background"): Int {
        val background = ColorUtils.setAlphaComponent(color(surface), 255)
        val candidate = ColorUtils.setAlphaComponent(color(key), 255)
        if (ColorUtils.calculateContrast(candidate, background) >= 4.5) return candidate
        val target = if (ColorUtils.calculateLuminance(background) < 0.4) Color.WHITE else Color.rgb(11, 11, 12)
        for (i in 1..20) {
            val next = ColorUtils.blendARGB(candidate, target, i / 20f)
            if (ColorUtils.calculateContrast(next, background) >= 4.5) return next
        }
        return target
    }
    fun shape(fill: Int, radius: Int = 12, stroke: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (stroke != Color.TRANSPARENT) setStroke(dp(1).coerceAtLeast(1), stroke)
    }
    fun ripple(fill: Int = Color.TRANSPARENT, onDark: Boolean = dark): RippleDrawable {
        val tint = if (onDark) {
            val p = color("primary")
            if (ColorUtils.calculateLuminance(p) < 0.25) Color.WHITE else p
        } else ink("primary")
        return RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(tint, if (onDark) 42 else 28)),
            shape(fill), shape(Color.WHITE),
        )
    }
    /** Technical detail (stage, format, MB) is set in mono — a StaySound rule. */
    fun mono(): android.graphics.Typeface = runCatching {
        ReactFontManager.getInstance().getTypeface("SpaceMono", 400, false, context.assets)
    }.getOrNull() ?: android.graphics.Typeface.MONOSPACE
    fun font(weight: Int) = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
    fun palette(on: String) = expo.modules.playerchrome.StayPalette(color(on), ink("onSurface", on), ink("onSurfaceVariant", on), color("primary"), dark, color("error"))
    fun text(size: Float, weight: Int = 500) = TextView(context).apply {
        textSize = size; typeface = font(weight); includeFontPadding = false; setTextColor(ink())
    }
}
