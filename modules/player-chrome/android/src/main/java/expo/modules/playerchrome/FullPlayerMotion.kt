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
    /** Roughly square and tablet wide (the Fold's inner screen): the player splits into two halves. */
    fun wide(w: Float, h: Float) = w >= 600f && w >= h * 0.8f
    /**
     * Unfolded, like the desktop player: the spinning disc and its controls are one block centred in the
     * left half, and the words own the right half. [controlsH] is the measured title/progress/transport block.
     */
    data class WideLayout(val artX: Float, val artY: Float, val art: Float,
        val controlsX: Float, val controlsY: Float, val controlsW: Float,
        val stageX: Float, val stageY: Float, val stageW: Float, val stageH: Float)
    fun wideLayout(w: Float, h: Float, top: Float, bottom: Float, controlsH: Float): WideLayout {
        val column = (w - 2 * WIDE_EDGE - WIDE_GAP) / 2f
        val areaTop = headerAnchor(top) + 58f
        val areaBottom = h - maxOf(bottom + 8f, 26f)
        val area = areaBottom - areaTop
        val controlsW = minOf(column, 420f)
        // The halo needs room around the disc, as the phone's 80% width gives it.
        val art = minOf(column * 0.82f, area - controlsH - WIDE_STACK_GAP, 440f).coerceAtLeast(140f)
        val block = art + WIDE_STACK_GAP + controlsH
        // Optical centre: a touch above the middle, so the block doesn't sink toward the gesture bar.
        val blockTop = areaTop + (area - block).coerceAtLeast(0f) * 0.45f
        // The words start on the centre line plus half the gap; KaraokeView adds its own 28dp margins.
        val stageX = w / 2f + WIDE_GAP / 2f - WORDS_MARGIN
        return WideLayout(WIDE_EDGE + (column - art) / 2f, blockTop, art,
            WIDE_EDGE + (column - controlsW) / 2f, blockTop + art + WIDE_STACK_GAP, controlsW,
            stageX, areaTop - 12f, w - stageX - 8f, areaBottom - areaTop + 12f)
    }
    private const val WIDE_EDGE = 34f
    private const val WIDE_GAP = 56f
    private const val WIDE_STACK_GAP = 28f
    private const val WORDS_MARGIN = 28f
    fun dismiss(distance: Float, velocity: Float) = distance > 180f || velocity > 1200f
    fun expand(distance: Float, velocity: Float) = distance < -120f || velocity < -800f
    /** Unfolded: a rightward drag (dp, dp/s) that sends the expanded player back into the strip. */
    fun dismissToStrip(distance: Float, velocity: Float) = distance > 140f || velocity > 1000f
}
