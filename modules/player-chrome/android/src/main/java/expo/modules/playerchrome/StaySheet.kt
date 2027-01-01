package expo.modules.playerchrome

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/** One line of a [StaySheet]: what it says, what it shows beside it and what it does. */
class StayOption(
    val label: String,
    val detail: String = "",
    val icon: String = "",
    /** A colour dot instead of an icon. */
    val swatch: Int? = null,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    /** Leaves the sheet open, e.g. a row that unfolds more rows or opens the next page. */
    val stays: Boolean = false,
    val onSelect: () -> Unit,
)

/**
 * The sheet every native dialog uses: same handle, corner, title and arrival as [TrackActionsSheet].
 * Pages swap inside one sheet with [page] instead of closing one window to open another.
 */
open class StaySheet(private val base: Context, val palette: StayPalette, private val closeLabel: String = "Cerrar") :
    BottomSheetDialog(stayThemeContext(base, palette.dark)) {
    private val density = base.resources.displayMetrics.density
    protected fun dp(value: Int) = (value * density).toInt()
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val title = context.stayText("", 22f, 700, palette.ink)
    private val back = glyph("back") { onBack?.invoke() }
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; isFillViewport = false; clipToPadding = false; addView(column) }
    private var onBack: (() -> Unit)? = null
    private var pending: (() -> Unit)? = null
    private var closed: (() -> Unit)? = null
    private var chosen = false

    init {
        column.setPadding(dp(16), dp(10), dp(16), dp(16))
        column.addView(FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(View(context).apply { background = roundSurface(ColorUtils.setAlphaComponent(palette.ink, 65), dp(2).toFloat()) },
                FrameLayout.LayoutParams(dp(32), dp(4), Gravity.CENTER))
        }, LinearLayout.LayoutParams(-1, dp(16)))
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48) }
        header.addView(back.apply { visibility = View.GONE }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = -dp(5) })
        header.addView(title.apply { ViewCompat.setAccessibilityHeading(this, true); maxLines = 2; setPadding(dp(8), 0, dp(8), 0); letterSpacing = -.015f },
            LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(glyph("close") { cancel() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        column.addView(header, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(12) })
        column.addView(body, LinearLayout.LayoutParams(-1, -2))
        setContentView(scroll)
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        behavior.maxWidth = dp(640); behavior.skipCollapsed = true
        dismissWithAnimation = palette.motion
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, keyboard))
            insets
        }
        setOnShowListener {
            stayStyleBottomSheet(this, palette.surface, palette.dark, dp(28).toFloat())
            findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)?.clipToOutline = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            ViewCompat.requestApplyInsets(scroll)
            arrive(body, 0f, 16f)
        }
        // A choice runs once the sheet has left, so it never opens a window under this one.
        setOnDismissListener {
            val action = pending; pending = null
            action?.invoke(); closed?.invoke()
        }
    }

    private fun glyph(name: String, action: () -> Unit) = StayIconView(context, name).apply {
        ink = palette.muted; motion.enabled = palette.motion
        setPadding(dp(13), dp(13), dp(13), dp(13)); contentDescription = if (name == "back") "Volver" else closeLabel
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES; isFocusable = true
        background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.ink, 25)), null, roundSurface(Color.WHITE, dp(24).toFloat()))
        setOnClickListener { action() }
    }
    private fun arrive(view: View, x: Float, y: Float) {
        view.animate().cancel()
        if (!palette.motion) { view.alpha = 1f; view.translationX = 0f; view.translationY = 0f; return }
        view.alpha = .3f; view.translationX = x * density; view.translationY = y * density
        view.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(280).setInterpolator(STAY_SETTLE).start()
    }

    /** Replaces what the sheet shows. Going deeper slides in from the right; going back, from the left. */
    fun page(heading: String, back: (() -> Unit)? = null, build: StaySheet.() -> Unit): StaySheet {
        val deeper = back != null && onBack == null; val returning = back == null && onBack != null
        // The same page with fresh data stays where it is.
        val refresh = title.text.toString() == heading && !deeper && !returning
        title.text = heading; onBack = back
        this.back.visibility = if (back == null) View.GONE else View.VISIBLE
        body.removeAllViews(); build()
        if (isShowing && !refresh) { scroll.scrollTo(0, 0); arrive(body, if (deeper) 28f else if (returning) -28f else 0f, 0f) }
        return this
    }
    fun onClosed(action: () -> Unit): StaySheet { closed = action; return this }
    /** Closes, then runs [action]. */
    fun finish(action: () -> Unit) { if (chosen) return; chosen = true; pending = action; hideKeyboard(); dismiss() }
    /** The owning screen went away: nothing chosen may run any more. */
    fun dispose() { pending = null; closed = null; dismissWithAnimation = false; dismiss() }
    fun hideKeyboard() {
        (base.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(scroll.windowToken, 0)
    }
    fun focus(field: StayField) {
        field.input.requestFocus()
        field.input.postDelayed({
            (base.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(field.input, InputMethodManager.SHOW_IMPLICIT)
        }, 220)
    }

    fun note(text: String): View = context.stayText(text, 14.5f, 400, palette.muted).apply {
        setLineSpacing(0f, 1.3f); setPadding(dp(8), 0, dp(8), dp(20))
    }.also { body.addView(it, LinearLayout.LayoutParams(-1, -2)) }

    fun field(label: String, value: String = "", secret: Boolean = false, multiline: Boolean = false): StayField =
        StayField(context, palette, label, value, secret, multiline).also { body.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }) }

    /** Full-width actions, the main one first. */
    fun buttons(vararg buttons: StayButton) = buttons.forEachIndexed { index, button ->
        body.addView(button, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(if (index == 0) 8 else 6) })
    }
    fun button(label: String, kind: StayButton.Kind = StayButton.Kind.PRIMARY, icon: String = "", action: () -> Unit) =
        StayButton(context, palette, label, kind, icon, action)

    fun option(option: StayOption): View {
        val tint = when { option.destructive -> palette.error; option.selected -> palette.accent; else -> palette.ink }
        val rest = if (option.selected) ColorUtils.blendARGB(palette.surface, palette.accent, if (palette.dark) .14f else .08f) else Color.TRANSPARENT
        val row = object : LinearLayout(context) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info); info.className = "android.widget.Button"; info.isSelected = option.selected
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56); setPadding(dp(16), dp(11), dp(16), dp(11))
            isFocusable = true; isEnabled = option.enabled; alpha = if (option.enabled) 1f else .45f
            background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.accent, 30)),
                GradientDrawable().apply { setColor(rest); cornerRadius = dp(16).toFloat() }, roundSurface(Color.WHITE, dp(16).toFloat()))
            contentDescription = listOf(option.label, option.detail).filter { it.isNotBlank() }.joinToString(". ")
        }
        option.swatch?.let { color ->
            row.addView(View(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color); setStroke(dp(1).coerceAtLeast(1), palette.hairline) }
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(16) })
        }
        if (option.icon.isNotEmpty()) row.addView(StayIconView(context, option.icon).apply { ink = tint; motion.enabled = palette.motion },
            LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(16) })
        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        copy.addView(context.stayText(option.label, 16f, if (option.selected) 700 else 500, if (option.destructive) palette.error else palette.ink).apply { maxLines = 2 })
        if (option.detail.isNotBlank()) copy.addView(context.stayText(option.detail, 13f, 400, palette.muted).apply { setPadding(0, dp(4), 0, 0) })
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        val mark = StayIconView(context, "check").apply { ink = palette.accent; interactive = false; visibility = if (option.selected) View.VISIBLE else View.INVISIBLE }
        row.addView(mark, LinearLayout.LayoutParams(dp(22), dp(22)).apply { leftMargin = dp(12) })
        row.setOnClickListener {
            row.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (option.stays) option.onSelect() else finish(option.onSelect)
        }
        body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        return row
    }

    companion object {
        /** Pick one of [options]. */
        fun choose(context: Context, palette: StayPalette, title: String, options: List<StayOption>, closeLabel: String = "Cerrar") =
            StaySheet(context, palette, closeLabel).apply { page(title) { options.forEach { option(it) } }; show() }

        /** A question with consequences. [onCancel] runs when it is closed any other way. */
        fun confirm(context: Context, palette: StayPalette, title: String, message: String, confirm: String, cancel: String = "Cancelar",
            destructive: Boolean = false, onCancel: () -> Unit = {}, onConfirm: () -> Unit) = StaySheet(context, palette, cancel).apply {
            var accepted = false
            page(title) {
                if (message.isNotBlank()) note(message)
                buttons(button(confirm, if (destructive) StayButton.Kind.DANGER else StayButton.Kind.PRIMARY) { accepted = true; finish(onConfirm) },
                    button(cancel, StayButton.Kind.PLAIN) { dismiss() })
            }
            onClosed { if (!accepted) onCancel() }
            show()
        }

        /** One line of text. [check] returns what is wrong with it, or an empty string. */
        fun prompt(context: Context, palette: StayPalette, title: String, label: String, value: String, save: String,
            closeLabel: String = "Cancelar", check: (String) -> String = { "" }, onSave: (String) -> Unit) = StaySheet(context, palette, closeLabel).apply {
            page(title) {
                val input = field(label, value)
                fun submit() {
                    val next = input.text.trim(); val wrong = check(next)
                    if (wrong.isEmpty()) finish { onSave(next) } else input.error = wrong
                }
                input.onDone(::submit)
                buttons(button(save) { submit() })
                focus(input)
            }
            show()
        }

        /** Where a song goes: one of [playlists] (id to name) or a new one, typed in the same sheet. */
        fun addToPlaylist(context: Context, palette: StayPalette, playlists: List<Pair<String, String>>, title: String, newLabel: String,
            nameLabel: String, create: String, closeLabel: String, onPick: (String) -> Unit, onCreate: (String) -> Unit) = StaySheet(context, palette, closeLabel).apply {
            fun list() { page(title) {
                option(StayOption(newLabel, icon = "add", stays = true) { page(newLabel, back = ::list) {
                    val input = field(nameLabel)
                    fun submit() { val name = input.text.trim(); if (name.isEmpty()) input.error = nameLabel else finish { onCreate(name) } }
                    input.onDone(::submit)
                    buttons(button(create) { submit() })
                    focus(input)
                } })
                playlists.forEach { (id, name) -> option(StayOption(name, icon = "playlist") { onPick(id) }) }
            } }
            list(); show()
        }
    }
}
