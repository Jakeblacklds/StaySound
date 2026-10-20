package expo.modules.karaokeview

import kotlin.math.ceil

/** A run of consecutive lines that is shown, lit and scrolled as one block. */
internal class LyricsStanza(val first: Int, val last: Int, val startMs: Long, val endMs: Long) {
    val lineCount get() = last - first + 1
}

/** How one line of a stanza should look at a given time. All values are 0..1 unless noted. */
internal class StanzaFrame {
    /** Stanzas between this line's stanza and the one being sung (negative: already sung). */
    var distance = 0
    /** Per-line entrance, staggered inside the stanza. 0 = resting preview, 1 = fully present. */
    var presence = 0f
    /** Raw entrance travel progress for the rise offset (0 = still low, 1 = arrived). */
    var arrival = 1f
    /** How far the stanza has left the stage (0 = still here, 1 = gone to the past). */
    var exit = 0f
    /** Position of the line inside its stanza, 0-based. */
    var indexInStanza = 0
}

/**
 * Groups line-timed lyrics into stanzas so the player can show a whole verse at once instead of
 * one line. Pure and allocation-light: the renderer asks for a [StanzaFrame] per line per frame.
 *
 * Boundaries come from timing, because LRC carries no blank-line information once parsed:
 * an interval between two line starts that is clearly longer than the song's usual cadence
 * starts a new stanza, gap/instrumental rows always do, and a run longer than [MAX_LINES] is
 * split into balanced parts so a continuous song never becomes a wall of text.
 */
internal class LyricsStanzas private constructor(
    /** Stanza index per line; -1 for gap rows, which are rendered on their own. */
    val stanzaOf: IntArray,
    val stanzas: List<LyricsStanza>,
) {
    val isEmpty get() = stanzas.isEmpty()

    /** The stanza being sung at [timeMs], or the next one before the song starts. */
    fun currentStanza(timeMs: Long): Int {
        if (stanzas.isEmpty()) return -1
        var current = 0
        for (index in stanzas.indices) {
            if (stanzas[index].startMs <= timeMs) current = index else break
        }
        return current
    }

    /** Stanza that should be centred on screen: it moves a little before its first line is sung. */
    fun anchorStanza(timeMs: Long): Int = currentStanza(timeMs + SCROLL_LEAD_MS)

    fun frame(lineIndex: Int, timeMs: Long, current: Int, out: StanzaFrame): StanzaFrame {
        val stanzaIndex = stanzaOf[lineIndex]
        val stanza = stanzas[stanzaIndex]
        val begins = stanza.startMs - ENTER_LEAD_MS
        out.indexInStanza = lineIndex - stanza.first
        out.distance = stanzaIndex - current
        val arrival = ((timeMs - begins - out.indexInStanza * STAGGER_MS).toFloat() / ENTER_MS).coerceIn(0f, 1f)
        out.arrival = ease(arrival)
        out.presence = out.arrival
        out.exit = ease(((timeMs - stanza.endMs).toFloat() / EXIT_MS).coerceIn(0f, 1f))
        return out
    }

    companion object {
        const val MAX_LINES = 4
        /** First line of a stanza lights up this long after the stanza starts moving in. */
        const val ENTER_LEAD_MS = 520L
        const val ENTER_MS = 560f
        const val STAGGER_MS = 95L
        const val EXIT_MS = 520f
        const val SCROLL_LEAD_MS = 420L

        val EMPTY = LyricsStanzas(IntArray(0), emptyList())

        fun ease(value: Float): Float = value * value * value * (value * (value * 6f - 15f) + 10f)

        fun build(lines: List<LyricLine>): LyricsStanzas {
            if (lines.isEmpty()) return EMPTY
            val intervals = ArrayList<Long>()
            for (i in 0 until lines.size - 1) {
                if (lines[i].isGap || lines[i + 1].isGap) continue
                val interval = lines[i + 1].startMs - lines[i].startMs
                if (interval > 0) intervals.add(interval)
            }
            val typical = if (intervals.isEmpty()) 3500L else intervals.sorted()[intervals.size / 2]
            val breakAbove = maxOf((typical * 1.6f).toLong(), typical + 2200L)

            val stanzaOf = IntArray(lines.size) { -1 }
            val stanzas = ArrayList<LyricsStanza>()
            var i = 0
            while (i < lines.size) {
                if (lines[i].isGap) { i += 1; continue }
                // One timing-delimited segment: lines up to the next large interval or gap row.
                var end = i
                while (end + 1 < lines.size && !lines[end + 1].isGap &&
                    lines[end + 1].startMs - lines[end].startMs <= breakAbove) end += 1
                val count = end - i + 1
                val parts = ceil(count / MAX_LINES.toFloat()).toInt().coerceAtLeast(1)
                var cursor = i
                for (part in 0 until parts) {
                    val size = count / parts + if (part < count % parts) 1 else 0
                    val last = cursor + size - 1
                    val stanza = LyricsStanza(cursor, last, lines[cursor].startMs, lines[last].endMs)
                    for (k in cursor..last) stanzaOf[k] = stanzas.size
                    stanzas.add(stanza)
                    cursor = last + 1
                }
                i = end + 1
            }
            return LyricsStanzas(stanzaOf, stanzas)
        }
    }
}
