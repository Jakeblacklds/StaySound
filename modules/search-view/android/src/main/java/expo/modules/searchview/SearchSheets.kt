package expo.modules.searchview

import android.content.Context
import android.text.InputType
import expo.modules.playerchrome.StayButton
import expo.modules.playerchrome.StayField
import expo.modules.playerchrome.StayOption
import expo.modules.playerchrome.StaySheet
import org.json.JSONObject

/** Download settings: one sheet whose pages (quality, servers, Soulseek) slide in place. */
internal class SearchSheets(private val context: Context, private val style: SearchStyle,
    private val emit: (String, String, String) -> Unit) {
    var credentials = emptyMap<String, String>()
    private var settings = JSONObject()
    private var sheet: StaySheet? = null
    private var kind = ""
    /** The sheet was opened from Settings, so its pages lead back there. */
    private var nested = false
    private var legacy = false
    private var save: StayButton? = null
    private var fields = emptyList<StayField>()

    fun setSettings(value: JSONObject) {
        val saved = value.optInt("authRevision") > settings.optInt("authRevision")
        settings = value
        when (kind) {
            "auth" -> if (saved) dismiss() else updateSaving()
            "mirrors" -> mirrors()
        }
    }
    fun dismiss() { sheet?.dismiss() }
    fun dispose() { sheet?.dispose(); closed() }
    fun show(next: String) {
        if (kind == next && sheet?.isShowing == true) return
        sheet?.dispose(); closed()
        nested = next == "settings"
        sheet = StaySheet(context, style.palette("surface")).apply { onClosed { closed() } }
        open(next)
        sheet?.show()
    }
    private fun closed() {
        if (kind == "mirrors") emit("mirrorsVisible", "", "false")
        kind = ""; sheet = null; save = null; fields = emptyList()
    }
    private fun open(next: String) {
        if (kind == "mirrors" && next != "mirrors") emit("mirrorsVisible", "", "false")
        val arriving = kind != next
        kind = next
        when (next) {
            "quality" -> quality()
            "mirrors" -> { if (arriving) emit("mirrorsVisible", "", "true"); mirrors() }
            "auth" -> auth()
            else -> home()
        }
    }
    private fun back(): (() -> Unit)? = if (nested) ({ open("settings") }) else null

    private val qualities = listOf(
        Triple("HI_RES_LOSSLESS", "Hi-Res", "FLAC · 24 bits"), Triple("LOSSLESS", "Lossless", "FLAC · 16 bits"),
        Triple("MP3", "MP3", "320 kbps"), Triple("LOW", "Básica", "AAC · 96 kbps"),
    )
    private fun home() {
        val quality = qualities.firstOrNull { it.first == settings.optString("quality") }?.second.orEmpty()
        val mirror = settings.optString("mirror")
        val server = if (mirror == "auto") "Automático" else servers().firstOrNull { it.optString("id") == mirror }?.optString("title").orEmpty()
        sheet?.page("Descargas") {
            option(StayOption("Calidad", quality, icon = "disc", stays = true) { open("quality") })
            option(StayOption("Servidor", server, icon = "layers", stays = true) { open("mirrors") })
            option(StayOption("Soulseek", credentials["username"].orEmpty().ifBlank { "Sin cuenta" }, icon = "download", stays = true) { open("auth") })
        }
    }
    private fun quality() {
        sheet?.page("Calidad", back()) {
            qualities.forEach { (id, name, detail) ->
                option(StayOption(name, detail, selected = settings.optString("quality") == id) { emit("quality", "", id) })
            }
        }
    }
    private fun servers() = settings.optJSONArray("mirrors")?.let { list -> (0 until list.length()).mapNotNull { list.optJSONObject(it) } }.orEmpty()
    private fun mirrors() {
        sheet?.page("Servidor", back()) {
            val current = settings.optString("mirror")
            option(StayOption("Automático", selected = current == "auto") { emit("mirror", "", "auto") })
            fun list(old: Boolean) = servers().filter { it.optBoolean("legacy") == old }.forEach { item ->
                val id = item.optString("id")
                option(StayOption(item.optString("title"), item.optString("description"), selected = current == id,
                    enabled = item.optBoolean("enabled", true)) { emit("mirror", "", id) })
            }
            list(false)
            if (servers().any { it.optBoolean("legacy") }) {
                if (legacy) list(true)
                else option(StayOption("Otros servidores", icon = "more", stays = true) { legacy = true; mirrors() })
            }
        }
    }
    private fun auth() {
        sheet?.page("Soulseek", back()) {
            note("Si no tienes cuenta, elige un usuario y una contraseña: se crea al entrar.")
            val user = field("Usuario", credentials["username"].orEmpty())
            user.input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            val secret = field("Contraseña", credentials["password"].orEmpty(), secret = true)
            fields = listOf(user, secret)
            fun submit() {
                if (save?.busy == true) return
                val name = user.text.trim(); val key = secret.text.trim()
                user.error = if (name.isEmpty()) "Escribe tu usuario" else ""
                secret.error = if (key.isEmpty()) "Escribe tu contraseña" else ""
                if (name.isEmpty() || key.isEmpty()) return
                save?.busy = true
                hideKeyboard()
                emit("saveCredentials", name, key)
            }
            secret.onDone(::submit)
            save = button("Guardar") { submit() }.also { buttons(it) }
            updateSaving()
            if (user.text.isBlank()) focus(user)
        }
    }
    private fun updateSaving() {
        val saving = settings.optBoolean("saving")
        save?.busy = saving
        fields.forEach { it.isEnabled = !saving }
    }
}
