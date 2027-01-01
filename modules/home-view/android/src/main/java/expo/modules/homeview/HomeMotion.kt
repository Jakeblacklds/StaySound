package expo.modules.homeview

import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import expo.modules.playerchrome.StaySleeveView

internal object HomePressMotion { val SETTLE = PathInterpolator(.16f, 1f, .3f, 1f) }

/** Under the finger the record slides out and the card lifts; it never shrinks away. */
internal class HomePressFrame(private val style: HomeStyle) : FrameLayout(style.context) {
    var sleeve: StaySleeveView? = null
    override fun setPressed(pressed: Boolean) {
        val changed = isPressed != pressed
        super.setPressed(pressed)
        if (!changed) return
        sleeve?.touched(pressed)
        val rise = if (pressed) -style.dpF(3f) else 0f
        if (style.motionEnabled) animate().translationY(rise).setDuration(if (pressed) 120L else 280L).setInterpolator(HomePressMotion.SETTLE).start() else translationY = rise
    }
    override fun onDetachedFromWindow() { animate().cancel(); translationY = 0f; super.onDetachedFromWindow() }
}
