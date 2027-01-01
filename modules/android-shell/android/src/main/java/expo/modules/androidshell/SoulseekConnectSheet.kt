package expo.modules.androidshell

import android.content.Context
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import expo.modules.playerchrome.StayButton
import expo.modules.playerchrome.StayField
import expo.modules.playerchrome.StayPalette
import expo.modules.playerchrome.StaySheet
import expo.modules.playerchrome.stayReveal
import expo.modules.playerchrome.stayText
import java.security.SecureRandom

/** What JS asks the sheet to show; `busy` is "create", "signin" or "" while a login is being checked. */
internal data class SoulseekPromptState(val id: String, val busy: String, val error: String)

/**
 * Shown the moment someone without an account taps download. One tap invents an account (Soulseek creates it on
 * first login); "Ya tengo cuenta" is the next page. JS updates it in place, so typed text survives errors.
 */
internal class SoulseekConnectSheet(
    context: Context,
    palette: StayPalette,
    onDismiss: () -> Unit,
    private val onAction: (action: String, username: String, password: String) -> Unit,
) : StaySheet(context, palette, "Ahora no") {
    private var state = SoulseekPromptState("", "", "")
    private var username = ""
    private var password = ""
    private var main: StayButton? = null
    private var other: StayButton? = null
    private var fields = emptyList<StayField>()
    private var problem: android.widget.TextView? = null

    init { onClosed(onDismiss); start() }

    // A login being checked can't be abandoned halfway: the answer decides whether the download starts.
    override fun cancel() { if (state.busy.isEmpty()) super.cancel() }

    fun update(next: SoulseekPromptState) {
        state = next
        val busy = next.busy.isNotEmpty()
        setCancelable(!busy)
        main?.busy = busy; other?.isEnabled = !busy
        fields.forEach { it.isEnabled = !busy }
        problem?.let { if (next.error.isNotEmpty()) it.text = next.error; stayReveal(it, next.error.isNotEmpty(), palette.motion) }
    }

    private fun problemLine() {
        problem = context.stayText("", 14f, 500, palette.error).apply {
            setPadding(dp(8), dp(4), dp(8), dp(12)); setLineSpacing(0f, 1.25f); visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also { body.addView(it) }
    }

    private fun start() {
        page("Conecta Soulseek para descargar") {
            fields = emptyList()
            note("Las canciones llegan de otras personas en Soulseek. Hace falta una cuenta gratis; StaySound puede crearla por ti.")
            problemLine()
            val create = button("Crear cuenta y descargar") { inventAccount().let { (user, secret) -> onAction("create", user, secret) } }
            val sign = button("Ya tengo cuenta", StayButton.Kind.PLAIN) { state = state.copy(error = ""); signIn() }
            main = create; other = sign
            buttons(create, sign)
        }
        update(state)
    }

    private fun signIn() {
        page("Entrar a Soulseek", back = { if (state.busy.isEmpty()) { hideKeyboard(); state = state.copy(error = ""); start() } }) {
            val user = field("Usuario", username); val secret = field("Contraseña", password, secret = true)
            user.input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            user.input.imeOptions = EditorInfo.IME_ACTION_NEXT
            fields = listOf(user, secret)
            problemLine()
            fun submit() {
                username = user.text.trim(); password = secret.text.trim()
                if (username.isEmpty()) { user.error = "Escribe tu usuario"; focus(user); return }
                if (password.isEmpty()) { secret.error = "Escribe tu contraseña"; focus(secret); return }
                hideKeyboard(); onAction("signin", username, password)
            }
            secret.onDone(::submit)
            val enter = button("Entrar y descargar") { submit() }
            main = enter; other = null
            buttons(enter)
            focus(user)
        }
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
