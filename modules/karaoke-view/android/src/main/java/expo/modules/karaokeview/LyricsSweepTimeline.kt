package expo.modules.karaokeview

import kotlin.math.max
import kotlin.math.min

/**
 * One continuous karaoke head for a row of words.
 *
 * The head is described by two functions of time that every draw call shares,
 * so the dim and the lit text can never disagree about where the sweep is:
 *
 *  - [solidX]: everything left of it is fully lit. It reaches each syllable's
 *    right edge exactly at that syllable's end time. A word followed by another
 *    one on the row also sweeps its trailing space (like the desktop engine,
 *    where the space belongs to the syllable), so the head lands precisely on
 *    the next word's left edge and never has to jump.
 *  - [feather]: the soft lead in front of [solidX]. It collapses to a crisp edge
 *    while the singer holds between words and grows back just before the next
 *    word starts (the desktop "pre-wipe").
 *
 * Velocity is C1 across syllable and legato word boundaries (monotone cubic
 * interpolation), so a word with many uneven syllables decelerates and
 * accelerates instead of snapping between speeds. Onsets after a pause stay
 * linear so the first letters are never late.
 *
 * X values are relative to the row origin (the same space as [LyricWord.xOffset]).
 */
internal class RowSweepTimeline private constructor(
    val baseMs: Long,
    /** False for rows whose words do not advance left to right (RTL). */
    val isMonotonic: Boolean,
    private val knotT: FloatArray,
    private val knotX: FloatArray,
    private val slopeOut: FloatArray,
    private val slopeIn: FloatArray,
    private val wordStart: FloatArray,
    private val wordEnd: FloatArray,
    private val wordFeather: FloatArray,
    private val wordPreStart: FloatArray,
    /** Where the head rests once the word is done (the next word's left edge). */
    private val wordLanding: FloatArray,
    /** 0 when the next word follows legato, 1 when a real pause follows. */
    private val wordHold: FloatArray,
) {
    fun solidX(timeMs: Double): Float {
        val t = (timeMs - baseMs).toFloat()
        val last = knotT.lastIndex
        if (t <= knotT[0]) return knotX[0]
        if (t >= knotT[last]) return knotX[last]

        var lo = 0
        var hi = last
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (knotT[mid] <= t) lo = mid else hi = mid
        }

        val h = knotT[hi] - knotT[lo]
        val x0 = knotX[lo]
        val x1 = knotX[hi]
        if (x1 == x0) return x0
        val u = (t - knotT[lo]) / h
        val u2 = u * u
        val u3 = u2 * u
        return x0 * (2f * u3 - 3f * u2 + 1f) +
            h * slopeOut[lo] * (u3 - 2f * u2 + u) +
            x1 * (-2f * u3 + 3f * u2) +
            h * slopeIn[lo] * (u3 - u2)
    }

    fun feather(timeMs: Double): Float {
        val t = (timeMs - baseMs).toFloat()
        val count = wordStart.size

        if (t < wordStart[0]) {
            val preStart = wordPreStart[0]
            if (!hasPreWipe(0) || t <= preStart) return 0f
            return wordFeather[0] * smooth((t - preStart) / (wordStart[0] - preStart))
        }

        var index = 0
        while (index < count - 1 && wordStart[index + 1] <= t) index += 1

        if (t <= wordEnd[index]) {
            val duration = wordEnd[index] - wordStart[index]
            var width = wordFeather[index]
            if (index == 0 && !hasPreWipe(0)) {
                // Nothing leads into the first word of a line: let the lead
                // bloom out of the left edge instead of appearing fully formed.
                val ramp = (duration * 0.35f).coerceIn(ONSET_RAMP_MIN_MS, ONSET_RAMP_MAX_MS)
                width *= smooth((t - wordStart[0]) / ramp)
            }
            if (index < count - 1 && wordStart[index + 1] - wordEnd[index] < 0.5f) {
                val blend = min(FEATHER_BLEND_MS, duration * 0.5f)
                width += (wordFeather[index + 1] - wordFeather[index]) *
                    smooth((t - (wordEnd[index] - blend)) / blend)
            }
            val hold = wordHold[index]
            if (hold > 0f) {
                // A pause follows: press the lead against the landing edge so it
                // never lights the next word and then has to take it back.
                val room = (wordLanding[index] - solidX(timeMs)).coerceAtLeast(0f)
                if (room < width) width += (room - width) * hold
            }
            return width
        }

        // Held between two words (or after the last one): settle to a crisp edge.
        val settled = wordFeather[index] * (1f - wordHold[index]) *
            (1f - smooth((t - wordEnd[index]) / FEATHER_SETTLE_MS))
        if (index == count - 1) return settled
        val next = index + 1
        val preStart = wordPreStart[next]
        val regrow = if (hasPreWipe(next)) {
            wordFeather[next] * smooth((t - preStart) / (wordStart[next] - preStart))
        } else {
            0f
        }
        return max(settled, regrow)
    }

    private fun hasPreWipe(index: Int): Boolean = wordStart[index] - wordPreStart[index] >= 0.5f

    companion object {
        /** Shorter gaps are sung legato: the head must not stall for them. */
        const val LEGATO_GAP_MS = 50f
        const val FEATHER_SETTLE_MS = 160f
        /** Gap length at which the lead is fully kept out of the next word. */
        const val HOLD_GAP_MS = 250f
        const val FEATHER_BLEND_MS = 120f
        const val ONSET_RAMP_MIN_MS = 70f
        const val ONSET_RAMP_MAX_MS = 180f
        // Desktop (am-lyrics) pre-wipe and long-word brush constants.
        const val PRE_WIPE_BASE_MS = 64f
        const val PRE_WIPE_PER_CHAR_MS = 9f
        const val PRE_WIPE_MIN_MS = 80f
        const val PRE_WIPE_MAX_MS = 240f
        const val ROW_HANDOFF_LEAD_MS = 100f
        const val LONG_WORD_EXTRA_EM = 0.45f

        /** Coverage of the lit colour at [x] for a head at [solidX] with [feather]. */
        fun coverage(x: Float, solidX: Float, feather: Float): Float {
            if (x <= solidX) return 1f
            if (feather <= 0.001f || x >= solidX + feather) return 0f
            return 1f - smooth((x - solidX) / feather)
        }

        fun smooth(value: Float): Float {
            val t = value.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /**
         * @param rowWords words of one row in sung order, already laid out.
         * @param previousRowEndMs end of the row sung right before this one in the
         *   same line, or null when this row opens the line.
         */
        fun build(
            rowWords: List<LyricWord>,
            fontSizePx: Float,
            wipeWidthEm: Float,
            previousRowEndMs: Long?,
        ): RowSweepTimeline {
            val count = rowWords.size
            val baseMs = rowWords.first().startMs
            val start = FloatArray(count)
            val end = FloatArray(count)
            val left = FloatArray(count)
            val right = FloatArray(count)

            for (i in 0 until count) {
                val word = rowWords[i]
                left[i] = word.xOffset
                right[i] = word.xOffset + word.width
            }

            // Sanitize timing: strictly increasing, overlaps trimmed, micro-gaps closed.
            var cursor = 0f
            for (i in 0 until count) {
                val word = rowWords[i]
                val wordStartT = max((word.startMs - baseMs).toFloat(), cursor)
                var wordEndT = max((word.endMs - baseMs).toFloat(), wordStartT + 1f)
                if (i < count - 1) {
                    val nextStart = (rowWords[i + 1].startMs - baseMs).toFloat()
                    if (nextStart < wordEndT) {
                        wordEndT = max(wordStartT + 1f, nextStart)
                    } else if (nextStart - wordEndT < LEGATO_GAP_MS) {
                        wordEndT = nextStart
                    }
                }
                start[i] = wordStartT
                end[i] = wordEndT
                cursor = wordEndT
            }

            var monotonic = true
            for (i in 0 until count - 1) {
                if (left[i + 1] < left[i] - 0.5f) monotonic = false
            }

            val knotT = ArrayList<Float>(count * 2 + 1)
            val knotX = ArrayList<Float>(count * 2 + 1)
            knotT += start[0]
            knotX += left[0]
            for (i in 0 until count) {
                val landingX = if (i < count - 1 && monotonic) max(left[i + 1], left[i]) else max(right[i], left[i])
                knotT += end[i]
                knotX += max(landingX, knotX.last())
                if (i < count - 1 && start[i + 1] > end[i]) {
                    knotT += start[i + 1]
                    knotX += knotX.last()
                }
            }

            val landing = FloatArray(count)
            val hold = FloatArray(count)
            for (i in 0 until count) {
                landing[i] = if (i < count - 1 && monotonic) max(left[i + 1], left[i]) else max(right[i], left[i])
                hold[i] = if (i < count - 1) {
                    smooth((start[i + 1] - end[i] - LEGATO_GAP_MS) / (HOLD_GAP_MS - LEGATO_GAP_MS))
                } else {
                    0f
                }
            }

            val knots = knotT.size
            val t = FloatArray(knots) { knotT[it] }
            val x = FloatArray(knots) { knotX[it] }
            val secant = FloatArray(knots - 1) { (x[it + 1] - x[it]) / (t[it + 1] - t[it]) }
            val slopeOut = secant.copyOf()
            val slopeIn = secant.copyOf()
            for (k in 1 until knots - 1) {
                val before = secant[k - 1]
                val after = secant[k]
                if (before <= 0f || after <= 0f) continue
                val hBefore = t[k] - t[k - 1]
                val hAfter = t[k + 1] - t[k]
                val w1 = 2f * hAfter + hBefore
                val w2 = hAfter + 2f * hBefore
                val shared = min((w1 + w2) / (w1 / before + w2 / after), 3f * min(before, after))
                slopeIn[k - 1] = shared
                slopeOut[k] = shared
            }

            val featherPx = FloatArray(count)
            val preStart = FloatArray(count)
            var groupStart = 0
            while (groupStart < count) {
                var groupEnd = groupStart
                while (groupEnd < count - 1 &&
                    !LyricsVisualWords.shouldInsertSpacing(rowWords[groupEnd], rowWords[groupEnd + 1])
                ) {
                    groupEnd += 1
                }
                var chars = 0
                for (i in groupStart..groupEnd) chars += LyricsVisualWords.graphemeCount(rowWords[i].text)
                val extraEm = ((chars - 6) / 10f).coerceIn(0f, 1f) * LONG_WORD_EXTRA_EM
                val width = (wipeWidthEm + extraEm) * fontSizePx
                val preDuration = (PRE_WIPE_BASE_MS + PRE_WIPE_PER_CHAR_MS * chars)
                    .coerceIn(PRE_WIPE_MIN_MS, PRE_WIPE_MAX_MS)
                for (i in groupStart..groupEnd) {
                    featherPx[i] = width
                    preStart[i] = when {
                        i > 0 -> max(end[i - 1], start[i] - preDuration)
                        previousRowEndMs != null -> max(
                            start[0] - preDuration,
                            (previousRowEndMs - baseMs).toFloat() - ROW_HANDOFF_LEAD_MS,
                        ).coerceAtMost(start[0])
                        else -> start[0]
                    }
                }
                groupStart = groupEnd + 1
            }

            return RowSweepTimeline(
                baseMs = baseMs,
                isMonotonic = monotonic,
                knotT = t,
                knotX = x,
                slopeOut = slopeOut,
                slopeIn = slopeIn,
                wordStart = start,
                wordEnd = end,
                wordFeather = featherPx,
                wordPreStart = preStart,
                wordLanding = landing,
                wordHold = hold,
            )
        }
    }
}
