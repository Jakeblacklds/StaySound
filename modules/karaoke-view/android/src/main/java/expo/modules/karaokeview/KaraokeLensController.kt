package expo.modules.karaokeview

import android.graphics.Color
import android.graphics.RenderEffect
import android.os.Build
import android.view.View

/**
 * Drives the "Refracción" glass over an existing view (the player's disc artwork)
 * with a [RenderEffect], so the theme bends the real cover instead of a copy.
 *
 * Needs API 33; below that every call is a no-op and the artwork stays untouched.
 */
class KaraokeLensController(private val target: View) {
    private var animator: LyricsAnimator? = null
    private var enabled = false
    private var playing = false
    private var amount = 1f
    private var hotColor = Color.WHITE
    private var beatSource: KaraokeSpectrumView? = null
    private val beat = FloatArray(4)
    private val startNanos = System.nanoTime()
    private var lastFrameNanos = 0L
    private var applied = false

    fun setEnabled(value: Boolean) {
        if (value == enabled) return
        enabled = value
        if (enabled) start() else stop()
    }

    fun setPlaying(value: Boolean) {
        playing = value
    }

    /** 0 while the artwork is still a square thumbnail, 1 once it is the full disc. */
    fun setAmount(value: Float) {
        amount = value.coerceIn(0f, 1f)
    }

    fun setGlowColor(color: Int) {
        hotColor = luminousTint(color, lift = 0.78f, satBoost = 0.04f)
    }

    /** The spectrum view whose beat the ripples follow. */
    fun setBeatSource(view: KaraokeSpectrumView?) {
        beatSource = view
    }

    fun release() {
        enabled = false
        stop()
    }

    private fun start() {
        if (Build.VERSION.SDK_INT < 33 || !KaraokeLensShader.isAvailable) return
        if (animator?.isRunning == true) return
        animator = LyricsAnimator {
            val now = System.nanoTime()
            if (now - lastFrameNanos >= frameInterval()) {
                lastFrameNanos = now
                apply(now)
            }
        }.also { it.start() }
    }

    private fun stop() {
        animator?.stop()
        animator = null
        if (applied && Build.VERSION.SDK_INT >= 31) target.setRenderEffect(null)
        applied = false
    }

    /** Full rate only while a ripple is crossing; the resting glass barely moves. */
    private fun frameInterval(): Long = when {
        !playing -> PAUSED_FRAME_NS
        beat[0] < KaraokeSpectrumRenderer.LENS_RIPPLE_SECONDS * 1.1f -> RIPPLE_FRAME_NS
        else -> CALM_FRAME_NS
    }

    private fun apply(nowNanos: Long) {
        if (Build.VERSION.SDK_INT < 33) return
        val width = target.width
        val height = target.height
        if (width <= 0 || height <= 0 || !target.isAttachedToWindow) return
        if (amount <= 0.001f) {
            if (applied) target.setRenderEffect(null)
            applied = false
            return
        }

        val source = beatSource
        if (source != null && playing) {
            source.readBeat(beat)
        } else {
            beat[0] = 8f
            beat[1] = 0f
            beat[2] = 0f
            beat[3] = 0f
        }
        val shader = KaraokeLensShader.build(
            centerX = width * 0.5f,
            centerY = height * 0.5f,
            radius = minOf(width, height) * 0.5f,
            amount = amount,
            timeSec = (nowNanos - startNanos) / 1_000_000_000f,
            rippleAge = beat[0],
            rippleSeconds = KaraokeSpectrumRenderer.LENS_RIPPLE_SECONDS,
            rippleStrength = beat[1],
            breath = beat[2],
            hot = hotColor,
        ) ?: return
        target.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        applied = true
    }

    private companion object {
        const val RIPPLE_FRAME_NS = 16_000_000L
        const val CALM_FRAME_NS = 33_000_000L
        const val PAUSED_FRAME_NS = 100_000_000L
    }
}
