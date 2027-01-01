package expo.modules.playerchrome

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView

/**
 * The head of every page that belongs to one thing. An artist is a great picture disc running off
 * the corner; an album or a playlist is its sleeve with the record drawn out to the margin. Name,
 * facts and controls always sit in the same places, so any of these pages reads like the others.
 */
class StayHero(context: Context) : ViewGroup(context) {
    class Action(val icon: String, val label: String, val busy: Boolean = false, val enabled: Boolean = true, val run: () -> Unit)
    val art = StaySleeveView(context)
    private val title = StaySungText(context).apply { typeface = context.playerText(20f, 700).typeface; includeFontPadding = false; maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END; ViewCompat.setAccessibilityHeading(this, true) }
    private val line = context.playerText(17f, 600).apply { maxLines = 2; setSingleLine(false) }
    private val meta = context.stayMono("", 12.5f).apply { setLineSpacing(0f, 1.25f) }
    private val note = context.stayText("", 14.5f, 400).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.25f) }
    private val controls = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val small = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val playButton = PlayDisc(context)
    private val fog = Paint()
    private var artist = false
    private var palette: StayPalette? = null
    private var entered = false
    private var top = 0
    /** In a side pane the disc stays whole instead of running off an edge that is not the screen's. */
    var contained = false
    private var bound = ""
    /** Where the name ends, for the bar that takes over once it has scrolled away. */
    val titleBottom get() = title.bottom
    private var scroll = 0f
    private val drift = ChromeMotion(1f) { place() }

    init {
        setWillNotDraw(false); clipChildren = false; clipToPadding = false
        addView(art); addView(title); addView(line); addView(meta); addView(note); addView(controls)
        controls.addView(small, LinearLayout.LayoutParams(0, -2, 1f)); controls.addView(playButton, LinearLayout.LayoutParams(px(68), px(68)))
        line.minHeight = px(40); line.gravity = Gravity.CENTER_VERTICAL
    }
    /** Clear space above the art for the status bar and Back. */
    fun setHead(value: Int) { if (top != value) { top = value; requestLayout() } }

    fun bind(p: StayPalette, isArtist: Boolean, name: String, by: String, facts: String, about: String = "", artwork: String, thumbnail: String, seed: String,
        play: Action?, actions: List<Action>, lineAction: (() -> Unit)? = null) {
        palette = p; artist = isArtist
        art.round = isArtist; art.surface = p.surface; art.ink = p.ink; art.accent = p.accent; art.motionAllowed = p.motion
        art.hairline = if (p.dark) 0 else 0x14000000; art.rest = if (isArtist || name.isEmpty()) 0f else .82f; art.spinDegrees = 74f
        art.bind("hero:$name", artwork, thumbnail, seed)
        title.setTextColor(p.ink); title.letterSpacing = -.035f
        if (title.text.toString() != name) title.text = name
        val size = if (isArtist) { if (name.length <= 12) 52f else if (name.length <= 24) 44f else 34f } else if (name.length <= 18) 34f else if (name.length <= 40) 28f else 23f
        title.textSize = size; title.setLineSpacing(0f, if (isArtist) .96f else 1.02f)
        line.text = by; line.visibility = if (by.isEmpty()) GONE else VISIBLE; line.setTextColor(if (lineAction != null) p.accent else p.muted)
        line.isFocusable = lineAction != null; line.isClickable = lineAction != null; line.background = null
        if (lineAction != null) line.setOnClickListener { lineAction() } else line.setOnClickListener(null)
        meta.text = facts; meta.visibility = if (facts.isEmpty()) GONE else VISIBLE; meta.setTextColor(p.muted)
        note.text = about; note.visibility = if (about.isEmpty()) GONE else VISIBLE; note.setTextColor(p.muted)
        playButton.visibility = if (play == null) GONE else VISIBLE
        play?.let { playButton.bind(p, it) }
        // Same buttons keep their views, so a label or state change never restarts a press.
        val key = actions.joinToString("|") { it.icon }
        if (small.tag != key) { small.tag = key; small.removeAllViews(); actions.forEach { val tight = contained && actions.size > 3
            small.addView(StayRound(context), LinearLayout.LayoutParams(px(if (tight) 43 else 50), px(if (tight) 43 else 50)).apply { rightMargin = px(if (tight) 5 else 10) }) } }
        actions.forEachIndexed { i, action -> (small.getChildAt(i) as StayRound).bind(p, action) }
        controls.visibility = if (play == null && actions.isEmpty()) GONE else VISIBLE
        fogFor = -1; invalidate()
        val next = listOf(name, by, facts, about, isArtist, key, play != null).joinToString("\u0000")
        if (next != bound) { bound = next; requestLayout() }
    }
    /** A song from this page is on. */
    fun playing(on: Boolean, turning: Boolean) { art.play(on, turning) }

    /**
     * The cover takes its place: the one that was tapped flies here; if the page was opened some
     * other way the disc rolls in from the edge. A page still loading calls this by itself, and its
     * name waits for [enter].
     */
    fun arrive() {
        if (arrived) return
        arrived = true
        if (palette?.motion != true) { StayFlight.land(art); return }
        title.hush(); copy.forEach { it.alpha = 0f }
        flew = StayFlight.land(art) { if (!artist) art.open() }
        if (title.text.isEmpty() && !flew) { art.shut(); waiting = true }
        else if (!flew) {
            drift.snap(0f); drift.curve(1f, if (artist) 820L else 620L, STAY_SETTLE)
            if (!artist) { art.shut(); art.postDelayed({ art.open() }, 180L) }
        } else if (!artist) art.shut()
    }
    private var arrived = false
    /** The same heading is about to show another page. */
    fun renew() { arrived = false; entered = false; flew = false }
    private var flew = false
    private var waiting = false
    private val copy get() = listOf(line, meta, note, controls)
    /**
     * The page has its content: the name is sung and the rest settles under it. Everything is put in
     * its first pose at once, so nothing is seen before its turn.
     */
    fun enter(list: RecyclerView? = null) {
        if (entered) return
        entered = true
        val waited = arrived; arrive()
        if (palette?.motion != true) return
        if (waited && waiting && !artist) art.open()
        waiting = false
        val wait = if (waited) 0L else if (flew) 200L else 60L
        title.postDelayed({ title.sing() }, wait)
        copy.forEachIndexed { i, view ->
            view.translationY = dp(14f)
            view.animate().alpha(1f).translationY(0f).setStartDelay(wait + 120L + i * 45L).setDuration(420L).setInterpolator(STAY_SETTLE).start()
        }
        list?.let { stayCascade(it, wait + 160L) }
    }
    /** The disc lags behind the page and the record turns under your thumb. */
    fun scrolled(offset: Float) {
        if (scroll == offset) return
        scroll = offset
        if (palette?.motion != true) return
        art.scrub = offset / resources.displayMetrics.density * .55f; place()
    }
    private var artLeft = 0; private var artTop = 0
    private fun place() {
        val away = 1f - drift.value
        art.translationX = if (artist) width * .7f * away else 0f
        art.rotation = if (artist) 130f * away else 0f
        art.alpha = if (artist) 1f else drift.value
        art.translationY = scroll * (if (artist) .42f else .16f) + if (artist) 0f else dp(26f) * away
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec); val side = px(20); val inner = w - side * 2
        val room = inner.coerceAtLeast(1)
        val artBottom: Int
        if (artist) {
            val d = if (contained) inner else (w * .98f).toInt(); art.measure(exact(d), exact(d))
            artLeft = if (contained) side else w - (d * .86f).toInt(); artTop = if (contained) top + px(62) else top - px(34) - (d * .06f).toInt(); artBottom = artTop + d
        } else {
            val s = (w * .60f).toInt(); art.measure(exact(inner), exact(s)); artLeft = side; artTop = top + px(62); artBottom = artTop + s
        }
        fun text(view: TextView) { if (view.visibility != GONE) view.measure(exact(room), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
        text(title); text(line); text(meta); text(note)
        controls.measure(exact(inner), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        // The artist's name sits on the lower edge of their disc, where it has already faded into the page.
        y0 = if (artist) maxOf(artBottom - title.measuredHeight - (w * .10f).toInt(), top + px(150)) else artBottom + px(26)
        var y = y0 + title.measuredHeight
        if (line.visibility != GONE) y += px(4) + line.measuredHeight else y += px(8)
        if (note.visibility != GONE) y += px(4) + note.measuredHeight + px(4)
        if (meta.visibility != GONE) y += px(4) + meta.measuredHeight
        if (controls.visibility != GONE) y += px(18) + controls.measuredHeight
        setMeasuredDimension(w, y + px(26))
    }
    private var y0 = 0
    private fun exact(value: Int) = MeasureSpec.makeMeasureSpec(value, MeasureSpec.EXACTLY)
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = px(20)
        art.layout(artLeft, artTop, artLeft + art.measuredWidth, artTop + art.measuredHeight)
        var y = y0
        title.layout(x, y, x + title.measuredWidth, y + title.measuredHeight); y += title.measuredHeight
        if (line.visibility != GONE) { y += px(4); line.layout(x, y, x + line.measuredWidth, y + line.measuredHeight); y += line.measuredHeight } else y += px(8)
        if (note.visibility != GONE) { y += px(4); note.layout(x, y, x + note.measuredWidth, y + note.measuredHeight); y += note.measuredHeight + px(4) }
        if (meta.visibility != GONE) { y += px(4); meta.layout(x, y, x + meta.measuredWidth, y + meta.measuredHeight); y += meta.measuredHeight }
        if (controls.visibility != GONE) { y += px(18); controls.layout(x, y, x + controls.measuredWidth, y + controls.measuredHeight) }
        place()
    }
    private var fogFor = -1
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val drawn = super.drawChild(canvas, child, drawingTime)
        if (child === art && artist) {
            // The page rises over the disc so the name is always read on solid ground.
            val end = (y0 + title.measuredHeight * .55f).toInt(); val start = (end - art.measuredHeight * .62f).toInt(); val base = palette?.surface ?: Color.BLACK
            if (fogFor != end) { fogFor = end; fog.shader = LinearGradient(0f, start.toFloat(), 0f, end.toFloat(), intArrayOf(ColorUtils.setAlphaComponent(base, 0), ColorUtils.setAlphaComponent(base, 150), base), floatArrayOf(0f, .6f, 1f), Shader.TileMode.CLAMP) }
            canvas.drawRect(-dp(40f), start.toFloat(), width + dp(40f), artTop + art.measuredHeight + scroll * .42f + dp(4f), fog)
        }
        return drawn
    }
    override fun onDetachedFromWindow() {
        drift.snap(1f); copy.forEach { it.animate().cancel(); it.alpha = 1f; it.translationY = 0f }
        super.onDetachedFromWindow()
    }
}

/** Play, as the record you press. */
class PlayDisc(context: Context) : FrameLayout(context) {
    private val mark = StayIconView(context, "play")
    private val wait = StaySpinner(context).apply { visibility = GONE }
    private var run: () -> Unit = {}
    init {
        addView(mark, LayoutParams(px(22), px(22), Gravity.CENTER))
        addView(wait, LayoutParams(px(26), px(26), Gravity.CENTER))
        isClickable = true; isFocusable = true; stayLift(this, 3f); setOnClickListener { run() }
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = (MeasureSpec.getSize(widthMeasureSpec) * .42f).toInt(); mark.layoutParams.width = side; mark.layoutParams.height = side
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
    fun bind(p: StayPalette, action: StayHero.Action) {
        run = action.run; contentDescription = action.label; mark.name = action.icon; mark.ink = p.onAccent; wait.ink = p.onAccent
        mark.visibility = if (action.busy) INVISIBLE else VISIBLE; wait.visibility = if (action.busy) VISIBLE else GONE
        isEnabled = action.enabled && !action.busy; alpha = if (action.enabled || action.busy) 1f else .4f
        background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(p.onAccent, 46)), roundSurface(p.accent, dp(200f)), roundSurface(Color.WHITE, dp(200f)))
    }
}
/** The quiet round button that sits beside [PlayDisc]. */
class StayRound(context: Context) : FrameLayout(context) {
    private val mark = StayIconView(context, "shuffle")
    private val wait = StaySpinner(context).apply { visibility = GONE }
    private var run: () -> Unit = {}
    init {
        addView(mark, LayoutParams(px(22), px(22), Gravity.CENTER)); addView(wait, LayoutParams(px(22), px(22), Gravity.CENTER))
        isClickable = true; isFocusable = true; stayLift(this); setOnClickListener { run() }
    }
    fun bind(p: StayPalette, action: StayHero.Action) {
        run = action.run; contentDescription = action.label; mark.name = action.icon; mark.ink = p.ink; wait.ink = p.ink
        mark.visibility = if (action.busy) INVISIBLE else VISIBLE; wait.visibility = if (action.busy) VISIBLE else GONE
        isEnabled = action.enabled && !action.busy; alpha = if (action.enabled || action.busy) 1f else .4f
        background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(p.ink, 40)), roundSurface(p.fill, dp(25f)), roundSurface(Color.WHITE, dp(25f)))
    }
}

/** Back and, once the heading has scrolled away, the page's name over a solid strip. */
class StayTopBar(context: Context, private val onBack: () -> Unit) : FrameLayout(context) {
    private val strip = View(context)
    private val name = context.playerText(16.5f, 700).apply { gravity = Gravity.CENTER_VERTICAL; letterSpacing = -.015f; alpha = 0f }
    private val back = FrameLayout(context)
    private val mark = StayIconView(context, "back")
    private var inset = 0
    private var shown = -1f
    private var fill = Color.TRANSPARENT
    init {
        addView(strip, LayoutParams(-1, -1)); addView(name); addView(back)
        back.addView(mark, LayoutParams(px(22), px(22), Gravity.CENTER)); back.isClickable = true; back.isFocusable = true; stayLift(back)
        back.setOnClickListener { onBack() }; strip.alpha = 0f; setInset(0)
    }
    fun setInset(value: Int) {
        inset = value
        name.layoutParams = LayoutParams(-1, px(56)).apply { topMargin = inset; leftMargin = px(80); rightMargin = px(20) }
        back.layoutParams = LayoutParams(px(46), px(46)).apply { topMargin = inset + px(5); leftMargin = px(16) }
        layoutParams?.let { it.height = inset + px(56); layoutParams = it }
    }
    val barHeight get() = inset + px(56)
    fun paint(p: StayPalette, title: String, backLabel: String) {
        fill = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(p.surface, p.ink, if (p.dark) .10f else .05f), if (p.dark) 190 else 236)
        strip.setBackgroundColor(ColorUtils.setAlphaComponent(p.surface, 246)); name.text = title; name.setTextColor(p.ink); mark.ink = p.ink; back.contentDescription = backLabel
        back.background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(p.ink, 40)), roundSurface(fill, dp(23f)), roundSurface(Color.WHITE, dp(23f)))
    }
    /** 0 while the heading is on screen, 1 once it has gone. */
    fun reveal(value: Float) {
        val v = value.coerceIn(0f, 1f); if (v == shown) return
        shown = v; strip.alpha = v; name.alpha = ((v - .4f) / .6f).coerceIn(0f, 1f); name.translationY = dp(10f) * (1f - name.alpha)
    }
}

/** The rows under a heading rise one after another, once. */
fun stayCascade(list: RecyclerView, delay: Long = 0L, distanceDp: Float = 30f) {
    if (!stayMotionEnabled()) return
    var step = 0
    for (i in 0 until list.childCount) {
        val child = list.getChildAt(i); if (child is StayHero || (child as? ViewGroup)?.getChildAt(0) is StayHero) continue
        child.animate().cancel(); child.alpha = 0f; child.translationY = distanceDp * list.resources.displayMetrics.density
        child.animate().alpha(1f).translationY(0f).setStartDelay(delay + step++ * 38L).setDuration(460L).setInterpolator(STAY_SETTLE).start()
    }
}
/** Pair with onViewRecycled: a row reused mid-cascade must not keep someone else's offset. */
fun stayStill(view: View) { view.animate().cancel(); view.alpha = 1f; view.translationY = 0f }
