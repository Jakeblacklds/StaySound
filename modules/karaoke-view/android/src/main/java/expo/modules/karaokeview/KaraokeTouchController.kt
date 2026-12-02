package expo.modules.karaokeview

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewParent
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

internal data class KaraokeTouchLayout(
    val marginLeft: Float,
    val lineHeight: Float,
    val backgroundLineHeight: Float,
    val density: Float,
)

internal class KaraokeTouchController {
    var scrollY: Float = 0f
    var targetScrollY: Float = 0f
    var isManualScrolling: Boolean = false
        private set
    // True between ACTION_DOWN and ACTION_UP/CANCEL — i.e. the finger is physically
    // on the glass. While this holds, manual scrolling must NEVER time out, otherwise
    // auto-scroll re-targets the active line and the damping spring fights the finger.
    var isTouching: Boolean = false
        private set

    private var manualScrollTimeoutNanos: Long = 0L
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var lastTouchY = 0f
    private var velocityTracker: VelocityTracker? = null
    // Fling speed in px per second; time-based so 60, 90 and 120 Hz screens coast alike.
    private var scrollVelocity = 0f
    private var lastFrameNanos = 0L
    private var isTap = true
    // A finger that lands on a coasting list only stops it; it must not seek.
    private var caughtFling = false
    private var seekOnTapEnabled = false
    // Scroll range that keeps the first and last line reachable at the anchor.
    private var minScrollY = Float.NEGATIVE_INFINITY
    private var maxScrollY = Float.POSITIVE_INFINITY

    // Fling physics: exponential decay per millisecond, close to a native list's coast.
    // Total travel ≈ v0 · tau, tau = -1 / ln(decay) ≈ 400 ms.
    private val flingDecayPerMs = 0.9975f
    private val flingStopSpeed = 20f                    // px/s below which the coast ends
    private val overscrollBrakeTauMs = 45f              // past an end the coast dies quickly
    private val minFlingSpeed: Float
    private val maxFlingSpeed: Float

    // Browse window before auto-scroll returns to the active line. It starts counting
    // once the list is at rest, so a long coast never gets yanked back mid-flight.
    private val manualScrollTimeoutNs = 5_000_000_000L
    private val tapSlopPx: Float

    constructor(density: Float) {
        tapSlopPx = 10f * density
        minFlingSpeed = 50f * density
        maxFlingSpeed = 8000f * density
    }

    fun setSeekOnTapEnabled(enabled: Boolean) {
        seekOnTapEnabled = enabled
    }

    fun setScrollBounds(min: Float, max: Float) {
        minScrollY = minOf(min, max)
        maxScrollY = max
    }

    /** Hands the scroll back to the song at once, e.g. when the progress bar takes over. */
    fun cancelManualScroll() {
        isManualScrolling = false
        scrollVelocity = 0f
    }

    private fun overscroll(y: Float) = when {
        y > maxScrollY -> y - maxScrollY
        y < minScrollY -> y - minScrollY
        else -> 0f
    }

    fun onFrame(nowNanos: Long) {
        val dtMs = if (lastFrameNanos == 0L) 16f
            else ((nowNanos - lastFrameNanos) / 1_000_000f).coerceIn(0f, 50f)
        lastFrameNanos = nowNanos

        if (!isManualScrolling || isTouching) {
            if (!isManualScrolling) scrollVelocity = 0f
            return
        }

        // Coast after release.
        if (scrollVelocity != 0f) {
            scrollY += scrollVelocity * dtMs / 1000f
            val beyond = overscroll(scrollY) != 0f
            scrollVelocity *= if (beyond) {
                exp(-dtMs / overscrollBrakeTauMs)
            } else {
                flingDecayPerMs.pow(dtMs)
            }
            if (abs(scrollVelocity) < flingStopSpeed) scrollVelocity = 0f
            targetScrollY = scrollY
            manualScrollTimeoutNanos = nowNanos + manualScrollTimeoutNs
        }

        // At rest past either end, the words ease back in instead of drifting off.
        if (scrollVelocity == 0f && overscroll(scrollY) != 0f) {
            targetScrollY = scrollY.coerceIn(minScrollY, maxScrollY)
        }

        // Browse window expires only once the list is at rest and the finger is lifted.
        if (scrollVelocity == 0f && nowNanos > manualScrollTimeoutNanos) {
            isManualScrolling = false
        }
    }

    fun dispatchTouchEvent(event: MotionEvent, parent: ViewParent?) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
    }

    fun onTouchEvent(
        event: MotionEvent,
        parent: ViewParent?,
        lines: List<LyricLine>,
        layout: KaraokeTouchLayout,
        invalidate: () -> Unit,
        onSeek: (Long) -> Unit,
    ): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = event.x
                touchStartY = event.y
                lastTouchY = event.y
                isTap = true
                isTouching = true
                caughtFling = isManualScrolling && abs(scrollVelocity) > minFlingSpeed
                scrollVelocity = 0f
                // Catching a list that is springing back from an edge holds it where it is.
                if (isManualScrolling) targetScrollY = scrollY

                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(event)

                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = abs(event.x - touchStartX)
                val dy = abs(event.y - touchStartY)

                if (dx > tapSlopPx || dy > tapSlopPx) {
                    isTap = false
                }

                if (!isTap) {
                    isManualScrolling = true
                    val deltaY = event.y - lastTouchY
                    // Beyond the first or last line the drag goes rubbery, like a list's edge.
                    scrollY += if (overscroll(scrollY + deltaY) != 0f) deltaY * 0.35f else deltaY
                    targetScrollY = scrollY
                    lastTouchY = event.y
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDrag = !isTap
                isTouching = false

                if (caughtFling && isTap) {
                    // The tap only stopped a coasting list: keep browsing from here.
                    scrollVelocity = 0f
                    isManualScrolling = true
                    manualScrollTimeoutNanos = System.nanoTime() + manualScrollTimeoutNs
                } else if (seekOnTapEnabled && isTap && event.actionMasked == MotionEvent.ACTION_UP) {
                    // Tap-to-seek: reset manual scroll so auto-scroll resumes
                    handleTap(
                        x = event.x,
                        y = event.y,
                        lines = lines,
                        layout = layout,
                        onSeek = onSeek,
                    )
                    scrollVelocity = 0f
                } else if (wasDrag) {
                    // Manual drag ended — compute fling velocity and set timeout
                    velocityTracker?.computeCurrentVelocity(1000, maxFlingSpeed)
                    val vy = if (event.actionMasked == MotionEvent.ACTION_UP) velocityTracker?.yVelocity ?: 0f else 0f
                    // Released past an end, the words spring back rather than fling further out.
                    val outward = (overscroll(scrollY) > 0f && vy > 0f) || (overscroll(scrollY) < 0f && vy < 0f)
                    scrollVelocity = if (abs(vy) >= minFlingSpeed && !outward) vy else 0f
                    lastFrameNanos = System.nanoTime()
                    isManualScrolling = true
                    manualScrollTimeoutNanos = System.nanoTime() + manualScrollTimeoutNs
                } else {
                    // No-op tap with seekOnTap disabled — keep auto-scroll active
                    scrollVelocity = 0f
                }

                velocityTracker?.recycle()
                velocityTracker = null
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }

        return false
    }

    private fun handleTap(
        x: Float,
        y: Float,
        lines: List<LyricLine>,
        layout: KaraokeTouchLayout,
        onSeek: (Long) -> Unit,
    ) {
        val contentY = y - scrollY

        for (line in lines) {
            val lineTop = line.y
            val lineBottom = line.y + line.totalHeight
            if (contentY < lineTop || contentY > lineBottom) continue

            var bestWord: LyricWord? = null
            var bestDistance = Float.MAX_VALUE

            fun evaluateWords(words: List<LyricWord>) {
                for (word in words) {
                    val rowHeight = if (word.isBackground) layout.backgroundLineHeight else layout.lineHeight
                    val left = layout.marginLeft + word.xOffset
                    val right = left + word.width
                    val top = line.y + word.yOffset
                    val bottom = top + rowHeight
                    if (contentY < top - rowHeight * 0.35f || contentY > bottom + rowHeight * 0.35f) continue

                    val dx = when {
                        x < left -> left - x
                        x > right -> x - right
                        else -> 0f
                    }
                    val dy = when {
                        contentY < top -> top - contentY
                        contentY > bottom -> contentY - bottom
                        else -> 0f
                    }
                    val distance = dx + dy * 0.9f
                    if (distance < bestDistance) {
                        bestDistance = distance
                        bestWord = word
                    }
                }
            }

            evaluateWords(line.words)
            evaluateWords(line.backgroundWords)

            val targetTime = if (bestWord != null && bestDistance <= 46f * layout.density) {
                bestWord!!.startMs
            } else {
                line.startMs
            }
            onSeek(targetTime)
            return
        }
    }
}
