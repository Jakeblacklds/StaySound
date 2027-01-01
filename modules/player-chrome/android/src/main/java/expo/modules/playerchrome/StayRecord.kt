package expo.modules.playerchrome

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tan

/** Draws one image cropped to a rounded rect, a circle or anything between, with smooth edges. */
internal class CoverPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private var shader: BitmapShader? = null
    var bitmap: Bitmap? = null
        set(value) { if (field !== value) { field = value; shader = value?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) } } }
    fun draw(canvas: Canvas, rect: RectF, corner: Float, alpha: Int = 255) {
        val image = bitmap ?: return; val fill = shader ?: return
        val scale = maxOf(rect.width() / image.width, rect.height() / image.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(rect.centerX() - image.width * scale / 2f, rect.centerY() - image.height * scale / 2f)
        fill.setLocalMatrix(matrix); paint.shader = fill; paint.alpha = alpha
        canvas.drawRoundRect(rect, corner, corner, paint)
    }
}

/**
 * StaySound's record. Every disc in the app is drawn here: the one that leaves a sleeve while it
 * plays, the one pressed while a song downloads and the one that flies to the library.
 */
internal class VinylPainter(private val density: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()
    private var sheen: SweepGradient? = null
    private val at = Matrix()
    val label = CoverPainter()
    var labelInk = Color.WHITE
    var hole = Color.BLACK

    /**
     * [cut] is how much of the groove has been engraved, outside in, the way a real one is.
     * [angle] turns the label; the light on the vinyl stays where the lamp is.
     */
    fun draw(canvas: Canvas, cx: Float, cy: Float, r: Float, angle: Float, cut: Float = 1f, needle: Int = 0, alpha: Int = 255, labelScale: Float = 1f) {
        if (r < 1f || alpha <= 0) return
        fun a(value: Int) = value * alpha / 255
        paint.shader = null; paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(BODY, alpha); canvas.drawCircle(cx, cy, r, paint)
        val outer = r * .95f; val inner = r * .42f; val edge = outer - (outer - inner) * cut.coerceIn(0f, 1f)
        if (cut > 0f) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = outer - edge
            paint.color = ColorUtils.setAlphaComponent(GROOVED, alpha)
            if (outer - edge > .5f) canvas.drawCircle(cx, cy, (outer + edge) / 2f, paint)
            val count = (r / (2.6f * density)).toInt().coerceIn(4, 30)
            paint.strokeWidth = (density * .5f).coerceAtMost(r * .02f).coerceAtLeast(.6f)
            for (i in 0..count) {
                val at = outer - (outer - inner) * i / count
                if (at < edge) break
                // Songs are separated by a slightly wider, darker gap.
                paint.color = if (i % 7 == 5) Color.argb(a(150), 0, 0, 0) else Color.argb(a(if (i % 2 == 0) 34 else 17), 255, 255, 255)
                canvas.drawCircle(cx, cy, at, paint)
            }
        }
        // Two blades of light, fixed in the room.
        val light = sheen ?: SweepGradient(0f, 0f, intArrayOf(0, 0, 0x3CFFFFFF, 0, 0, 0, 0x26FFFFFF, 0, 0),
            floatArrayOf(0f, .06f, .125f, .19f, .5f, .56f, .625f, .69f, 1f)).also { sheen = it }
        at.setTranslate(cx, cy); light.setLocalMatrix(at)
        paint.style = Paint.Style.FILL; paint.color = Color.WHITE; paint.shader = light; paint.alpha = (alpha * (.35f + .65f * cut.coerceIn(0f, 1f))).toInt()
        canvas.drawCircle(cx, cy, r, paint); paint.shader = null
        paint.style = Paint.Style.STROKE; paint.strokeWidth = density.coerceAtMost(r * .05f); paint.color = Color.argb(a(72), 255, 255, 255)
        canvas.drawCircle(cx, cy, r - paint.strokeWidth / 2f, paint)
        if (needle != 0) {
            // The cutting head: a lit ring where the groove ends and the stylus riding it.
            paint.strokeWidth = 1.5f * density; paint.color = ColorUtils.setAlphaComponent(needle, a(150)); canvas.drawCircle(cx, cy, edge, paint)
            val rad = (angle * .35f - 90f) * PI.toFloat() / 180f
            paint.style = Paint.Style.FILL; paint.color = ColorUtils.setAlphaComponent(needle, alpha)
            canvas.drawCircle(cx + cos(rad) * edge, cy + sin(rad) * edge, (2.6f * density).coerceAtMost(r * .13f), paint)
        }
        val lr = r * .36f * labelScale
        if (lr > .5f) {
            oval.set(cx - lr, cy - lr, cx + lr, cy + lr)
            canvas.save(); canvas.rotate(angle, cx, cy)
            paint.style = Paint.Style.FILL; paint.color = ColorUtils.setAlphaComponent(labelInk, alpha); canvas.drawCircle(cx, cy, lr, paint)
            label.draw(canvas, oval, lr, alpha)
            canvas.restore()
            paint.style = Paint.Style.FILL; paint.color = ColorUtils.setAlphaComponent(hole, alpha); canvas.drawCircle(cx, cy, r * .045f, paint)
        }
    }
    companion object { const val BODY = 0xFF1B1B1F.toInt(); const val GROOVED = 0xFF25252A.toInt() }
}

/** Generated covers as bitmaps, kept so a fling through a list without artwork never redraws them. */
internal object CoverBitmaps {
    private val kept = object : LruCache<String, Bitmap>(12 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    fun get(seed: String, side: Int): Bitmap {
        // Three sizes are enough: row, card, hero.
        val size = if (side <= 180) 180 else if (side <= 480) 480 else 900
        val key = "$size:$seed"
        return kept.get(key) ?: Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            StayCoverDrawable(seed).apply { setBounds(0, 0, size, size) }.draw(Canvas(it)); kept.put(key, it)
        }
    }
}

/**
 * Anything with artwork, everywhere in the app.
 *
 * An album, song or playlist is a square sleeve with its record inside; [playing] slides the record
 * out and turns it. An artist ([round]) is a picture disc. Inside an album, where every song shares
 * the cover, [number] stands in for the sleeve. While a song downloads the cover shrinks into the
 * label of a record that gets its groove cut as the bytes arrive; when it is whole it closes back
 * into its sleeve and [onPressed] fires.
 */
class StaySleeveView(context: Context) : View(context) {
    var round = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var number = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    /** How far the record shows at rest, 0..1 of the room to the right of the sleeve. */
    var rest = 0f
        set(value) { if (field != value) { field = value; settle(false) } }
    var spinDegrees = 200f
    var surface = Color.BLACK
        set(value) { if (field != value) { field = value; vinyl.hole = value; invalidate() } }
    var ink = Color.WHITE
        set(value) { if (field != value) { field = value; numberPaint.color = value; invalidate() } }
    var accent = Color.WHITE
        set(value) { if (field != value) { field = value; vinyl.labelInk = value; invalidate() } }
    /** Lets the sleeve cast light on a page: a hairline so pale covers keep their edge in light mode. */
    var hairline = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    var motionAllowed = true
    /** Hidden while a flight carries this cover somewhere else. */
    var veiled = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var onPressed: ((StaySleeveView) -> Unit)? = null
    /** Extra turn from a scroll: dragging the page drags the record. */
    var scrub = 0f
        set(value) { if (field != value) { field = value; if (pull.value > .01f) invalidate() } }

    private val density = resources.displayMetrics.density
    private val cover = CoverPainter()
    private val before = CoverPainter()
    private val vinyl = VinylPainter(density)
    private val rect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; color = Color.WHITE; typeface = context.stayMono("", 13f).typeface
    }
    /** How far out the record is, for whatever has to make room for it. Called at once when set:
     *  a row bound again while it plays must not close up. */
    var onPull: ((Float) -> Unit)? = null
        set(value) { field = value; value?.invoke(pull.value) }
    private val pull = ChromeMotion(0f) { onPull?.invoke(it); invalidate() }
    private val press = ChromeMotion(0f) { invalidate() }
    private val glint = ChromeMotion(1f) { invalidate() }
    private val fade = ChromeMotion(1f) { invalidate() }
    private var angle = 0f
    private var speed = 0f
    private var shown = 0f
    private var progress = 0f
    private var busy = false
    private var last = 0L
    private var ticking = false
    private var key = ""
    private var fresh = true
    private var first = ""
    private var second = ""
    private var seed = ""
    private var loaded = ""
    private var target: CustomTarget<Bitmap>? = null
    val image: Bitmap? get() = cover.bitmap
    /** The page's colors. */
    fun dress(p: StayPalette) {
        surface = p.surface; ink = if (number > 0) p.muted else p.ink; accent = p.accent
        hairline = if (p.dark) 0 else 0x14000000; motionAllowed = p.motion
    }
    val boundKey get() = key
    /** Where the sleeve (not the record) sits inside this view. */
    val side: Float get() = if (round || number > 0) minOf(width, height).toFloat() else minOf(height.toFloat(), width.toFloat())
    val corner get() = if (round) side / 2f else CORNER * density

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private val motion get() = motionAllowed && stayMotionEnabled()
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(.05f); last = now
            val wanted = if (busy) 260f else if (playing) spinDegrees else 0f
            speed += (wanted - speed) * (1f - exp(-dt * 3.2f))
            angle = (angle + speed * dt) % 360f
            shown += (progress - shown) * (1f - exp(-dt * 6f))
            invalidate()
            // A stopped record coasts to a halt instead of freezing.
            if (isShown && motion && (busy || playing || speed > 2f)) Choreographer.getInstance().postFrameCallback(this)
            else { ticking = false; last = 0L; speed = 0f }
        }
    }
    private fun tick() {
        if (ticking || !isAttachedToWindow || !isShown || !motion || !(busy || playing)) return
        ticking = true; last = 0L; Choreographer.getInstance().postFrameCallback(frame)
    }

    var playing = false
        private set
    /** The song is on: the record comes out. [turning] is false while paused. */
    private var out = false
    fun play(on: Boolean, turning: Boolean = on, animate: Boolean = true) {
        playing = turning
        if (out != on) { out = on; settle(animate) }
        tick()
    }
    private fun settle(animate: Boolean) {
        val to = if (out) 1f else if (isPressed && !round) (rest + .45f).coerceAtMost(1f) else rest
        if (animate && motion && isAttachedToWindow) pull.spring(to, 20f, 190f, 1f) else pull.snap(to)
    }
    /** The record waits inside until [open]. */
    fun shut() { if (motion) pull.snap(0f) }
    /** Opens from fully closed to its resting place; used once a cover has landed on its page. */
    fun open() { if (motion) { val to = if (out) 1f else rest; pull.snap(0f); pull.spring(to, 17f, 120f, 1f) } }
    fun touched(value: Boolean) { if (!out && number == 0) { if (motion) pull.spring(if (value) (rest + .45f).coerceAtMost(1f) else rest, 22f, 320f, 1f) } }
    override fun setPressed(pressed: Boolean) { val changed = pressed != isPressed; super.setPressed(pressed); if (changed) touched(pressed) }

    /** [value] is idle, queued, downloading, done or error. The same [id] animates; another one snaps. */
    fun download(id: String, value: String, percent: Int) {
        val now = value == "downloading"
        // A row that scrolls in mid-download shows where it is; only a change under your eyes animates.
        val same = id == key && !fresh
        key = id; fresh = false; progress = (percent / 100f).coerceIn(0f, 1f)
        if (!same || !motion || !isAttachedToWindow) {
            busy = now; shown = progress; press.snap(if (now) 1f else 0f); glint.snap(1f); tick(); return
        }
        if (now == busy) { tick(); return }
        if (now) { busy = true; shown = 0f; press.curve(1f, 460L, STAY_SETTLE); tick(); return }
        if (value == "done") {
            progress = 1f
            // Let the last groove close before the record goes home.
            postDelayed({
                if (key != id || !busy) return@postDelayed
                busy = false
                if (Build.VERSION.SDK_INT >= 30) performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                onPressed?.invoke(this)
                press.spring(0f, 19f, 210f, 1f); glint.snap(0f); glint.curve(1f, 900L, GLINT)
            }, 420L)
        } else { busy = false; press.curve(0f, 300L, STAY_SETTLE) }
    }
    /** For off-device previews. */
    fun pose(pressed: Float, cut: Float, outAmount: Float = 0f, turn: Float = 0f) { press.snap(pressed); shown = cut; progress = cut; busy = pressed > 0f; pull.snap(outAmount); angle = turn; invalidate() }

    fun bind(id: String, artwork: String, thumbnail: String = "", coverSeed: String = "") {
        val changed = id != key
        if (changed) { key = id; fresh = true; busy = false; press.snap(0f); glint.snap(1f); angle = 0f; speed = 0f }
        val next = artwork.ifEmpty { thumbnail }
        if (next == first && coverSeed == seed && thumbnail == second && cover.bitmap != null) return
        first = next; second = thumbnail; seed = coverSeed; loaded = ""
        if (width > 0 && isAttachedToWindow) load()
    }
    /** A cover that flew here stands in until this size of it has decoded. */
    internal fun lend(bitmap: Bitmap) { if (cover.bitmap == null) { show(bitmap, false); lent = true } }
    private var lent = false
    private fun show(bitmap: Bitmap?, animate: Boolean) {
        before.bitmap = if (animate) cover.bitmap else null
        cover.bitmap = bitmap; vinyl.label.bitmap = bitmap
        if (animate && motion) { fade.snap(0f); fade.curve(1f, 200L, STAY_STANDARD) } else fade.snap(1f)
        invalidate()
    }
    private fun load() {
        if (number > 0) return
        val size = side.toInt().coerceAtLeast(1)
        val wanted = "$first|$seed|$size"
        if (wanted == loaded) return
        loaded = wanted
        clearTarget()
        val blank = if (seed.isEmpty()) null else CoverBitmaps.get(seed, size)
        if (first.isEmpty()) { if (!lent || blank != null) { lent = false; show(blank, false) }; return }
        // Until the picture decodes the sleeve is plain card, not somebody else's cover.
        // Its own generated cover can stay up; a picture from Glide cannot, it was just given back.
        if (!lent && (blank == null || cover.bitmap !== blank)) show(null, false)
        val app = context.applicationContext
        val request = Glide.with(app).asBitmap().load(first).override(size).centerCrop().disallowHardwareConfig()
        if (second.isNotEmpty() && second != first) request.error(Glide.with(app).asBitmap().load(second).override(size).centerCrop().disallowHardwareConfig())
        target = object : CustomTarget<Bitmap>(size, size) {
            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) { if (loaded == wanted) { lent = false; show(resource, true) } }
            override fun onLoadCleared(placeholder: Drawable?) { if (loaded == wanted && first.isNotEmpty()) { cover.bitmap = null; vinyl.label.bitmap = null } }
            override fun onLoadFailed(errorDrawable: Drawable?) { if (loaded == wanted && !lent) show(blank, true) }
        }.also { request.into(it) }
    }
    private fun clearTarget() { target?.let { target = null; Glide.with(context.applicationContext).clear(it) } }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); if (isAttachedToWindow && w > 0) load() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (width > 0) load(); tick() }
    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frame); ticking = false; last = 0L; speed = 0f
        loaded = ""; clearTarget(); cover.bitmap = null; before.bitmap = null; lent = false; vinyl.label.bitmap = null
        pull.snap(if (out) 1f else rest); press.snap(if (busy) 1f else 0f); glint.snap(1f); veiled = false
        super.onDetachedFromWindow()
    }
    override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); if (isVisible) tick() }

    override fun onDraw(canvas: Canvas) {
        if (veiled || width == 0) return
        val s = side; val cy = height / 2f
        if (number > 0) { drawNumber(canvas, s, cy); return }
        val p = press.value.coerceIn(0f, 1.04f)
        val left = 0f; val cx = left + s / 2f
        if (round) {
            rect.set(left, cy - s / 2f, left + s, cy + s / 2f)
            canvas.save(); canvas.rotate(pull.value * 26f, cx, cy)
            card(canvas, rect, s / 2f)
            canvas.restore()
            paint.style = Paint.Style.STROKE; paint.strokeWidth = density.coerceAtMost(s * .012f)
            paint.color = 0x2EFFFFFF; canvas.drawCircle(cx, cy, s / 2f - paint.strokeWidth * 2.2f, paint)
            paint.color = 0x40000000; canvas.drawCircle(cx, cy, s / 2f - paint.strokeWidth * 5f, paint)
            paint.color = 0x1FFFFFFF; canvas.drawCircle(cx, cy, s / 2f - paint.strokeWidth * 8f, paint)
            return
        }
        val turn = angle + scrub
        val o = pull.value
        if (o > .004f && p < .5f) {
            val r = s * .475f
            val far = (width - r - density).coerceAtLeast(cx)
            vinyl.draw(canvas, cx + (far - cx) * o, cy, r, turn)
            // The sleeve's shadow on its own record.
            paint.style = Paint.Style.FILL; paint.color = 0x38000000
            canvas.drawRect(left + s, cy - s / 2f + s * .03f, left + s + s * .018f, cy + s / 2f - s * .03f, paint)
        }
        if (p <= 0f) { rect.set(left, cy - s / 2f, left + s, cy + s / 2f); card(canvas, rect, corner) }
        else {
            // The cover closes into the label while the vinyl grows out from behind it.
            val r = s / 2f * (.5f + .5f * p)
            vinyl.draw(canvas, cx, cy, r, turn, shown, if (busy) accent else 0, (255 * (p * 1.8f).coerceIn(0f, 1f)).toInt(), 0f)
            val small = s * .18f; val half = s / 2f + (small - s / 2f) * p
            rect.set(cx - half, cy - half, cx + half, cy + half)
            canvas.save(); canvas.rotate(turn * p.coerceAtMost(1f), cx, cy); card(canvas, rect, corner + (half - corner) * p.coerceIn(0f, 1f)); canvas.restore()
            paint.style = Paint.Style.FILL; paint.color = ColorUtils.setAlphaComponent(surface, (255 * p).toInt().coerceIn(0, 255)); canvas.drawCircle(cx, cy, s * .022f, paint)
        }
        val g = glint.value
        if (g < 1f) {
            // A blade of light at the logo's 40° crosses the new sleeve, and a ring leaves it.
            val w = s * .34f; val lean = s / tan(40.0 / 180 * PI).toFloat()
            val x = left - w - lean + (s + w + lean * 2f) * g
            canvas.save(); canvas.clipRect(left, cy - s / 2f, left + s, cy + s / 2f)
            path.reset(); path.moveTo(x, cy + s / 2f); path.lineTo(x + lean, cy - s / 2f); path.lineTo(x + lean + w, cy - s / 2f); path.lineTo(x + w, cy + s / 2f); path.close()
            paint.style = Paint.Style.FILL; paint.color = Color.argb((120 * (1f - g)).toInt(), 255, 255, 255); canvas.drawPath(path, paint)
            canvas.restore()
        }
    }
    private fun card(canvas: Canvas, at: RectF, radius: Float) {
        val a = (255 * fade.value).toInt().coerceIn(0, 255)
        if (a < 255 || cover.bitmap == null) { paint.style = Paint.Style.FILL; paint.color = ColorUtils.blendARGB(surface, ink, .09f); canvas.drawRoundRect(at, radius, radius, paint) }
        if (a < 255) before.draw(canvas, at, radius)
        cover.draw(canvas, at, radius, a)
        if (hairline != 0) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = density; paint.color = hairline
            rect2.set(at); rect2.inset(density / 2f, density / 2f); canvas.drawRoundRect(rect2, radius, radius, paint)
        }
    }
    private val rect2 = RectF()
    private fun drawNumber(canvas: Canvas, s: Float, cy: Float) {
        val cx = width / 2f
        val p = maxOf(press.value, if (out || pull.value > 0f) pull.value else 0f).coerceIn(0f, 1.05f)
        if (p < 1f) {
            numberPaint.textSize = 13f * resources.displayMetrics.scaledDensity
            numberPaint.alpha = (255 * (1f - p * 1.6f).coerceIn(0f, 1f)).toInt()
            canvas.drawText(number.toString(), cx, cy - (numberPaint.ascent() + numberPaint.descent()) / 2f, numberPaint)
        }
        if (p > .01f) vinyl.draw(canvas, cx, cy, minOf(s / 2f, 15f * density) * p, angle, if (busy) shown else 1f, if (busy) accent else 0, (255 * p.coerceIn(0f, 1f)).toInt())
    }
    companion object {
        /** Card, not glass: sleeves keep a nearly square corner everywhere. */
        const val CORNER = 4f
        private val GLINT = PathInterpolator(.3f, 0f, .1f, 1f)
    }
}

/** A row under the finger: its record slides out to meet it while the row lifts a touch. */
open class StayPressRow(context: Context, private val motion: () -> Boolean = ::stayMotionEnabled) : android.widget.LinearLayout(context) {
    var sleeve: StaySleeveView? = null
    init { gravity = android.view.Gravity.CENTER_VERTICAL; isFocusable = true }
    override fun setPressed(pressed: Boolean) {
        val changed = isPressed != pressed
        super.setPressed(pressed)
        if (!changed) return
        sleeve?.touched(pressed)
        val rise = if (pressed) -2f * resources.displayMetrics.density else 0f
        if (motion()) animate().translationY(rise).alpha(1f).setStartDelay(0L).setDuration(if (pressed) 120L else 280L).setInterpolator(STAY_SETTLE).start() else translationY = rise
    }
}
