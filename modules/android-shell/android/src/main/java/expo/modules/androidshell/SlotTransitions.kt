package expo.modules.androidshell

import android.view.View
import android.view.animation.PathInterpolator
import expo.modules.playerchrome.StayFlight

/**
 * Material motion between route slots, laid out as one space: the three tabs sit side by side
 * (Inicio · Buscar · Biblioteca) so switching slides toward where the tab is; pages opened from
 * a tab (details, Playlists, Ajustes) come forward over it and go back the way they came.
 * A page opened from a cover stays put and lets the cover do the travelling (StayFlight), both ways.
 * The outgoing slot stays drawn (even after React removes it) until its exit finishes, and a
 * committed predictive-Back gesture is continued from wherever the finger left the page.
 */
internal class SlotTransitions(private val host: NavigationHostView) {
    var shownKey: String? = null
        private set
    private var shownDepth = 0
    private var shownTab: String? = null
    private var exiting: NavigationSlotView? = null
    private var exitingOnTop = false
    /** The page a Back gesture revealed; a commit arrives in the same frame the preview clears. */
    var revealed: String? = null

    fun isAnimating(key: String) = exiting?.entryKey == key
    fun elevation(key: String, active: Boolean) = when {
        isAnimating(key) -> if (exitingOnTop) 2f else 0f
        active -> 1f
        else -> 0f
    }

    /** [tab] is the active tab: changing it is a lateral move even when details were open. */
    fun settle(key: String, depth: Int, tab: String, animate: Boolean) {
        if (key == shownKey) return
        val fromDepth = shownDepth
        val previousTab = shownTab
        val lateral = shownTab != null && shownTab != tab
        val outgoing = host.slot(shownKey)
        shownKey = key; shownDepth = depth; shownTab = tab
        val incoming = host.slot(key) ?: return
        // Already on screen: it was the page revealed behind a predictive Back gesture.
        val previewed = key == revealed
        revealed = null
        finishExit()
        if (!animate || outgoing == null || outgoing === incoming) { reset(incoming); return }
        val width = host.width.toFloat().takeIf { it > 0f } ?: host.resources.displayMetrics.widthPixels.toFloat()
        exiting = outgoing
        host.content.startViewTransition(outgoing)
        when {
            !lateral && shownDepth > fromDepth -> {
                // Push: the new page glides in over the old one, which drifts back a little.
                val flying = StayFlight.pending
                if (flying) StayFlight.hold(host)
                exitingOnTop = false
                incoming.animate().cancel()
                incoming.alpha = 0f; incoming.translationX = if (flying) 0f else width * .1f; incoming.scaleX = 1f; incoming.scaleY = 1f
                incoming.animate().alpha(1f).translationX(0f).setDuration(340).setStartDelay(0)
                    .setInterpolator(DECELERATE).withLayer().start()
                outgoing.animate().translationX(if (flying) 0f else -width * .08f).setDuration(340).setStartDelay(0)
                    .setInterpolator(DECELERATE).withEndAction { endExit(outgoing) }.start()
            }
            !lateral && shownDepth < fromDepth -> {
                // Pop: the top page leaves on top, continuing a Back gesture in its own direction.
                exitingOnTop = true
                val side = if (outgoing.translationX < 0f) -1f else 1f
                val flying = StayFlight.home(outgoing, incoming, outgoing.scaleX)
                outgoing.animate().alpha(0f).translationX(if (flying) outgoing.translationX else side * width * .16f).setDuration(if (previewed) 200 else 240)
                    .setStartDelay(0).setInterpolator(ACCELERATE).withLayer().withEndAction { endExit(outgoing) }.start()
                incoming.animate().cancel()
                incoming.alpha = 1f; incoming.scaleX = 1f; incoming.scaleY = 1f
                if (!previewed && !flying) incoming.translationX = -width * .08f
                incoming.animate().translationX(0f).setDuration(320).setStartDelay(0).setInterpolator(DECELERATE).start()
            }
            else -> {
                val from = TABS.indexOf(previousTab); val to = TABS.indexOf(tab)
                if (from >= 0 && to >= 0) {
                    // Tabs side by side: both pages travel the same way, toward the chosen tab.
                    val dir = if (to > from) 1f else -1f
                    exitingOnTop = false
                    outgoing.animate().alpha(0f).translationX(-dir * width * .12f).setDuration(200).setStartDelay(0)
                        .setInterpolator(ACCELERATE).withLayer().withEndAction { endExit(outgoing) }.start()
                    incoming.animate().cancel()
                    incoming.alpha = 0f; incoming.translationX = dir * width * .12f; incoming.scaleX = 1f; incoming.scaleY = 1f
                    incoming.animate().alpha(1f).translationX(0f).setStartDelay(60).setDuration(320)
                        .setInterpolator(DECELERATE).withLayer().start()
                } else if (to < 0) {
                    // Playlists / Ajustes come forward over the tab that opened them.
                    exitingOnTop = false
                    outgoing.animate().alpha(.0f).scaleX(.96f).scaleY(.96f).setDuration(220).setStartDelay(0)
                        .setInterpolator(ACCELERATE).withLayer().withEndAction { endExit(outgoing) }.start()
                    incoming.animate().cancel()
                    incoming.translationX = 0f; incoming.alpha = 0f; incoming.scaleX = 1.04f; incoming.scaleY = 1.04f
                    incoming.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(40).setDuration(300)
                        .setInterpolator(DECELERATE).withLayer().start()
                } else {
                    // …and step back into it when a main tab is chosen again.
                    exitingOnTop = true
                    outgoing.animate().alpha(0f).scaleX(1.04f).scaleY(1.04f).setDuration(200).setStartDelay(0)
                        .setInterpolator(ACCELERATE).withLayer().withEndAction { endExit(outgoing) }.start()
                    incoming.animate().cancel()
                    incoming.translationX = 0f; incoming.alpha = 0f; incoming.scaleX = .96f; incoming.scaleY = .96f
                    incoming.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(40).setDuration(300)
                        .setInterpolator(DECELERATE).withLayer().start()
                }
            }
        }
    }

    /** A cancelled Back gesture eases the page back into place instead of snapping. */
    fun restore(slot: View, animate: Boolean) {
        if (!animate) { reset(slot); return }
        slot.animate().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(0)
            .setDuration(220).setInterpolator(DECELERATE).start()
    }

    fun finish() {
        finishExit()
        host.slot(shownKey)?.let { reset(it) }
    }

    private fun finishExit() { exiting?.let { it.animate().cancel(); endExit(it) } }
    private fun endExit(slot: NavigationSlotView) {
        if (exiting !== slot) return
        exiting = null
        host.updateVisibility()
        reset(slot)
        host.content.endViewTransition(slot)
    }
    private fun reset(view: View) {
        view.animate().setListener(null).cancel()
        view.alpha = 1f; view.translationX = 0f; view.scaleX = 1f; view.scaleY = 1f
    }

    private companion object {
        /** Left-to-right order of the tab bar; spatial direction comes from here. */
        val TABS = listOf("/", "/library", "/tidal", "/playlists", "/settings")
        val DECELERATE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        val ACCELERATE = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    }
}
