package expo.modules.karaokeview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsSweepTimelineTest {
    private val fontSize = 40f
    private val wipeWidthEm = 0.75f
    private val feather = fontSize * wipeWidthEm

    private fun word(
        text: String,
        startMs: Long,
        endMs: Long,
        x: Float,
        width: Float,
        trailingSpace: Boolean = true,
    ) = LyricWord(
        text = text,
        startMs = startMs,
        endMs = endMs,
        trailingSpace = trailingSpace,
        xOffset = x,
        width = width,
    )

    private fun timeline(words: List<LyricWord>, previousRowEndMs: Long? = null) =
        RowSweepTimeline.build(words, fontSize, wipeWidthEm, previousRowEndMs)

    @Test
    fun `reaches every syllable boundary exactly on time`() {
        // "beau-ti-ful" with very uneven syllables, then a spaced word.
        val words = listOf(
            word("beau", 1000, 1100, 0f, 60f, trailingSpace = false),
            word("ti", 1100, 1500, 60f, 30f, trailingSpace = false),
            word("ful", 1500, 1650, 90f, 50f),
            word("day", 1650, 2000, 150f, 70f),
        )
        val head = timeline(words)

        assertEquals(0f, head.solidX(1000.0), 0.01f)
        assertEquals(60f, head.solidX(1100.0), 0.01f)
        assertEquals(90f, head.solidX(1500.0), 0.01f)
        // The last syllable also sweeps the trailing space and lands on "day".
        assertEquals(150f, head.solidX(1650.0), 0.01f)
        assertEquals(220f, head.solidX(2000.0), 0.01f)
    }

    @Test
    fun `never moves backwards and never jumps`() {
        val words = listOf(
            word("beau", 1000, 1100, 0f, 60f, trailingSpace = false),
            word("ti", 1100, 1500, 60f, 30f, trailingSpace = false),
            word("ful", 1500, 1650, 90f, 50f),
            word("day", 1900, 2000, 150f, 70f),
            word("oh", 2010, 3400, 230f, 40f),
        )
        val head = timeline(words)

        var previous = head.solidX(900.0)
        var time = 900.0
        while (time <= 3500.0) {
            val x = head.solidX(time)
            assertTrue("moved backwards at $time", x >= previous - 0.001f)
            // Fastest syllable here is 0.7 px/ms; a jump would exceed that by far.
            assertTrue("jumped at $time: ${x - previous}", x - previous < 1.2f)
            previous = x
            time += 0.5
        }
    }

    @Test
    fun `eases velocity across an uneven syllable boundary`() {
        val words = listOf(
            word("beau", 1000, 1100, 0f, 60f, trailingSpace = false),
            word("ti", 1100, 1500, 60f, 30f, trailingSpace = false),
        )
        val head = timeline(words)

        val before = head.solidX(1100.0) - head.solidX(1099.0)
        val after = head.solidX(1101.0) - head.solidX(1100.0)
        // Linear syllables would step from 0.6 to 0.075 px/ms at the boundary.
        assertTrue(before < 0.3f)
        assertEquals(before, after, 0.02f)
    }

    @Test
    fun `finishes the word and rests during a pause`() {
        val words = listOf(
            word("hold", 1000, 1400, 0f, 80f),
            word("on", 2400, 2700, 90f, 40f),
        )
        val head = timeline(words)

        // The head is parked on the next word's edge with no feather spilling into it.
        assertEquals(90f, head.solidX(1400.0), 0.01f)
        assertEquals(90f, head.solidX(2000.0), 0.01f)
        assertEquals(feather, head.feather(1200.0), 0.01f)
        assertEquals(0f, head.feather(1400.0), 0.01f)
        assertEquals(0f, head.feather(2000.0), 0.01f)
        // While the word finishes, its lead never crosses into the next word.
        var time = 1000.0
        while (time <= 2300.0) {
            assertTrue(head.solidX(time) + head.feather(time) <= 90.001f)
            time += 5.0
        }
        assertEquals(0f, RowSweepTimeline.coverage(91f, head.solidX(2000.0), head.feather(2000.0)), 0.001f)

        // "on" (2 chars) pre-wipes for 82 ms before it starts.
        assertEquals(0f, head.feather(2318.0), 0.01f)
        assertTrue(head.feather(2360.0) > 0f)
        assertEquals(feather, head.feather(2400.0), 0.01f)
    }

    @Test
    fun `does not stall on a micro gap between legato words`() {
        val words = listOf(
            word("so", 1000, 1200, 0f, 40f),
            word("far", 1230, 1500, 50f, 60f),
        )
        val head = timeline(words)

        assertTrue(head.solidX(1215.0) > head.solidX(1200.0))
        assertEquals(50f, head.solidX(1230.0), 0.01f)
        assertEquals(feather, head.feather(1215.0), 0.01f)
    }

    @Test
    fun `blooms the feather on the first word of a line and leads into later rows`() {
        val words = listOf(word("hey", 1000, 1600, 0f, 60f))

        val opening = timeline(words)
        assertEquals(0f, opening.feather(990.0), 0.001f)
        assertEquals(0f, opening.feather(1000.0), 0.001f)
        assertEquals(feather, opening.feather(1300.0), 0.01f)

        val wrapped = timeline(words, previousRowEndMs = 700)
        assertTrue(wrapped.feather(980.0) > 0f)
        assertEquals(feather, wrapped.feather(1000.0), 0.01f)
    }

    @Test
    fun `widens the brush for long words`() {
        val long = timeline(listOf(word("extraordinarily", 0, 1500, 0f, 300f)))
        val expected = (wipeWidthEm + 0.45f * (15 - 6) / 10f) * fontSize
        assertEquals(expected, long.feather(1000.0), 0.01f)
    }

    @Test
    fun `tolerates overlapping and zero length timings`() {
        val words = listOf(
            word("a", 1000, 1400, 0f, 20f),
            word("b", 1300, 1300, 30f, 20f),
            word("c", 1300, 1600, 60f, 20f),
        )
        val head = timeline(words)

        var previous = head.solidX(900.0)
        var time = 900.0
        while (time <= 1700.0) {
            val x = head.solidX(time)
            assertFalse(x.isNaN())
            assertTrue(x >= previous - 0.001f)
            assertFalse(head.feather(time).isNaN())
            previous = x
            time += 1.0
        }
        assertEquals(80f, head.solidX(1600.0), 0.01f)
    }

    @Test
    fun `flags rows that do not advance left to right`() {
        val rtl = timeline(
            listOf(
                word("سلام", 0, 400, 200f, 80f),
                word("دنیا", 400, 800, 100f, 80f),
            ),
        )
        assertFalse(rtl.isMonotonic)
    }

    @Test
    fun `grow motion peaks early and settles at the resting lift`() {
        val pose = GlyphPose()
        fun at(elapsedMs: Float): GlyphPose {
            LyricsWordMotion.pose(WordMotionKind.GROW, elapsedMs, 2000f, 2000f, 0, 4, 1f, pose)
            return pose
        }

        assertEquals(1f, at(0f).scale, 0.0001f)
        // 25–30% of a 1.5× long animation: the peak.
        assertTrue(at(800f).scale > 1.02f)
        assertTrue(at(800f).glow > 0.3f)
        assertEquals(0f, at(800f).lift, 0.0001f)
        // 75%: back to scale 1, no glow, fully lifted.
        assertEquals(1f, at(2250f).scale, 0.0001f)
        assertEquals(0f, at(2250f).glow, 0.0001f)
        assertEquals(1f, at(2250f).lift, 0.0001f)
        assertEquals(2250f, LyricsWordMotion.settleMs(WordMotionKind.GROW, 2000f, 1), 0.01f)
    }
}
