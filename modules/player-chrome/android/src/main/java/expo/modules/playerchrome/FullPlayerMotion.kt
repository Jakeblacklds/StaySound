package expo.modules.playerchrome

import android.view.animation.PathInterpolator

/** Mirrors playerLayout / FullPlayer. All coordinates are dp; the host uses the same progress. */
internal object FullPlayerMotion {
    val emphasized by lazy { PathInterpolator(0.2f, 0f, 0f, 1f) }
    val decelerated by lazy { PathInterpolator(0.05f, 0.7f, 0.1f, 1f) }
    val accelerated by lazy { PathInterpolator(0.3f, 0f, 0.8f, 0.15f) }
    val cubicInOut by lazy { PathInterpolator(0.65f, 0f, 0.35f, 1f) }
    fun mix(a: Float, b: Float, p: Float) = a + (b - a) * p
    fun range(p: Float, a: Float, b: Float) = ((p - a) / (b - a)).coerceIn(0f, 1f)
    fun artworkProgress(p: Float): Float = when {
        p < 0.22f -> mix(0f, 0.18f, range(p, 0f, 0.22f))
        p < 0.72f -> mix(0.18f, 0.82f, range(p, 0.22f, 0.72f))
        else -> mix(0.82f, 1f, range(p, 0.72f, 1f))
    }
    /** Header (chevron + title) ends 48dp below its anchor; the disc and its waveform halo start 30dp past that. */
    fun headerAnchor(top: Float) = maxOf(top + 14f, 34f)
    fun artworkTop(top: Float) = headerAnchor(top) + 78f
    fun artworkSize(w: Float, h: Float, top: Float, bottom: Float) =
        maxOf(218f, minOf(w * 0.8f, h - artworkTop(top) - 414f - maxOf(bottom + 8f, 26f)))
    /** Roughly square and tablet wide (the Fold's inner screen): the disc and the controls sit side by side. */
    fun wide(w: Float, h: Float) = w >= 600f && w >= h * 0.8f
    data class WideLayout(val artX: Float, val artY: Float, val art: Float, val controlsX: Float, val controlsW: Float, val top: Float, val bottom: Float)
    fun wideLayout(w: Float, h: Float, top: Float, bottom: Float): WideLayout {
        val column = (w - 2 * WIDE_EDGE - WIDE_GAP) / 2f
        val areaTop = headerAnchor(top) + 72f
        val areaBottom = h - maxOf(bottom + 8f, 26f)
        val area = areaBottom - areaTop
        // The halo needs the same breathing room the phone gives it (80% of the width).
        val art = maxOf(218f, minOf(column * 0.88f, area * 0.86f, 480f))
        val controls = minOf(column, 440f)
        // Optical centre: a touch above the middle, so the disc doesn't sink toward the gesture bar.
        return WideLayout(WIDE_EDGE + (column - art) / 2f, areaTop + (area - art) * 0.42f, art,
            WIDE_EDGE + column + WIDE_GAP + (column - controls) / 2f, controls, areaTop, areaBottom)
    }
    private const val WIDE_EDGE = 34f
    private const val WIDE_GAP = 40f
    fun dismiss(distance: Float, velocity: Float) = distance > 180f || velocity > 1200f
    fun expand(distance: Float, velocity: Float) = distance < -120f || velocity < -800f
}
