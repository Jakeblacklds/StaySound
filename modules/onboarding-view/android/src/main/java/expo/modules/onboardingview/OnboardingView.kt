package expo.modules.onboardingview

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bumptech.glide.Glide
import com.facebook.react.common.assets.ReactFontManager
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import expo.modules.playerchrome.DownloadStateButton
import expo.modules.playerchrome.StayButton
import expo.modules.playerchrome.StayCover
import expo.modules.playerchrome.StayField
import expo.modules.playerchrome.StayIconView
import expo.modules.playerchrome.StayPalette
import expo.modules.playerchrome.stayMotionEnabled
import androidx.core.widget.doAfterTextChanged
import org.json.JSONArray

/**
 * The first run, one step per screen. A step is laid out once when it is entered and then
 * updated in place, so typing never loses focus to a rebuild.
 */
class OnboardingView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    override val shouldUseAndroidLayout = true
    private val onAction by EventDispatcher()
    private val machine = OnboardingMachine()
    private val main = Handler(Looper.getMainLooper())
    private val root = LinearLayout(context).apply { orientation = VERTICAL }
    private var colors = emptyMap<String, String>()
    private var initialized = false
    private var pendingReplies = "[]"
    private var painted: OnboardingMachine.Step? = null
    private var top = 0
    private var bottom = 0
    private var ime = 0
    private var logoUri = ""
    private val repaint = Runnable { render(true) }

    // The parts of the current step that change without a rebuild.
    private var primary: StayButton? = null
    private var secondary: StayButton? = null
    private var status: TextView? = null
    private var action: StayButton? = null
    private var rows: LinearLayout? = null
    private var ring: DownloadStateButton? = null
    private var record: expo.modules.playerchrome.StaySleeveView? = null
    private var shownResults: Any? = null

    init {
        orientation = VERTICAL
        addView(root, LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            applyInsets(); insets
        }
    }

    // ── props ────────────────────────────────────────────────────────────────────────────
    fun initialize(value: String) {
        if (initialized) return
        initialized = true; machine.restore(value); machine.enter(); replies(pendingReplies); schedulePaint()
    }
    fun replies(value: String) {
        pendingReplies = value
        if (!initialized) return
        val replies = runCatching { JSONArray(value) }.getOrNull() ?: return
        for (i in 0 until replies.length()) machine.reply(replies.getJSONObject(i))
        render(); publish()
    }
    fun appearance(value: Map<String, String>) { if (colors != value) { colors = value; schedulePaint() } }
    fun logo(value: String) { if (logoUri != value) { logoUri = value; schedulePaint() } }
    fun topInset(value: Double) { top = dp(value.toInt()); applyInsets() }
    fun bottomInset(value: Double) { bottom = dp(value.toInt()); applyInsets() }

    private fun applyInsets() {
        // adjustResize can already shrink the RN host. Pad only the keyboard overlap that
        // remains, rather than subtracting the full IME height a second time.
        val visible = Rect()
        val location = IntArray(2)
        getWindowVisibleDisplayFrame(visible); getLocationOnScreen(location)
        val overlap = if (ime > 0 && height > 0) (location[1] + height - visible.bottom).coerceIn(0, ime) else 0
        root.setPadding(dp(24), top + dp(8), dp(24), maxOf(bottom, overlap) + dp(12))
    }
    private fun schedulePaint() { main.removeCallbacks(repaint); main.post(repaint) }
    private fun publish() {
        if (!isAttachedToWindow || !initialized) return
        val snapshot = machine.snapshot()
        onAction(mapOf("action" to "checkpoint", "id" to 0, "payload" to "{}", "snapshot" to snapshot))
        machine.drainEffects().forEach { effect ->
            onAction(mapOf("action" to effect.action, "id" to effect.id, "payload" to effect.payload.toString(), "snapshot" to snapshot))
        }
    }
    /** Runs a machine transition, then repaints and sends whatever it asked for. */
    private fun act(change: OnboardingMachine.() -> Unit) { machine.change(); render(); publish() }
    private fun hideKeyboard() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(windowToken, 0)
    }

    // ── style ────────────────────────────────────────────────────────────────────────────
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun color(key: String, fallback: Int) = runCatching {
        val raw = colors[key]
        if (raw.isNullOrBlank()) fallback else Color.parseColor(raw)
    }.getOrDefault(fallback)
    private val ground get() = color("background", if (expo.modules.playerchrome.staySystemIsDark(context)) Color.BLACK else Color.WHITE)
    private val isDark get() = expo.modules.playerchrome.stayIsDark(colors, ground)
    private val accent get() = expo.modules.playerchrome.stayReadableAccent(color("primary", if (isDark) 0xFFFFA31A.toInt() else Color.rgb(17, 17, 19)), ground, isDark)
    private val ink get() = color("onSurface", if (isDark) Color.WHITE else Color.rgb(11, 11, 12))
    private val muted get() = color("onSurfaceVariant", if (isDark) 0xFF9A9A9A.toInt() else Color.rgb(94, 94, 100))
    private val errorColor get() = color("error", if (isDark) 0xFFFF6B5E.toInt() else Color.rgb(198, 40, 40))
    private val motion get() = colors["motion"] != "off"
    private val palette get() = StayPalette(ground, ink, muted, accent, isDark, errorColor, motion)
    private fun face(weight: Int) = ReactFontManager.getInstance().getTypeface("StaySound", weight, false, context.assets)
    private fun text(value: String, size: Float, weight: Int = 500, tone: Int = ink) = TextView(context).apply {
        text = value; textSize = size; typeface = face(weight); setTextColor(tone); setLineSpacing(0f, 1.2f)
    }
    private fun pill(value: String, onClick: () -> Unit) = StayButton(context, palette, value) { onClick() }
    private fun link(value: String, onClick: () -> Unit) = StayButton(context, palette, value, StayButton.Kind.PLAIN) { onClick() }
    private fun StayButton.state(enabled: Boolean = true, working: Boolean = false) { busy = working; if (!working) isEnabled = enabled }
    private fun field(label: String, value: String, secret: Boolean = false, action: Int = EditorInfo.IME_ACTION_NEXT,
                      type: Int = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, onDone: (() -> Unit)? = null, changed: (String) -> Unit) =
        StayField(context, palette, label, value, secret).apply {
            if (!secret) input.inputType = InputType.TYPE_CLASS_TEXT or type
            input.imeOptions = action
            input.doAfterTextChanged { changed(it.toString()); update() }
            input.setOnEditorActionListener { _, id, _ -> if (id == action && onDone != null) { onDone(); true } else false }
        }
    private fun LinearLayout.add(view: View, top: Int = 0, height: Int = -2) =
        addView(view, LinearLayout.LayoutParams(-1, height).apply { topMargin = dp(top) })

    // ── layout ───────────────────────────────────────────────────────────────────────────
    private fun render(force: Boolean = false) {
        if (!initialized) return
        if (!force && painted == machine.step) { update(); return }
        // A new step arrives from the side it lives on; a repaint stays put.
        val side = painted?.let { machine.step.ordinal.compareTo(it.ordinal) } ?: 0
        painted = machine.step
        primary = null; secondary = null; status = null; action = null; rows = null; ring = null; shownResults = null
        hideKeyboard()
        root.removeAllViews()
        setBackgroundColor(ground)

        val bar = FrameLayout(context)
        if (machine.step != OnboardingMachine.Step.welcome) {
            val back = FrameLayout(context).apply {
                isClickable = true; isFocusable = true; contentDescription = "Volver al paso anterior"
                addView(StayIconView(context, "back").apply { ink = this@OnboardingView.ink },
                    FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                setOnClickListener { act { back() } }
            }
            back.background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(palette.fill) }
            back.foreground = expo.modules.playerchrome.stayRipple(accent, dp(24).toFloat(), isDark)
            bar.addView(back, FrameLayout.LayoutParams(dp(48), dp(48)))
            bar.addView(StepBar(context, machine.step.ordinal, if (side > 0) machine.step.ordinal - 1 else machine.step.ordinal, accent, palette.raised, motion).apply {
                contentDescription = "Paso ${machine.step.ordinal} de 4"
            }, FrameLayout.LayoutParams(dp(104), dp(6), Gravity.CENTER_VERTICAL or Gravity.END))
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(48)))

        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(20), 0, dp(24)) }
        root.addView(ScrollView(context).apply { isFillViewport = true; addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val footer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(footer, LinearLayout.LayoutParams(-1, -2))

        fun heading(value: String) = body.add(text(value, 32f, 700).apply {
            letterSpacing = -0.03f; setLineSpacing(0f, 1.05f); ViewCompat.setAccessibilityHeading(this, true)
        })
        fun paragraph(value: String, top: Int = 12) = body.add(text(value, 16f, 400, muted).apply { setLineSpacing(0f, 1.35f) }, top)

        fun logo() {
            val mark = ImageView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
            body.addView(mark, LinearLayout.LayoutParams(dp(84), dp(84)).apply { topMargin = dp(8); bottomMargin = dp(24) })
            if (logoUri.isNotEmpty()) Glide.with(context.applicationContext).load(logoUri).into(mark)
        }

        when (machine.step) {
            OnboardingMachine.Step.welcome -> {
                logo()
                heading("Tu música, sin nube")
                body.add(field("Tu nombre (opcional)", machine.name, action = EditorInfo.IME_ACTION_DONE, type = InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                    onDone = { hideKeyboard() }) { machine.name = it }, 28)
                paragraph("La música nueva llega de Soulseek, una red donde las personas comparten sus archivos. " +
                    "A veces una canción no aparece o una descarga falla.", 24)
                primary = pill("Empezar") { act { advance() } }
            }
            OnboardingMachine.Step.music -> {
                heading("La música que ya tienes")
                paragraph("StaySound solo lee los archivos de audio de tu teléfono.")
                status = text("", 16f, 600).also { body.add(it, 24) }
                action = pill("Permitir acceso a mi música") { act { requestPermission() } }.also { body.add(it, 24, dp(54)) }
                paragraph("Lo que descargues se guarda dentro de la app: si desinstalas StaySound, se borra con ella.", 24)
                primary = pill("Continuar") { act { advance() } }
            }
            OnboardingMachine.Step.account -> {
                heading("Tu cuenta de Soulseek")
                paragraph("Entra con la tuya o escribe un usuario y una contraseña nuevos: Soulseek la crea la primera vez que entras.")
                body.add(field("Usuario", machine.username) { machine.username = it }, 24)
                body.add(field("Contraseña", "", secret = true, action = EditorInfo.IME_ACTION_DONE,
                    onDone = { hideKeyboard(); act { if (canSave) saveAccount() } }) { machine.password = it }, 16)
                status = text("", 14f, 600).also { body.add(it, 14) }
                primary = pill("") { hideKeyboard(); act { if (connected && password.isEmpty()) advance() else saveAccount() } }
                secondary = link("Ahora no") { act { skip() } }
            }
            OnboardingMachine.Step.tryIt -> {
                heading("Prueba con una canción")
                body.add(field("Canción o artista", machine.query, action = EditorInfo.IME_ACTION_SEARCH,
                    onDone = { hideKeyboard(); act { search() } }) { machine.query = it }, 24)
                action = pill("Buscar") { hideKeyboard(); act { search() } }.also { body.add(it, 12, dp(54)) }
                status = text("", 14f, 600).also { body.add(it, 16) }
                rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }.also { body.add(it, 8) }
                primary = pill("Continuar") { act { advance() } }
                secondary = link("Ahora no") { act { skip() } }
            }
            OnboardingMachine.Step.ready -> {
                logo()
                heading(listOf("Todo listo", machine.name.trim()).filter { it.isNotEmpty() }.joinToString(", "))
                primary = pill("Entrar a StaySound") { act { finish() } }
            }
        }
        primary?.let { footer.add(it, 0, dp(54)) }
        secondary?.let { footer.add(it, 4, dp(48)) }
        applyInsets()
        update()
        if (side != 0 && motion && stayMotionEnabled() && isAttachedToWindow) {
            body.alpha = 0f; body.translationX = side * dp(36).toFloat()
            body.animate().alpha(1f).translationX(0f).setDuration(360L).setInterpolator(android.view.animation.PathInterpolator(.05f, .7f, .1f, 1f)).start()
            footer.alpha = 0f; footer.animate().alpha(1f).setDuration(260L).start()
        }
    }

    /** Everything that changes inside a step: labels, enabled states, results and progress. */
    private fun update() {
        val step = painted ?: return
        if (step == OnboardingMachine.Step.welcome || step == OnboardingMachine.Step.music) primary?.state()
        when (step) {
            OnboardingMachine.Step.music -> {
                status?.text = if (machine.granted) "Acceso permitido" else ""
                status?.setTextColor(accent); status?.visibility = if (machine.granted) View.VISIBLE else View.GONE
                action?.visibility = if (machine.granted) View.GONE else View.VISIBLE
            }
            OnboardingMachine.Step.account -> {
                val stored = machine.connected && machine.password.isEmpty()
                primary?.label = if (stored) "Continuar" else "Guardar y continuar"
                primary?.state(stored || machine.canSave, machine.saving)
                status?.text = when {
                    machine.accountError.isNotEmpty() -> machine.accountError
                    stored -> "Ya hay una cuenta guardada"
                    else -> ""
                }
                status?.setTextColor(if (machine.accountError.isNotEmpty()) errorColor else muted)
                secondary?.visibility = if (machine.connected) View.GONE else View.VISIBLE
            }
            OnboardingMachine.Step.tryIt -> updateTrial()
            OnboardingMachine.Step.ready -> primary?.state(working = machine.finishing)
            OnboardingMachine.Step.welcome -> {}
        }
    }

    private fun updateTrial() {
        val running = machine.transfer == OnboardingMachine.Transfer.running
        val done = machine.transfer == OnboardingMachine.Transfer.done
        action?.state(machine.canSearch, machine.searching)
        status?.text = when {
            done -> "Ya está en tu biblioteca"
            machine.transfer == OnboardingMachine.Transfer.failed ->
                "No se pudo descargar: ${machine.transferError.ifEmpty { "la otra persona no respondió" }}. Prueba con otro resultado."
            machine.searchError.isNotEmpty() -> machine.searchError
            machine.searched && machine.results.isEmpty() -> "Sin resultados"
            else -> ""
        }
        status?.setTextColor(when {
            done -> accent
            machine.transfer == OnboardingMachine.Transfer.failed || machine.searchError.isNotEmpty() -> errorColor
            else -> muted
        })
        status?.visibility = if (status?.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        ring?.bind(machine.transferId, ringStatus(), machine.progress)
        record?.download(machine.transferId, ringStatus(), machine.progress)
        primary?.state(!running)
        secondary?.visibility = if (done || running) View.GONE else View.VISIBLE

        val container = rows ?: return
        val key = Triple(machine.results, machine.transferId, machine.transfer)
        if (shownResults == key) return
        shownResults = key
        container.removeAllViews(); ring = null; record = null
        machine.results.take(6).forEach { found ->
            val chosen = found.id == machine.transferId && machine.transfer != OnboardingMachine.Transfer.idle
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64)
                isClickable = !running; isFocusable = !running; alpha = if (running && !chosen) 0.4f else 1f
                foreground = expo.modules.playerchrome.stayRipple(accent, dp(12).toFloat(), isDark)
                contentDescription = "Descargar ${found.title}, ${found.artist}"
                setOnClickListener { act { download(found) } }
            }
            val cover = expo.modules.playerchrome.StaySleeveView(context).apply {
                ink = this@OnboardingView.ink; accent = this@OnboardingView.accent
                bind(found.id, "", "", StayCover.seed(found.title, found.artist))
                download(found.id, if (chosen) ringStatus() else "idle", if (chosen) machine.progress else 0)
            }
            if (chosen) record = cover
            row.addView(cover, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(14) })
            val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            copy.addView(text(found.title, 16f, 600, if (chosen) accent else ink).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            copy.addView(text(listOf(found.artist, found.detail).filter { it.isNotBlank() }.joinToString(" · "), 13f, 400, muted)
                .apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(DownloadStateButton(context).apply {
                isClickable = false; isFocusable = false; quiet = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                this.accent = if (chosen) this@OnboardingView.accent else muted; errorInk = errorColor
                bind(found.id, if (chosen) ringStatus() else "idle", if (chosen) machine.progress else 0)
                if (chosen) ring = this
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            container.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun ringStatus() = when (machine.transfer) {
        OnboardingMachine.Transfer.running -> "downloading"; OnboardingMachine.Transfer.done -> "done"
        OnboardingMachine.Transfer.failed -> "error"; else -> "idle"
    }

    /** Four slanted cuts, the logo's own angle; the one just reached fills as the step arrives. */
    private class StepBar(context: Context, private val step: Int, from: Int, private val tint: Int, private val rest: Int, motion: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private var fill = if (motion && stayMotionEnabled()) from.toFloat() else step.toFloat()
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (fill != step.toFloat()) ValueAnimator.ofFloat(fill, step.toFloat()).apply {
                duration = 420L; startDelay = 120L; addUpdateListener { fill = it.animatedValue as Float; invalidate() }
            }.start()
        }
        override fun onDraw(canvas: Canvas) {
            val gap = 4f * resources.displayMetrics.density; val slant = height * .84f
            val cell = (width - slant - gap * 3) / 4f
            for (i in 0 until 4) {
                val x = i * (cell + gap)
                path.rewind(); path.moveTo(x + slant, 0f); path.lineTo(x + slant + cell, 0f); path.lineTo(x + cell, height.toFloat()); path.lineTo(x, height.toFloat()); path.close()
                paint.color = ColorUtils.blendARGB(rest, tint, (fill - i).coerceIn(0f, 1f)); canvas.drawPath(path, paint)
            }
        }
    }
}
