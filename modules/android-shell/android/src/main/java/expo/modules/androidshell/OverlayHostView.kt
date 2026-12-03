package expo.modules.androidshell

import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.view.ContextThemeWrapper
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import org.json.JSONObject

class OverlayHostView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val policy = OverlayPolicy()
    private val ui = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
    private val style = ShellStyle(ui)
    private val frame = FrameLayout(ui)
    private var snapshot = JSONObject()
    private var dialog: Dialog? = null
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
        soulseek?.dialog?.setOnDismissListener(null)
        soulseek?.dialog?.dismiss(); soulseek = null; soulseekKey = ""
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
            val sheet = SoulseekConnectSheet(context, style, snapshot.optInt("bottomInset")) { action, user, secret ->
                sendSoulseek(id, action, user, secret)
            }
            sheet.dialog.setOnDismissListener { if (soulseek === sheet) { soulseek = null; soulseekKey = ""; sendSoulseek(id, "dismiss") } }
            soulseek = sheet
            sheet.dialog.show()
        }
        soulseek?.update(SoulseekPromptState(id, data.optString("busy"), data.optString("error")))
    }
    private fun send(action: ShellAction?) {
        action ?: return
        onAction(mapOf("kind" to action.kind, "id" to action.id, "action" to action.action, "index" to action.index))
    }
    private fun disposeDialog() {
        dialog?.setOnCancelListener(null)
        dialog?.dismiss(); dialog = null; dialogKey = ""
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
                dialog?.setOnCancelListener { send(policy.back(item)) }
                dialog?.show()
                (dialog as? androidx.appcompat.app.AlertDialog)?.let { alert ->
                    alert.getButton(-1)?.setTextColor(if (data.optBoolean("isDestructive")) style.error else style.primary)
                    alert.getButton(-2)?.setTextColor(style.primary)
                }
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
        val width = resources.displayMetrics.widthPixels
        frame.addView(card, FrameLayout.LayoutParams(
            if (width > style.dp(600)) style.dp(560) else -1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            bottomMargin = style.dp(snapshot.optInt("bottomInset") + 100)
            leftMargin = style.dp(16 + snapshot.optInt("leftInset"))
            rightMargin = style.dp(16 + snapshot.optInt("rightInset"))
        })
        toast = card; card.show()
    }
    private fun confirmation(item: Overlay, data: JSONObject): Dialog {
        val themed = expo.modules.playerchrome.stayThemeContext(context, style.dark)
        return MaterialAlertDialogBuilder(themed)
            .setBackground(android.graphics.drawable.GradientDrawable().apply {
                setColor(style.surface); cornerRadius = style.dp(28).toFloat()
            })
            .setTitle(data.optString("title"))
            .setMessage(data.optString("message"))
            .setNegativeButton(data.optString("cancelLabel", "Cancelar")) { _, _ -> send(policy.action(item, "dismiss")) }
            .setPositiveButton(data.optString("confirmLabel", "Confirmar")) { _, _ -> send(policy.action(item, "confirm")) }
            .create().apply {
                setOnShowListener {
                    findViewById<TextView>(android.R.id.message)?.setTextColor(style.secondary)
                    findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(style.text)
                }
            }
    }

    private fun sheet(item: Overlay, data: JSONObject): Dialog {
        val themed = expo.modules.playerchrome.stayThemeContext(context, style.dark)
        val result = BottomSheetDialog(themed)
        val content = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(style.dp(20), style.dp(10), style.dp(20), style.dp(24 + snapshot.optInt("bottomInset")))
        }
        val handle = FrameLayout(themed).apply {
            addView(android.view.View(themed).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(style.text, if (style.dark) 64 else 48))
                    cornerRadius = style.dp(2).toFloat()
                }
            }, FrameLayout.LayoutParams(style.dp(34), style.dp(4), Gravity.CENTER))
        }
        content.addView(handle, LinearLayout.LayoutParams(-1, style.dp(20)))
        val header = LinearLayout(themed).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, style.dp(8), 0, style.dp(12)) }
        val artwork = data.optString("artwork")
        if (artwork.isNotEmpty()) {
            val image = ImageView(themed).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(style.text, 16))
                    cornerRadius = style.dp(12).toFloat()
                }
            }
            header.addView(image, LinearLayout.LayoutParams(style.dp(56), style.dp(56)).apply { marginEnd = style.dp(12) })
            Glide.with(image).load(artwork).into(image)
        }
        val meta = LinearLayout(themed).apply { orientation = LinearLayout.VERTICAL }
        meta.addView(style.text(data.optString("title"), 20f))
        data.optString("subtitle").takeIf { it.isNotEmpty() }?.let { meta.addView(style.text(it, 14f).apply { setTextColor(style.secondary) }) }
        header.addView(meta, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(header)
        val actions = data.optJSONArray("actions")
        for (i in 0 until (actions?.length() ?: 0)) {
            val action = actions!!.getJSONObject(i)
            content.addView(style.button(action.optString("label"), action.optBoolean("destructive"), themed) {
                send(policy.action(item, "select", i)); result.dismiss()
            }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(-1, -2))
        }
        content.addView(style.button("Cerrar", ctx = themed) { send(policy.action(item, "dismiss")); result.dismiss() })
        val scroll = ScrollView(themed).apply { addView(content) }
        result.setContentView(scroll)
        result.setOnShowListener {
            expo.modules.playerchrome.stayStyleBottomSheet(result, style.surface, style.dark, style.dp(24).toFloat())
            result.behavior.maxWidth = style.dp(640)
            result.behavior.maxHeight = (resources.displayMetrics.heightPixels * .85f).toInt()
            result.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        return result
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) render() else { disposeDialog(); disposeSnack(); disposeSoulseek() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); render() }
    override fun onDetachedFromWindow() { disposeDialog(); disposeSnack(); disposeSoulseek(); super.onDetachedFromWindow() }
}
