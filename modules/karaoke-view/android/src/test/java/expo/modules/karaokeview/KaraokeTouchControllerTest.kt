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
}
