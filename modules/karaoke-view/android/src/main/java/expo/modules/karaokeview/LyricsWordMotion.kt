package expo.modules.karaokeview

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** How a visual word moves while it is sung. Mirrors the desktop engine's word classes. */
internal enum class WordMotionKind {
    /** The whole word floats up together. */
    PLAIN,
    /** Short held note: each glyph swells, glows and settles (desktop `growable`). */
    GROW,
    /** Long held word: glyphs rise one after another (desktop `char-rise`). */
    CHAR_RISE,
    /** Two or three letters held: a slower staggered rise (desktop `char-drag`). */
    CHAR_DRAG,
}

internal class GlyphPose {
    var scale = 1f
    var offsetX = 0f
    /** Extra vertical travel at the peak of a grow, in pixels (negative is up). */
    var offsetY = 0f
    /** 0..1 share of the resting lift the glyph has reached. */
    var lift = 0f
    var glow = 0f
}

/**
 * Stateless per-glyph motion: every pose is a pure function of the time elapsed
 * since the visual word started, so seeking never leaves a glyph mid-animation.
 * Curves and constants follow am-lyrics 1.5.6 (`grow-dynamic`, `rise-char`,
 * `drag-char`), which is what the desktop app renders.
 */
internal object LyricsWordMotion {
    const val PLAIN_LIFT_MS = 1000f
    private const val STAGGER_RATIO = 0.09f
    private const val SHORT_WORD_GLOW_MIN_MS = 1320L
    private const val SHORT_WORD_DRAG_MIN_MS = 760L
    private val rtlRegex = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\u08A0-\\u08FF\\u0590-\\u05FF]")

    fun classify(text: String, durationMs: Long): WordMotionKind {
        val compact = text.filterNot { it.isWhitespace() }
        if (compact.isEmpty() || compact.contains('-') || rtlRegex.containsMatchIn(compact)) {
            return WordMotionKind.PLAIN
        }
        val length = LyricsVisualWords.graphemeCount(compact)

        val grows = when {
            length > 7 -> false
            length <= 1 -> durationMs >= 1050L
            length <= 3 -> durationMs >= SHORT_WORD_GLOW_MIN_MS + (length - 2) * 140L
            else -> durationMs >= 850L && durationMs >= length * 190L
        }
        if (grows) return WordMotionKind.GROW

        if (length in 2..3 && durationMs >= max(SHORT_WORD_DRAG_MIN_MS, length * 150L)) {
            return WordMotionKind.CHAR_DRAG
        }
        val risesLong = length >= 8 && durationMs >= max(700L, length * 85L)
        val risesShort = length in 4..7 && durationMs >= max(1300L, length * 260L)
        return if (risesLong || risesShort) WordMotionKind.CHAR_RISE else WordMotionKind.PLAIN
    }

    fun plainLift(elapsedMs: Float): Float = cssEase(elapsedMs / PLAIN_LIFT_MS)

    /** Time after the word starts at which every glyph rests at its final lift. */
    fun settleMs(kind: WordMotionKind, durationMs: Float, glyphCount: Int): Float {
        val lastIndex = (glyphCount - 1).coerceAtLeast(0)
        return when (kind) {
            WordMotionKind.PLAIN -> PLAIN_LIFT_MS
            WordMotionKind.GROW -> durationMs * (STAGGER_RATIO * lastIndex + 1.5f * 0.75f)
            WordMotionKind.CHAR_RISE -> durationMs * (STAGGER_RATIO * lastIndex + 1.5f * 0.65f)
            WordMotionKind.CHAR_DRAG -> dragDelayMs(durationMs) * lastIndex + dragDurationMs(durationMs)
        }
    }

    fun pose(
        kind: WordMotionKind,
        elapsedMs: Float,
        durationMs: Float,
        syllableDurationMs: Float,
        glyphIndex: Int,
        glyphCount: Int,
        density: Float,
        out: GlyphPose,
    ) {
        out.scale = 1f
        out.offsetX = 0f
        out.offsetY = 0f
        out.glow = 0f

        when (kind) {
            WordMotionKind.PLAIN -> out.lift = plainLift(elapsedMs)
            WordMotionKind.CHAR_RISE -> {
                val k = (elapsedMs - durationMs * STAGGER_RATIO * glyphIndex) / (durationMs * 1.5f)
                out.lift = easeInOut(k / 0.65f)
            }
            WordMotionKind.CHAR_DRAG -> {
                val k = (elapsedMs - dragDelayMs(durationMs) * glyphIndex) / dragDurationMs(durationMs)
                out.lift = cssEase(k)
            }
            WordMotionKind.GROW -> {
                val k = ((elapsedMs - durationMs * STAGGER_RATIO * glyphIndex) / (durationMs * 1.5f))
                    .coerceIn(0f, 1f)
                // 0 → 25%: swell to the peak, held to 30%, then 30 → 75%: settle.
                val settle = easeInOut((k - 0.30f) / 0.45f)
                val peak = if (k < 0.25f) easeInOut(k / 0.25f) else 1f - settle

                val energy = (((durationMs - 400f) / 2600f).coerceIn(0f, 1f)).let { it * it * it }
                var decayRate = 0f
                if (glyphCount > 5) decayRate += min((glyphCount - 5) / 5f, 1f) * 0.4f
                if (durationMs < 1200f) {
                    val shortness = max(0f, 1f - (durationMs - 800f) / 400f)
                    decayRate += shortness * if (glyphCount > 3) 0.3f else 0.1f
                }
                decayRate = min(decayRate, 0.7f)
                val position = if (glyphCount > 1) glyphIndex / (glyphCount - 1f) else 0f
                val glyphEnergy = energy * (1f - position * decayRate)

                val growth = (if (glyphCount <= 3) 0.05f else 0.04f) + glyphEnergy * 0.08f
                val centered = ((glyphIndex + 0.5f) / glyphCount - 0.5f) * 2f
                val peakTravel = ((durationMs + syllableDurationMs * 2f) / 3f / 2000f).coerceIn(0.3f, 1f)
                val glowScale = min(1.1f, durationMs / 1500f) * when {
                    glyphCount <= 3 -> 0.85f
                    glyphCount >= 6 -> 1.1f
                    else -> 1f
                }

                out.scale = 1f + ((1f + growth) * 0.98f - 1f) * peak
                out.offsetX = centered * growth * 25f * 0.98f * density * peak
                out.offsetY = -(growth / 0.1f) * 2f * peakTravel * density * peak
                out.lift = settle
                out.glow = ((0.35f + glyphEnergy * 0.45f) * glowScale).coerceIn(0f, 1f) * peak
            }
        }
    }

    private fun dragDelayMs(durationMs: Float): Float = (durationMs * 0.15f).coerceIn(64f, 118f)

    private fun dragDurationMs(durationMs: Float): Float = (durationMs * 0.82f).coerceIn(560f, 900f)

    /** CSS `ease-in-out`: cubic-bezier(0.42, 0, 0.58, 1). */
    fun easeInOut(value: Float): Float = cubicBezier(value, 0.42f, 0f, 0.58f, 1f)

    /** CSS `ease`: cubic-bezier(0.25, 0.1, 0.25, 1). */
    fun cssEase(value: Float): Float = cubicBezier(value, 0.25f, 0.1f, 0.25f, 1f)

    private fun cubicBezier(value: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val x = value.coerceIn(0f, 1f)
        if (x <= 0f || x >= 1f) return x
        var t = x
        repeat(6) {
            val inv = 1f - t
            val currentX = 3f * inv * inv * t * x1 + 3f * inv * t * t * x2 + t * t * t
            val slope = 3f * inv * inv * x1 + 6f * inv * t * (x2 - x1) + 3f * t * t * (1f - x2)
            if (abs(slope) < 1e-5f) return@repeat
            t = (t - (currentX - x) / slope).coerceIn(0f, 1f)
        }
        val inv = 1f - t
        return 3f * inv * inv * t * y1 + 3f * inv * t * t * y2 + t * t * t
    }
}
