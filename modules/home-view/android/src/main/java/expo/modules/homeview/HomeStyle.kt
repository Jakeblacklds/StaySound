package expo.modules.homeview

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.facebook.react.common.assets.ReactFontManager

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

    fun palette(on: Int = background) = expo.modules.playerchrome.StayPalette(on, ink, secondary, primary, dark, motion = motionEnabled)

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
