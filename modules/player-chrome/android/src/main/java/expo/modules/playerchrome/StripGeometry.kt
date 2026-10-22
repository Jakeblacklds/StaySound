package expo.modules.playerchrome

/**
 * The right-edge strip of an unfolded foldable: four icon tabs stacked at the bottom, the compact mini player right above them.
 * All values are dp. Mirrored by ANDROID_STRIP_* in src/components/player/playerLayout.ts.
 */
object StripGeometry {
    const val WIDTH = 64f
    /** Gap between the strip and the screen edge (and the top/bottom safe areas). */
    const val EDGE = 8f
    const val TAB = 56f
    /** Padding above and below the stacked tabs. */
    const val PAD = 8f
    /** Compact mini: 48dp cover + 48dp play/pause, each in its own touch target. */
    const val MINI_HEIGHT = 116f
    /** Space kept between the strip and the screen content. */
    const val GAP = 6f
    /** Only an unfolded foldable (or tablet-wide window) gets the strip; same 600dp line as FullPlayerMotion.wide. */
    fun active(widthDp: Float) = widthDp >= 600f
    /** Width the screen content gives up on the right, past the system inset. */
    fun reserve(rightInset: Float) = rightInset + EDGE + WIDTH + GAP
}
