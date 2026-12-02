package expo.modules.karaokeview

import android.os.SystemClock
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Free scrolling stays within the words: a drag past either end goes rubbery and eases back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class KaraokeTouchControllerTest {
    private val layout = KaraokeTouchLayout(marginLeft = 0f, lineHeight = 40f, backgroundLineHeight = 24f, density = 1f)

    private fun drag(controller: KaraokeTouchController, fromY: Float, toY: Float) {
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float, at: Long) {
            val event = MotionEvent.obtain(t, at, action, 100f, y, 0)
            controller.onTouchEvent(event, null, emptyList(), layout, {}, {})
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, fromY, t)
        val steps = 10
        for (i in 1..steps) send(MotionEvent.ACTION_MOVE, fromY + (toY - fromY) * i / steps, t + i * 16L)
        // Hold still before lifting so the release carries no fling.
        send(MotionEvent.ACTION_MOVE, toY, t + 400L)
        send(MotionEvent.ACTION_UP, toY, t + 420L)
    }

    @Test fun `a drag inside the words moves them one to one`() {
        val controller = KaraokeTouchController(1f).apply { setScrollBounds(min = -1000f, max = 0f) }
        drag(controller, 400f, 200f)
        assertEquals(-200f, controller.scrollY, 0.5f)
        assertTrue(controller.isManualScrolling)
    }

    @Test fun `pulling past the first line resists and springs back once released`() {
        val controller = KaraokeTouchController(1f).apply { setScrollBounds(min = -1000f, max = 0f) }
        drag(controller, 200f, 500f)
        assertTrue("rubbery: less than the 300px the finger moved", controller.scrollY in 1f..150f)
        controller.onFrame(System.nanoTime())
        assertEquals(0f, controller.targetScrollY, 0.01f)
    }

    @Test fun `the progress bar takes the scroll back at once`() {
        val controller = KaraokeTouchController(1f).apply { setScrollBounds(min = -1000f, max = 0f) }
        drag(controller, 400f, 300f)
        controller.cancelManualScroll()
        assertFalse(controller.isManualScrolling)
    }

    private fun flick(controller: KaraokeTouchController, fromY: Float, toY: Float, onSeek: (Long) -> Unit = {}) {
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float, at: Long) {
            val event = MotionEvent.obtain(t, at, action, 100f, y, 0)
            controller.onTouchEvent(event, null, emptyList(), layout, {}, onSeek)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, fromY, t)
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, fromY + (toY - fromY) * i / 6, t + i * 8L)
        send(MotionEvent.ACTION_UP, toY, t + 56L)
    }

    private fun runFrames(controller: KaraokeTouchController, frames: Int, frameMs: Long = 8L): Long {
        var now = System.nanoTime()
        repeat(frames) { now += frameMs * 1_000_000L; controller.onFrame(now) }
        return now
    }

    @Test fun `a flick keeps coasting after the finger lifts`() {
        val controller = KaraokeTouchController(1f).apply { setScrollBounds(min = -100_000f, max = 0f) }
        flick(controller, 600f, 300f)
        val atRelease = controller.scrollY
        runFrames(controller, 30)
        assertTrue("coasted past the release point", controller.scrollY < atRelease - 100f)
        assertTrue("still browsing while it coasts", controller.isManualScrolling)
    }

    @Test fun `the coast is the same at 60 and 120 Hz`() {
        val a = KaraokeTouchController(1f).apply { setScrollBounds(min = -100_000f, max = 0f) }
        val b = KaraokeTouchController(1f).apply { setScrollBounds(min = -100_000f, max = 0f) }
        flick(a, 600f, 300f); flick(b, 600f, 300f)
        runFrames(a, 120, 16L); runFrames(b, 240, 8L)
        assertEquals(a.scrollY, b.scrollY, 40f)
    }

    @Test fun `a tap on a coasting list stops it without seeking`() {
        val controller = KaraokeTouchController(1f).apply {
            setScrollBounds(min = -100_000f, max = 0f)
            setSeekOnTapEnabled(true)
        }
        flick(controller, 600f, 300f)
        runFrames(controller, 5)
        var seeked = false
        val t = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(t, t + 30, action, 100f, 300f, 0)
            controller.onTouchEvent(event, null, emptyList(), layout, {}, { seeked = true })
            event.recycle()
        }
        val stopped = controller.scrollY
        runFrames(controller, 20)
        assertFalse(seeked)
        assertEquals(stopped, controller.scrollY, 0.01f)
    }
}
