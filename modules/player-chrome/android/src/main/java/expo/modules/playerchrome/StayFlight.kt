package expo.modules.playerchrome

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import java.lang.ref.WeakReference
import kotlin.math.PI
import kotlin.math.sin

/**
 * Covers never vanish in one place and reappear in another: they travel. A tapped sleeve flies to the
 * head of the page it opens and back to its row on the way out, and a finished download drops into
 * the Library tab. Flights are drawn over the whole window, so they cross pages and modules freely.
 */
object StayFlight {
    private const val FRESH_MS = 1400L
    private val TRAVEL = PathInterpolator(.3f, .05f, .05f, 1f)
    private class Lift(val image: Bitmap, val from: RectF, val corner: Float, val round: Boolean, val at: Long, val source: WeakReference<StaySleeveView>, val key: String)
    private class Trip(val hero: WeakReference<StaySleeveView>, val source: WeakReference<StaySleeveView>, val key: String)
    private var lift: Lift? = null
    private val trips = ArrayList<Trip>()
    private var dock: WeakReference<NavigationBarView>? = null

    /** A page that opens right after this should fade in place and let the cover do the moving. */
    val pending get() = lift?.let { SystemClock.uptimeMillis() - it.at < FRESH_MS } == true

    fun take(source: StaySleeveView) {
        val image = source.image
        lift = if (image == null || !source.motionAllowed || !stayMotionEnabled() || !source.isAttachedToWindow) null
            else Lift(image, place(source), source.corner, source.round, SystemClock.uptimeMillis(), WeakReference(source), source.boundKey)
    }
    /**
     * The page is opening but has not laid out yet: keep the tapped cover exactly where it was, over
     * everything, so it never blinks out before it takes off. Lets go by itself if nothing lands.
     */
    fun hold(anchor: View) {
        val from = lift?.takeIf { pending } ?: return
        val root = anchor.rootView as? ViewGroup ?: return
        release()
        val cover = CoverPainter().apply { bitmap = from.image }
        val layer = Layer { canvas, _ -> cover.draw(canvas, from.from, from.corner) }
        layer.setBounds(0, 0, root.width, root.height); root.overlay.add(layer)
        held = { root.overlay.remove(layer) }
        root.postDelayed({ if (lift === from) { release(); lift = null } }, FRESH_MS)
    }
    private var held: (() -> Unit)? = null
    private fun release() { held?.invoke(); held = null }
    /** Lands the last cover taken on [hero]. False when the page was opened some other way. */
    fun land(hero: StaySleeveView, then: () -> Unit = {}): Boolean {
        val from = lift?.takeIf { pending } ?: return false
        lift = null; release()
        if (!hero.isAttachedToWindow || hero.width == 0) return false
        trips += Trip(WeakReference(hero), from.source, from.key)
        if (trips.size > 8) trips.removeAt(0)
        hero.lend(from.image); hero.veiled = true
        fly(hero, from.image, from.from, rest(hero), from.corner, hero.corner, if (hero.round) -150f else 0f, 0f, 520L) { hero.veiled = false; then() }
        return true
    }
    /** The page holding a hero is closing: send the cover back to the row it came from. */
    fun home(outgoing: View, incoming: View, scale: Float = 1f): Boolean {
        val trip = trips.lastOrNull { it.hero.get()?.let { hero -> within(hero, outgoing) } == true } ?: return false
        trips.remove(trip)
        val hero = trip.hero.get() ?: return false; val source = trip.source.get() ?: return false
        val image = hero.image ?: return false
        if (!stayMotionEnabled() || !hero.isAttachedToWindow || !source.isAttachedToWindow || !within(source, incoming) || source.boundKey != trip.key || source.width == 0) return false
        val from = place(hero, scale); val to = rest(source)
        // Scrolled away at either end: there is nothing on screen to connect.
        if (from.bottom < hero.rootView.height * .04f || to.top > hero.rootView.height || to.bottom < 0f) return false
        hero.veiled = true; source.veiled = true
        fly(source, image, from, to, hero.corner, source.corner, 0f, if (source.round) -120f else 0f, 420L) { source.veiled = false; hero.veiled = false }
        return true
    }
    internal fun dock(bar: NavigationBarView?) { dock = bar?.let { WeakReference(it) } }
    /** A pressed record leaves its row and drops into the Library tab. */
    fun toLibrary(source: StaySleeveView) {
        val bar = dock?.get()?.takeIf { it.isShown && it.isAttachedToWindow } ?: return
        if (!source.motionAllowed || !stayMotionEnabled() || !source.isShown) return
        val goal = bar.landing("/library") ?: return
        val from = place(source); if (from.top > source.rootView.height || from.bottom < 0f) return
        val root = source.rootView as? ViewGroup ?: return
        val vinyl = VinylPainter(source.resources.displayMetrics.density).apply { label.bitmap = source.image; labelInk = source.accent; hole = source.surface }
        val lifted = 46f * source.resources.displayMetrics.density
        run(root, 760L, PathInterpolator(.45f, 0f, .5f, 1f), { canvas, t ->
            val rise = sin((t * 1.15f).coerceAtMost(1f) * PI).toFloat() * lifted
            val cx = from.centerX() + (goal.x - from.centerX()) * t
            val cy = from.centerY() + (goal.y - from.centerY()) * t * t - rise
            val r = from.width() / 2f * (1f + .12f * sin(t * PI).toFloat()) * (1f - .66f * t * t)
            vinyl.draw(canvas, cx, cy, r, t * 540f, alpha = (255 * ((1f - t) / .12f).coerceIn(0f, 1f)).toInt())
        }) { bar.receive("/library") }
    }

    private fun within(view: View, parent: View): Boolean { var at: Any? = view; while (at is View) { if (at === parent) return true; at = at.parent }; return false }
    private fun place(view: StaySleeveView, scale: Float = 1f): RectF {
        val at = IntArray(2); view.getLocationInWindow(at)
        val side = view.side * scale; val top = at[1] + (view.height * scale - side) / 2f
        return RectF(at[0].toFloat(), top, at[0] + side, top + side)
    }
    /** Where [view] will be once the pages around it stop moving. */
    private fun rest(view: StaySleeveView): RectF {
        var x = 0f; var y = (view.height - view.side) / 2f; var at: View = view
        while (true) {
            x += at.left; y += at.top
            val parent = at.parent as? View ?: break
            x -= parent.scrollX; y -= parent.scrollY; at = parent
        }
        return RectF(x, y, x + view.side, y + view.side)
    }
    private fun fly(anchor: View, image: Bitmap, from: RectF, to: RectF, cornerFrom: Float, cornerTo: Float, turnFrom: Float, turnTo: Float, ms: Long, end: () -> Unit) {
        val root = anchor.rootView as? ViewGroup
        if (root == null) { end(); return }
        val cover = CoverPainter().apply { bitmap = image }
        val at = RectF()
        run(root, ms, TRAVEL, { canvas, t ->
            at.set(from.left + (to.left - from.left) * t, from.top + (to.top - from.top) * t, from.right + (to.right - from.right) * t, from.bottom + (to.bottom - from.bottom) * t)
            canvas.save(); canvas.rotate(turnFrom + (turnTo - turnFrom) * t, at.centerX(), at.centerY())
            cover.draw(canvas, at, (cornerFrom + (cornerTo - cornerFrom) * t).coerceAtMost(at.width() / 2f)); canvas.restore()
        }, end)
    }
    private class Layer(private val paint: (Canvas, Float) -> Unit) : Drawable() {
        var t = 0f
        override fun draw(canvas: Canvas) = paint(canvas, t)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    private fun run(root: ViewGroup, ms: Long, ease: PathInterpolator, paint: (Canvas, Float) -> Unit, end: () -> Unit) {
        val layer = Layer(paint)
        layer.setBounds(0, 0, root.width, root.height)
        root.overlay.add(layer)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = ease
            addUpdateListener { layer.t = it.animatedValue as Float; layer.invalidateSelf() }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(animation: Animator) { root.overlay.remove(layer); end() } })
            start()
        }
    }
}
