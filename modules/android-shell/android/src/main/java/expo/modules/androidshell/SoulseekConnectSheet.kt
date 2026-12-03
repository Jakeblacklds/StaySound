package expo.modules.androidshell

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.facebook.react.views.text.ReactFontManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.security.SecureRandom

/** What JS asks the sheet to show; `busy` is "create", "signin" or "" while a login is being checked. */
internal data class SoulseekPromptState(val id: String, val busy: String, val error: String)

/**
 * "Para descargar, conecta Soulseek": shown the moment someone without an account taps download.
 * One tap invents an account (Soulseek creates it on first login); "Ya tengo cuenta" opens the fields.
 * The sheet stays up while JS checks the login and is updated in place, so typed text survives errors.
 */
internal class SoulseekConnectSheet(
    private val context: Context,
    private val style: ShellStyle,
    private val bottomInset: Int,
    private val onAction: (action: String, username: String, password: String) -> Unit,
) {
    private val themed = expo.modules.playerchrome.stayThemeContext(context, style.dark)
    val dialog = BottomSheetDialog(themed)
    private lateinit var create: MaterialButton
    private lateinit var haveAccount: MaterialButton
    private lateinit var notNow: MaterialButton
    private lateinit var manual: LinearLayout
    private lateinit var signIn: MaterialButton
    private lateinit var errorText: TextView
    private lateinit var username: TextInputEditText
    private lateinit var password: TextInputEditText
    private var state = SoulseekPromptState("", "", "")

    init { build() }

    fun update(next: SoulseekPromptState) {
        state = next
        val busy = next.busy.isNotEmpty()
        create.isEnabled = !busy
        create.text = if (next.busy == "create") "Creando tu cuenta…" else "Crear cuenta y descargar"
        signIn.isEnabled = !busy
        signIn.text = if (next.busy == "signin") "Comprobando…" else "Entrar y descargar"
        haveAccount.isEnabled = !busy
        notNow.isEnabled = !busy
        // A login being checked can't be abandoned halfway: the answer decides whether the download starts.
        dialog.setCancelable(!busy)
        username.isEnabled = !busy
        password.isEnabled = !busy
        errorText.text = next.error
        errorText.visibility = if (next.error.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun font(weight: Int): Typeface? =
        runCatching { ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets) }.getOrNull()

    private fun text(value: String, size: Float, weight: Int = 500, color: Int = style.text) = TextView(themed).apply {
        text = value; textSize = size; setTextColor(color); font(weight)?.let { typeface = it }
    }

    private fun filled(label: String, action: () -> Unit) = MaterialButton(themed).apply {
        text = label; isAllCaps = false; minimumHeight = style.dp(52); textSize = 16f
        font(700)?.let { typeface = it }
        val fill = style.primary
        backgroundTintList = ColorStateList.valueOf(fill)
        setTextColor(expo.modules.playerchrome.stayContrastInk(fill))
        cornerRadius = style.dp(26)
        setOnClickListener { action() }
    }

    private fun quiet(label: String, action: () -> Unit) = style.button(label, ctx = themed, action = action).apply {
        textSize = 15f; font(600)?.let { typeface = it }
    }

    private fun input(label: String, secret: Boolean): Pair<TextInputLayout, TextInputEditText> {
        val accent = style.primary
        val muted = style.secondary
        val outline = ColorUtils.setAlphaComponent(style.text, if (style.dark) 90 else 70)
        val field = TextInputLayout(themed).apply {
            hint = label; boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            defaultHintTextColor = ColorStateList.valueOf(muted)
            hintTextColor = ColorStateList.valueOf(accent)
            setBoxStrokeColorStateList(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(accent, outline)))
            if (secret) {
                endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
                setEndIconTintList(ColorStateList.valueOf(muted))
            }
        }
        val edit = TextInputEditText(field.context).apply {
            setSingleLine(true); textSize = 16f; minimumHeight = style.dp(56)
            setTextColor(style.text)
            inputType = InputType.TYPE_CLASS_TEXT or
                if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = if (secret) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
        }
        field.addView(edit, LinearLayout.LayoutParams(-1, -2))
        return field to edit
    }

    private fun hideKeyboard(view: View) {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun build() {
        val content = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(style.dp(24), style.dp(10), style.dp(24), style.dp(20 + bottomInset))
        }
        content.addView(FrameLayout(themed).apply {
            addView(View(themed).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(ColorUtils.setAlphaComponent(style.text, if (style.dark) 64 else 48))
                    cornerRadius = style.dp(2).toFloat()
                }
            }, FrameLayout.LayoutParams(style.dp(34), style.dp(4), Gravity.CENTER))
        }, LinearLayout.LayoutParams(-1, style.dp(20)))

        content.addView(text("Para descargar, conecta Soulseek", 22f, 700).apply {
            setPadding(0, style.dp(10), 0, style.dp(8))
        })
        content.addView(text(
            "Las canciones llegan de otras personas en Soulseek. Hace falta una cuenta gratis; StaySound puede crearla por ti.",
            15f, 400, style.secondary,
        ).apply { setLineSpacing(0f, 1.15f); setPadding(0, 0, 0, style.dp(20)) })

        create = filled("Crear cuenta y descargar") {
            val (user, secret) = inventAccount()
            onAction("create", user, secret)
        }
        content.addView(create, LinearLayout.LayoutParams(-1, -2))

        errorText = text("", 14f, 500, style.error).apply {
            visibility = View.GONE; setPadding(0, style.dp(12), 0, 0)
        }
        content.addView(errorText, LinearLayout.LayoutParams(-1, -2))

        manual = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            setPadding(0, style.dp(20), 0, 0)
        }
        val (userField, userEdit) = input("Usuario", false)
        val (passField, passEdit) = input("Contraseña", true)
        username = userEdit; password = passEdit
        manual.addView(userField, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = style.dp(12) })
        manual.addView(passField, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = style.dp(14) })
        signIn = filled("Entrar y descargar") {
            val user = username.text?.toString()?.trim().orEmpty()
            val secret = password.text?.toString()?.trim().orEmpty()
            if (user.isEmpty()) { username.error = "Escribe tu usuario"; username.requestFocus(); return@filled }
            if (secret.isEmpty()) { password.error = "Escribe tu contraseña"; password.requestFocus(); return@filled }
            hideKeyboard(signIn)
            onAction("signin", user, secret)
        }
        password.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { signIn.performClick(); true } else false }
        manual.addView(signIn, LinearLayout.LayoutParams(-1, -2))
        content.addView(manual, LinearLayout.LayoutParams(-1, -2))

        val footer = LinearLayout(themed).apply { orientation = LinearLayout.VERTICAL; setPadding(0, style.dp(8), 0, 0) }
        haveAccount = quiet("Ya tengo cuenta") {
            manual.visibility = View.VISIBLE
            haveAccount.visibility = View.GONE
            // The fields replace the one-tap path, so the filled buttons never compete.
            create.visibility = View.GONE
            username.requestFocus()
        }
        footer.addView(haveAccount, LinearLayout.LayoutParams(-1, -2))
        notNow = quiet("Ahora no") { hideKeyboard(content); dialog.dismiss() }
        footer.addView(notNow, LinearLayout.LayoutParams(-1, -2))
        content.addView(footer, LinearLayout.LayoutParams(-1, -2))

        dialog.setContentView(ScrollView(themed).apply { addView(content) })
        dialog.setOnShowListener {
            expo.modules.playerchrome.stayStyleBottomSheet(dialog, style.surface, style.dark, style.dp(24).toFloat())
            dialog.behavior.maxWidth = style.dp(640)
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            dialog.behavior.skipCollapsed = true
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        update(state)
    }

    companion object {
        private val random = SecureRandom()
        private const val LOWER = "abcdefghijkmnpqrstuvwxyz23456789"
        private const val ALL = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        private fun pick(alphabet: String, count: Int) = buildString { repeat(count) { append(alphabet[random.nextInt(alphabet.length)]) } }

        /** A name nobody has yet and a password nobody can guess; Soulseek registers it on first login. */
        fun inventAccount(): Pair<String, String> = "staysound-${pick(LOWER, 8)}" to pick(ALL, 20)
    }
}
