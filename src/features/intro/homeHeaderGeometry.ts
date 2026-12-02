/**
 * Where Home's brand row sits, in dp from the top safe-area inset and the left edge.
 * The first-launch intro lands its disc and wordmark exactly here, so these numbers must
 * match HomeHeader in modules/home-view (HomeHeader.kt: BRAND_* constants).
 */
export const HOME_HEADER = {
    /** Vertical centre of the brand row, below the status bar inset. */
    rowCenterY: 8 + 22,
    discSize: 28,
    discCenterX: 16 + 14,
    /** Left edge of the "StaySound" wordmark. */
    wordX: 16 + 28 + 10,
    wordSize: 18,
} as const;
