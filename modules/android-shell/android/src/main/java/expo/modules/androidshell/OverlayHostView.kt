package expo.modules.androidshell

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.view.ContextThemeWrapper
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.playerchrome.StayOption
import expo.modules.playerchrome.StaySheet
import org.json.JSONObject

class OverlayHostView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val policy = OverlayPolicy()
    private val ui = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val style = ShellStyle(ui)
    private val frame = FrameLayout(ui)
    private var snapshot = JSONObject()
    private var dialog: StaySheet? = null
    private var dialogKey = ""
    private var toast: ShellToast? = null
    private var snackKey = ""
    private var soulseek: SoulseekConnectSheet? = null
    private var soulseekKey = ""

    init { addView(frame, LayoutParams(-1, -1)) }
    fun setSnapshot(raw: String) {
        snapshot = JSONObject(raw)
        style.colors = snapshot.optJSONObject("colors") ?: JSONObject()
        style.darkOverride = if (snapshot.has("dark")) snapshot.optBoolean("dark") else null
        fun overlay(key: String, kind: String): Overlay? = snapshot.optJSONObject(key)?.let {
            Overlay(kind, it.getString("id"), it.optJSONArray("actions")?.length() ?: 0)
        }
        val queue = snapshot.optJSONArray("notifications")
        policy.update(overlay("confirmation", "confirmation"), overlay("sheet", "sheet"),
            (0 until (queue?.length() ?: 0)).map { Overlay("notification", queue!!.getJSONObject(it).getString("id")) })
        render()
    }
    private fun sendSoulseek(id: String, action: String, username: String = "", password: String = "") {
        onAction(mapOf("kind" to "soulseek", "id" to id, "action" to action, "value" to
            org.json.JSONObject().put("username", username).put("password", password).toString()))
    }
    private fun disposeSoulseek() {
        soulseek?.dispose(); soulseek = null; soulseekKey = ""
    }
    /** The account sheet lives beside the queue of dialogs: JS updates it in place while a login is checked. */
    private fun renderSoulseek() {
        val data = snapshot.optJSONObject("soulseek")
        if (data == null) { disposeSoulseek(); return }
        val id = data.optString("id")
        val key = "$id:${style.dark}:${style.colors}"
        if (key != soulseekKey) {
            disposeSoulseek()
            soulseekKey = key
            lateinit var sheet: SoulseekConnectSheet
            sheet = SoulseekConnectSheet(context, style.palette(), { if (soulseek === sheet) { soulseek = null; soulseekKey = ""; sendSoulseek(id, "dismiss") } }) { action, user, secret ->
                sendSoulseek(id, action, user, secret)
            }
            soulseek = sheet
            sheet.show()
        }
        soulseek?.update(SoulseekPromptState(id, data.optString("busy"), data.optString("error")))
    }
    private fun send(action: ShellAction?) {
        action ?: return
        onAction(mapOf("kind" to action.kind, "id" to action.id, "action" to action.action, "index" to action.index))
    }
    private fun disposeDialog() {
        dialog?.dispose(); dialog = null; dialogKey = ""
    }
    private fun disposeSnack() {
        // Invalidate the callback before programmatic replacement/pause/unmount.
        snackKey = ""; toast?.dispose(); toast = null
    }
    private fun render() {
        if (!isAttachedToWindow || windowVisibility != VISIBLE) return
        renderSoulseek()
        val item = policy.dialog()
        val data = snapshot.optJSONObject(if (item?.kind == "confirmation") "confirmation" else "sheet")
        val key = if (item == null) "" else "${item.kind}:${item.id}:${data}:${style.colors}"
        if (key != dialogKey) {
            disposeDialog()
            if (item != null && data != null && !policy.pending(item)) {
                disposeSnack()
                dialogKey = key
                dialog = if (item.kind == "confirmation") confirmation(item, data) else sheet(item, data)
            }
        }
        val notice = policy.notification()
        val queue = snapshot.optJSONArray("notifications")
        if (notice == null || policy.pending(notice)) { disposeSnack(); return }
        val nextSnackKey = "${notice.id}:${style.dark}:${style.colors}"
        if (snackKey == nextSnackKey) return
        disposeSnack()
        val notification = queue?.optJSONObject(0) ?: return
        snackKey = nextSnackKey
        val card = ShellToast(ui, style, notification.optString("message"), notification.optString("type")) {
            if (snackKey == nextSnackKey) send(policy.action(notice, "dismiss"))
        }
        // This view's own width: in split screen the window is narrower than the display.
        val width = if (width > 0) width else resources.displayMetrics.widthPixels
        frame.addView(card, FrameLayout.LayoutParams(
            if (width > style.dp(600)) style.dp(560) else -1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            bottomMargin = style.dp(snapshot.optInt("bottomInset") + 100)
            leftMargin = style.dp(16 + snapshot.optInt("leftInset"))
            rightMargin = style.dp(16 + snapshot.optInt("rightInset"))
        })
        toast = card; card.show()
    }
    private fun confirmation(item: Overlay, data: JSONObject) = StaySheet.confirm(context, style.palette(), data.optString("title"), data.optString("message"),
        data.optString("confirmLabel", "Confirmar"), data.optString("cancelLabel", "Cancelar"), data.optBoolean("isDestructive"),
        onCancel = { send(policy.back(item)) }) { send(policy.action(item, "confirm")) }

    private fun sheet(item: Overlay, data: JSONObject): StaySheet {
        var chosen = false
        return StaySheet(context, style.palette()).apply {
            page(data.optString("title")) {
                data.optString("subtitle").takeIf { it.isNotEmpty() }?.let { note(it) }
                val actions = data.optJSONArray("actions")
                for (i in 0 until (actions?.length() ?: 0)) {
                    val action = actions!!.getJSONObject(i)
                    option(StayOption(action.optString("label"), icon = action.optString("icon"), destructive = action.optBoolean("destructive")) {
                        chosen = true; send(policy.action(item, "select", i))
                    })
                }
            }
            onClosed { if (!chosen) send(policy.back(item)) }
            show()
        }
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) render() else { disposeDialog(); disposeSnack(); disposeSoulseek() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); render() }
    override fun onDetachedFromWindow() { disposeDialog(); disposeSnack(); disposeSoulseek(); super.onDetachedFromWindow() }
}
