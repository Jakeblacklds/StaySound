package expo.modules.libraryview

import android.content.Context
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import expo.modules.playerchrome.StaySleeveView

/** A row under the finger: its record slides out to meet it while the row lifts a touch. */
internal class LibraryPressRow(context: Context, private val motionEnabled: () -> Boolean) : LinearLayout(context) {
    var sleeve: StaySleeveView? = null
    override fun setPressed(pressed: Boolean) {
        val changed = isPressed != pressed
        super.setPressed(pressed)
        if (!changed) return
        sleeve?.touched(pressed)
        animate().cancel()
        val lift = if (pressed && motionEnabled()) -2f * resources.displayMetrics.density else 0f
        if (!motionEnabled()) translationY = lift
        else animate().translationY(lift).alpha(1f).setDuration(if (pressed) 120L else 280L).setInterpolator(SETTLE).start()
    }
    fun resetMotion() { animate().cancel(); translationY = 0f; alpha = 1f }
    override fun onDetachedFromWindow() { resetMotion(); super.onDetachedFromWindow() }
    companion object { val SETTLE = PathInterpolator(.16f, 1f, .3f, 1f) }
}
