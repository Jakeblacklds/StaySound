package expo.modules.playerchrome

/**
 * The tab strip of an unfolded foldable: a capsule of four icon tabs in the bottom-right corner, sized to its tabs.
 * The mini player runs along the bottom to its left, so the two read as one L. Pages keep the full width and
 * scroll under both, like the phone dock. All values are dp. Mirrored by ANDROID_STRIP_* in
 * src/components/player/playerLayout.ts.
 */
object StripGeometry {
    const val WIDTH = 64f
    /** Gap between the strip and the screen edge (and the bottom safe area). */
    const val EDGE = 8f
    const val TAB = 56f
    const val TABS = 4
    /** Padding above and below the stacked tabs. */
    const val PAD = 8f
    const val HEIGHT = TABS * TAB + 2 * PAD
    /** Space between the strip and the mini player beside it. */
    const val GAP = 6f
    /** Only an unfolded foldable (or tablet-wide window) gets the strip; same 600dp line as FullPlayerMotion.wide. */
    fun active(widthDp: Float) = widthDp >= 600f
    /** How far the strip travels to leave past the right edge. */
    fun exit(rightInset: Float) = rightInset + EDGE + WIDTH + GAP
}
