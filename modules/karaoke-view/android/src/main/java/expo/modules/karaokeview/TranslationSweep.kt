package expo.modules.karaokeview

/**
 * Where the sweep over a line's translation is, and how hot its head burns.
 *
 * A translation has no timing of its own, so it is swept by the voice: the share
 * of the original line sung so far (letters weighted, word by word) becomes the
 * share of the translation lit. It speeds up and slows down with the singer and
 * holds still on a held note or a breath. It trails the voice a little, an echo
 * rather than a second lead, and its head glows while the voice is moving and
 * cools when it holds.
 */
internal object TranslationSweep {
    /** How far the translation trails the voice. */
    const val ECHO_LAG_MS = 90.0
    /** Window the head's speed is measured over. */
    private const val SPEED_WINDOW_MS = 120.0

    /** 0 before the line, 1 once it is sung; the voice's progress [ECHO_LAG_MS] ago. */
    fun progress(line: LyricLine, timeMs: Double): Float = voiceProgress(line, timeMs - ECHO_LAG_MS)

    /**
     * 0..1 brightness of the head: how fast the voice is moving compared with the
     * line's average pace, faded in as the sweep starts and out as it lands.
     */
    fun glow(line: LyricLine, timeMs: Double): Float {
        val now = progress(line, timeMs)
        if (now <= 0f || now >= 1f) return 0f
        val before = progress(line, timeMs - SPEED_WINDOW_MS)
        val duration = (line.endMs - line.startMs).coerceAtLeast(1L).toDouble()
        val speed = (now - before) / SPEED_WINDOW_MS * duration
        val moving = smoothStep((speed / 1.1).toFloat())
        val edges = smoothStep(now / 0.06f) * (1f - smoothStep((now - 0.9f) / 0.1f))
        return moving * edges
    }

    fun voiceProgress(line: LyricLine, timeMs: Double): Float {
        val words = line.words
        if (words.isEmpty() || words.all { it.endMs <= it.startMs }) {
            val duration = (line.endMs - line.startMs).coerceAtLeast(1L)
            return ((timeMs - line.startMs) / duration).toFloat().coerceIn(0f, 1f)
        }
        var total = 0f
        var sung = 0f
        for (word in words) {
            val weight = word.text.count { it.isLetterOrDigit() }.coerceAtLeast(1).toFloat()
            total += weight
            val duration = (word.endMs - word.startMs).coerceAtLeast(1L)
            sung += weight * ((timeMs - word.startMs) / duration).toFloat().coerceIn(0f, 1f)
        }
        return (sung / total).coerceIn(0f, 1f)
    }

    private fun smoothStep(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
