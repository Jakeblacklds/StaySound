package expo.modules.playerchrome

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.json.JSONArray

/**
 * Lists every lyric found for a track so the listener can switch source without leaving the
 * player or the karaoke screen. The best lyric is already showing; this only overrides it.
 */
class LyricsChoiceSheet(
    private val context: Context,
    private val onChoose: (String) -> Unit,
) {
    private var dialog: BottomSheetDialog? = null
    val isShowing get() = dialog?.isShowing == true

    fun dismiss() { dialog?.dismiss(); dialog = null }

    /** [choices] items: id, title, artist, album, duration (s), provider, wordLevel, exact. */
    fun show(
        choices: JSONArray, selectedId: String, trackTitle: String, trackArtist: String, trackDurationMs: Long,
        dark: Boolean, accent: Int, heightPx: Int, bottomInsetPx: Int,
    ) {
        dismiss()
        if (choices.length() == 0) return
        val density = context.resources.displayMetrics.density
        fun dp(value: Float) = value * density
        fun px(value: Int) = (value * density).toInt()
        val ui = stayThemeContext(context, dark)
        val sheet = BottomSheetDialog(ui)
        dialog = sheet
        val sheetBg = if (dark) 0xff151519.toInt() else 0xfff8f8fa.toInt()
        val safeAccent = stayReadableAccent(accent, sheetBg, dark)
        val ink = if (dark) Color.WHITE else 0xff0b0b0c.toInt()
        val secondary = withAlpha(ink, .67f)
        fun copy(value: String, size: Float, weight: Int = 500, color: Int = ink) = ui.chromeText(size, weight).apply {
            text = value; setTextColor(color); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        fun surface(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

        val body = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL; clipToOutline = true
            background = GradientDrawable().apply {
                setColor(sheetBg)
                cornerRadii = floatArrayOf(dp(24f), dp(24f), dp(24f), dp(24f), 0f, 0f, 0f, 0f)
            }
            setPadding(0, 0, 0, maxOf(bottomInsetPx, px(16)))
        }
        val handle = FrameLayout(ui)
        handle.addView(View(ui).apply { background = surface(withAlpha(secondary, .5f), dp(2f)) }, FrameLayout.LayoutParams(px(34), px(4), Gravity.CENTER))
        body.addView(handle, LinearLayout.LayoutParams(-1, px(24)))
        val header = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), 0, px(20), px(14)) }
        header.addView(copy("Letras", 20f, 700))
        header.addView(copy("${choices.length()} ${if (choices.length() == 1) "disponible" else "disponibles"} para $trackTitle / $trackArtist", 13f, 400, secondary).apply {
            setSingleLine(false); maxLines = 2
        })
        body.addView(header)

        val list = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        val requested = (trackDurationMs / 1000).toInt()
        for (i in 0 until choices.length()) {
            val choice = choices.getJSONObject(i)
            val id = choice.optString("id")
            val selected = id == selectedId
            val wordLevel = choice.optBoolean("wordLevel")
            val row = LinearLayout(ui).apply {
                gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(72); setPadding(px(20), px(12), px(20), px(12)); isFocusable = true
                if (selected) background = surface(withAlpha(safeAccent, .1f), 0f)
                foreground = stayRipple(safeAccent, 0f, dark)
            }
            val info = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
            val badges = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
            fun badge(label: String, tint: Int) = copy(label, 10.5f, 700, tint).apply {
                setPadding(px(7), px(3), px(7), px(3)); background = surface(withAlpha(tint, .14f), dp(6f))
            }
            badges.addView(copy(choice.optString("provider").ifEmpty { "Letra" }, 16f, 600), LinearLayout.LayoutParams(-2, -2).apply { rightMargin = px(10) })
            badges.addView(badge(if (wordLevel) "palabra por palabra" else "línea por línea", if (wordLevel) safeAccent else secondary))
            info.addView(badges)
            val seconds = choice.optDouble("duration", 0.0).toInt()
            val duration = if (seconds > 0) "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}" else ""
            val delta = if (seconds > 0 && requested > 0) {
                val d = seconds - requested
                if (d == 0) "misma duración" else "${if (d > 0) "+" else ""}${d}s"
            } else ""
            val album = choice.optString("album").takeUnless { it == "null" }.orEmpty()
            val detail = listOf(
                if (choice.has("exact") && !choice.optBoolean("exact")) "otra versión" else "",
                album, duration, delta,
            ).filter { it.isNotEmpty() }.joinToString(" / ")
            if (detail.isNotEmpty()) info.addView(copy(detail, 11.5f, 400, secondary), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(5) })
            row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            if (selected) row.addView(copy("En uso", 11f, 700, safeAccent), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = px(8) })
            row.contentDescription = "${choice.optString("provider")}, ${if (wordLevel) "palabra por palabra" else "línea por línea"}${if (selected) ", en uso" else ""}"
            row.setOnClickListener { dismiss(); if (!selected) onChoose(id) }
            list.addView(row)
            if (i < choices.length() - 1) list.addView(View(ui).apply { setBackgroundColor(withAlpha(ink, .09f)) },
                LinearLayout.LayoutParams(-1, 1).apply { leftMargin = px(20); rightMargin = px(20) })
        }
        body.addView(ScrollView(ui).apply { isVerticalScrollBarEnabled = false; addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        sheet.setContentView(body)
        sheet.setOnDismissListener { if (dialog === sheet) dialog = null }
        sheet.setOnShowListener {
            stayStyleBottomSheet(sheet, Color.TRANSPARENT, dark, dp(24f))
            val container = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            container?.setBackgroundColor(Color.TRANSPARENT)
            container?.layoutParams = container?.layoutParams?.apply { height = (heightPx * .68f).toInt().coerceAtLeast(px(260)) }
            sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.show()
    }

    private fun withAlpha(color: Int, alpha: Float) =
        androidx.core.graphics.ColorUtils.setAlphaComponent(color, (255 * alpha).toInt().coerceIn(0, 255))
}
