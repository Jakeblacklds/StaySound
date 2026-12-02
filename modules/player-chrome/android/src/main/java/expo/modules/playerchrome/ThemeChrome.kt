package expo.modules.playerchrome

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.view.Window
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.R as MaterialR

/**
 * Shared light/dark chrome helpers for every StaySound native Android module.
 * All UI modules depend on :player-chrome, so dialogs, bottom sheets, ripples,
 * contrast guards, and system bar icons stay consistent in both themes.
 */
fun stayThemeContext(base: Context, dark: Boolean): Context = ContextThemeWrapper(
    base,
    if (dark) MaterialR.style.Theme_Material3_Dark_NoActionBar
    else MaterialR.style.Theme_Material3_Light_NoActionBar,
)

fun staySystemIsDark(context: Context): Boolean =
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

fun stayIsDark(colors: Map<String, String>, fallbackBackground: Int): Boolean {
    val flag = colors["dark"]?.trim()?.lowercase()
    if (flag == "true") return true
    if (flag == "false") return false
    return ColorUtils.calculateLuminance(fallbackBackground) < 0.5
}

fun stayContrastInk(fill: Int): Int {
    val darkInk = Color.rgb(11, 11, 12)
    val lightInk = Color.WHITE
    return if (ColorUtils.calculateContrast(lightInk, fill) >= ColorUtils.calculateContrast(darkInk, fill)) {
        lightInk
    } else {
        darkInk
    }
}

/** Pulls an accent into WCAG AA (>= 4.5:1) against [against], preserving hue. */
fun stayReadableAccent(accent: Int, against: Int, dark: Boolean, minRatio: Double = 4.5): Int {
    val opaqueAgainst = ColorUtils.setAlphaComponent(against, 255)
    val opaqueAccent = ColorUtils.setAlphaComponent(accent, 255)
    if (ColorUtils.calculateContrast(opaqueAccent, opaqueAgainst) >= minRatio) return opaqueAccent
    val target = if (dark) Color.WHITE else Color.rgb(11, 11, 12)
    var lo = 0f
    var hi = 1f
    var best = target
    for (i in 0 until 8) {
        val mid = (lo + hi) * 0.5f
        val candidate = ColorUtils.blendARGB(opaqueAccent, target, mid)
        if (ColorUtils.calculateContrast(candidate, opaqueAgainst) >= minRatio) {
            best = candidate
            hi = mid
        } else {
            lo = mid
        }
    }
    return best
}

fun stayRipple(tint: Int, radiusPx: Float, onDark: Boolean): RippleDrawable {
    val base = if (onDark) {
        if (ColorUtils.calculateLuminance(tint) < 0.25) Color.WHITE else tint
    } else {
        if (ColorUtils.calculateLuminance(tint) > 0.72) Color.rgb(11, 11, 12) else tint
    }
    val alpha = if (onDark) 44 else 28
    val mask = GradientDrawable().apply {
        setColor(Color.WHITE)
        cornerRadius = radiusPx
    }
    return RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(base, alpha)), null, mask)
}

fun stayStyleBottomSheet(dialog: BottomSheetDialog, surface: Int, dark: Boolean, radiusPx: Float) {
    dialog.window?.let { window ->
        window.setDimAmount(if (dark) 0.54f else 0.32f)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightNavigationBars = !dark
        controller.isAppearanceLightStatusBars = !dark
    }
    dialog.findViewById<View>(MaterialR.id.design_bottom_sheet)?.background = GradientDrawable().apply {
        setColor(surface)
        cornerRadii = floatArrayOf(radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f)
    }
}

fun stayApplySystemBars(window: Window, dark: Boolean) {
    val controller = WindowInsetsControllerCompat(window, window.decorView)
    controller.isAppearanceLightStatusBars = !dark
    controller.isAppearanceLightNavigationBars = !dark
}

fun stayHairline(ink: Int, dark: Boolean): Int =
    ColorUtils.setAlphaComponent(ink, if (dark) 24 else 26)
