package expo.modules.nearbyshare

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import com.bumptech.glide.Glide

/**
 * The one sheet both sides use: a disc for the other person, a line saying what is happening and
 * at most two buttons. Senders also get the row of nearby StaySounds to pick from.
 */
internal class ShareSheet(
    activity: Activity,
    accent: Int,
    private val dark: Boolean = true,
    private val surfaceColor: Int? = null,
    private val onDismiss: () -> Unit,
) : Dialog(activity) {
    data class Peer(val id: String, val name: String)
    private data class Action(val label: String, val primary: Boolean, val run: () -> Unit)

    val accent = readableAccent(accent, dark)
    private val sheetSurface = surfaceColor ?: if (dark) 0xf2141418.toInt() else 0xfcfcfdfe.toInt()
    private val ink = if (dark) 0xfff4f2f6.toInt() else 0xff0b0b0c.toInt()
    private val secondaryInk = if (dark) alphaColor(ink, 0.64f) else 0xff5e5e64.toInt()
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    private val track = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
    private val artwork = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true }
    private val trackTitle = context.shareText(15f, 700, ink)
    private val trackArtist = context.shareText(12f, 500, secondaryInk)
    private val disc = DiscView(context).apply { this.accent = this@ShareSheet.accent }
    private val kicker = context.shareText(12f, 600, secondaryInk).apply { gravity = Gravity.CENTER }
    private val headline = context.shareText(22f, 800, ink).apply { gravity = Gravity.CENTER; maxLines = 2; setSingleLine(false) }
    private val detail = context.shareText(13f, 500, secondaryInk).apply { gravity = Gravity.CENTER; maxLines = 3; setSingleLine(false) }
    private val peerRow = LinearLayout(context).apply { gravity = Gravity.CENTER_HORIZONTAL }
    private val peerScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; visibility = View.GONE }
    private val buttons = LinearLayout(context).apply { gravity = Gravity.CENTER }
    private var actions = emptyList<Action>()
    private var dismissedByCode = false

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCanceledOnTouchOutside(false)
        val pad = root.px(24)
        root.setPadding(pad, root.px(12), pad, root.px(28))
        root.background = GradientDrawable().apply {
            setColor(sheetSurface)
            val r = root.dp(28f); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        val handle = View(context).apply { background = roundSurface(if (dark) 0x44ffffff else 0x26000000, dp(2f)) }
        root.addView(handle, LinearLayout.LayoutParams(root.px(36), root.px(4)).apply { bottomMargin = root.px(18) })

        artwork.background = roundSurface(alphaColor(this.accent, 0.14f), root.dp(10f))
        track.addView(artwork, LinearLayout.LayoutParams(root.px(44), root.px(44)))
        val meta = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        meta.addView(trackTitle); meta.addView(trackArtist, LinearLayout.LayoutParams(-2, -2).apply { topMargin = root.px(3) })
        track.addView(meta, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = root.px(12) })
        root.addView(track, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = root.px(20) })

        root.addView(disc, LinearLayout.LayoutParams(root.px(148), root.px(148)))
        root.addView(kicker, LinearLayout.LayoutParams(-1, -2).apply { topMargin = root.px(18) })
        root.addView(headline, LinearLayout.LayoutParams(-1, -2).apply { topMargin = root.px(6) })
        root.addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = root.px(8) })
        peerScroll.addView(peerRow, FrameLayout.LayoutParams(-2, -2))
        root.addView(peerScroll, LinearLayout.LayoutParams(-2, -2).apply { topMargin = root.px(20) })
        root.addView(buttons, LinearLayout.LayoutParams(-1, root.px(52)).apply { topMargin = root.px(24) })
        setOnCancelListener { actions.firstOrNull { !it.primary }?.run?.invoke() }
        setOnDismissListener { if (!dismissedByCode) onDismiss() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val width = minOf(context.resources.displayMetrics.widthPixels, root.px(560))
        setContentView(root, ViewGroup.LayoutParams(width, -2))
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(if (dark) 0.55f else 0.32f); addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { windowAnimations = android.R.style.Animation_InputMethod }
            expo.modules.playerchrome.stayApplySystemBars(this, dark)
        }
    }

    fun showTrack(title: String, artist: String, artworkUri: String?) {
        track.visibility = View.VISIBLE
        trackTitle.text = title; trackArtist.text = artist
        Glide.with(context.applicationContext).load(artworkUri?.ifEmpty { null }).into(artwork)
    }

    fun setStage(kicker: String, headline: String, detail: String) {
        this.kicker.text = kicker; this.kicker.visibility = if (kicker.isEmpty()) View.GONE else View.VISIBLE
        this.headline.text = headline
        this.detail.text = detail; this.detail.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
    }

    fun setDisc(initial: String, progress: Float?, searching: Boolean = false, done: Boolean = false) {
        disc.initial = initial; disc.searching = searching; disc.done = done; disc.progress = progress
        disc.contentDescription = null
    }

    fun setPeers(peers: List<Peer>, onPick: ((Peer) -> Unit)?) {
        peerRow.removeAllViews()
        peerScroll.visibility = if (peers.isEmpty() || onPick == null) View.GONE else View.VISIBLE
        if (onPick == null) return
        peers.forEach { peer ->
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(px(10), px(6), px(10), px(6)); isFocusable = true; isClickable = true
                contentDescription = "Pasar a ${peer.name}"
                background = roundSurface(Color.TRANSPARENT, dp(18f))
                setOnClickListener { onPick(peer) }
            }
            item.addView(DiscView(context).apply { accent = this@ShareSheet.accent; initial = initialOf(peer.name) }, LinearLayout.LayoutParams(item.px(68), item.px(68)))
            item.addView(context.shareText(12f, 600, ink).apply { text = peer.name; gravity = Gravity.CENTER; maxWidth = item.px(92) },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = item.px(8) })
            item.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start()
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
                }
                false
            }
            peerRow.addView(item)
        }
    }

    /** Up to two actions; the primary one takes the accent. */
    fun setActions(vararg next: Pair<String, () -> Unit>, primary: String? = null) {
        actions = next.map { Action(it.first, it.first == primary, it.second) }
        buttons.removeAllViews()
        actions.forEachIndexed { index, action ->
            val button = context.shareText(15f, 700, if (action.primary) onAccent() else ink).apply {
                text = action.label; gravity = Gravity.CENTER; isClickable = true; isFocusable = true
                background = if (action.primary) roundSurface(accent, dp(26f))
                else roundSurface(if (dark) Color.TRANSPARENT else alphaColor(ink, 0.05f), dp(26f)).apply {
                    setStroke(px(1), alphaColor(ink, if (dark) 0.18f else 0.14f))
                }
                foreground = expo.modules.playerchrome.stayRipple(accent, dp(26f), onDark = if (action.primary) !dark else dark)
                setOnClickListener { action.run() }
            }
            buttons.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply { if (index > 0) leftMargin = root.px(10) })
        }
    }

    private fun onAccent() = if (androidx.core.graphics.ColorUtils.calculateLuminance(accent) > 0.45) 0xff0c0c0f.toInt() else Color.WHITE

    fun close(afterMs: Long = 0) {
        val run = { dismissedByCode = true; if (isShowing) runCatching { dismiss() } }
        if (afterMs <= 0) run() else root.postDelayed({ run() }, afterMs)
    }
}
