package expo.modules.androidshell

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import expo.modules.playerchrome.stayReadableAccent
import org.json.JSONObject

internal class ShellStyle(val context: Context) {
    var colors = JSONObject()
    var darkOverride: Boolean? = null
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun color(key: String, fallback: String): Int = runCatching {
        val raw = colors.optString(key, "")
        if (raw.isBlank()) Color.parseColor(fallback) else Color.parseColor(raw)
    }.getOrDefault(Color.parseColor(fallback))
    val surface get() = color("surface", if (darkOverride == false) "#FFFFFF" else "#141820")
    val dark get() = darkOverride ?: (ColorUtils.calculateLuminance(surface) < 0.5)
    val text get() = color("onSurface", if (dark) "#FFFFFF" else "#0B0B0C")
    val secondary get() = color("onSurfaceVariant", if (dark) "#CDD1DA" else "#5E5E64")
    val primary get() = stayReadableAccent(color("primary", if (dark) "#B9C3FF" else "#111113"), surface, dark)
    val error get() = stayReadableAccent(color("error", if (dark) "#FFB4AB" else "#C62828"), surface, dark)
    fun palette() = expo.modules.playerchrome.StayPalette(ColorUtils.setAlphaComponent(surface, 255), text, secondary, primary, dark, error)
    private fun face(weight: Int) = runCatching { com.facebook.react.common.assets.ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets) }.getOrNull()
    fun text(value: String, size: Float = 16f) = TextView(context).apply {
        text = value; textSize = size; setTextColor(this@ShellStyle.text); face(500)?.let { typeface = it }
    }
    fun button(label: String, destructive: Boolean = false, ctx: Context = context, action: () -> Unit) =
        MaterialButton(ctx, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = label; isAllCaps = false; minHeight = dp(48); face(700)?.let { typeface = it }
            val tint = if (destructive) this@ShellStyle.error else primary
            setTextColor(tint)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(tint, if (dark) 38 else 26))
            setOnClickListener { action() }
        }
}
