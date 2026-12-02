package expo.modules.playerchrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TabGlyphMotionTest {
    private val beats = listOf(0f to .5f, .2f to .34f, 0f to .45f, .3f to .6f, .18f to .6f, .18f to .35f)

    @Test fun everyBeatRestsAtBothEndsSoTapsNeverJump() {
        beats.forEach { (start, duration) ->
            listOf(0f, 1f).forEach { f ->
                assertEquals(0f, TabBeats.hop(f, start, duration), 1e-6f)
                assertEquals(0f, TabBeats.wobble(f, start, duration), 1e-6f)
            }
        }
    }

    @Test fun hopRisesAndWobbleSwingsBothWays() {
        assertEquals(1f, TabBeats.hop(.25f, 0f, .5f), 1e-6f)
        val swing = (1..99).map { TabBeats.wobble(it / 100f, 0f, 1f) }
        assertTrue(swing.any { it > .3f } && swing.any { it < -.05f })
    }

    @Test fun dockPillRestsRoundAndOnlyGlowsWhileLanding() {
        assertEquals(1f, DockPill.thinning(40f, 40f, 2.6f), 1e-6f)
        assertEquals(1f - DockPill.THIN, DockPill.thinning(0f, 400f, 2.6f), 1e-6f)
        assertEquals(0f, DockPill.glow(0f), 1e-6f)
        assertEquals(0f, DockPill.glow(1f), 1e-6f)
        assertTrue(DockPill.glow(.5f) > .9f)
        // The end that leads must be the stiffer, or the pill would compress instead of stretch.
        assertTrue(DockPill.LEAD_STIFFNESS > DockPill.TRAIL_STIFFNESS)
    }
}
