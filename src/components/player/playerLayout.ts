export const MINI_HEIGHT = 66;
export const MINI_MARGIN = 0;
export const TAB_BAR_HEIGHT = 70;
// Shared Android dock geometry: navigation, mini controls and expanding shell.
export const ANDROID_DOCK_INSET = 20;
export const ANDROID_MINI_RADIUS = 24;
export const ANDROID_MINI_OFFSET = 4;
// Unfolded (the Fold's inner screen) and tablets: tabs move to a rail on the left edge and the
// mini player floats at phone width, centred in the content beside it.
export const ANDROID_RAIL_WIDTH = 84;
export const ANDROID_RAIL_INSET = 12;
export const ANDROID_DOCK_MAX_WIDTH = 560;
type SideInsets = { left: number; right: number };
export function usesAndroidRail(width: number) {
    return width >= 600;
}
/** Where screen content starts: right of the rail, or the window edge when the dock is at the bottom. */
export function androidContentLeft(width: number, insets: SideInsets) {
    return usesAndroidRail(width) ? insets.left + ANDROID_RAIL_INSET + ANDROID_RAIL_WIDTH : 0;
}
export function androidDockSides(width: number, insets: SideInsets) {
    const rail = androidContentLeft(width, insets);
    const left = Math.max(ANDROID_DOCK_INSET, insets.left + 8) + rail;
    const right = Math.max(ANDROID_DOCK_INSET, insets.right + 8);
    const spare = Math.max(0, width - left - right - ANDROID_DOCK_MAX_WIDTH) / 2;
    return { left: left + spare, right: right + spare };
}
/** The collapsed mini player's bottom edge: above the dock, or just above the gesture bar beside a rail. */
export function androidMiniBottom(width: number, bottomInset: number) {
    return usesAndroidRail(width) ? bottomInset + 16 : TAB_BAR_HEIGHT + bottomInset + ANDROID_MINI_OFFSET;
}
// Unfolded Android tab pages (usesAndroidRail): a strip on the right edge, icon tabs at the bottom, the compact mini right above
// them. Mirrors StripGeometry.kt in modules/player-chrome.
export const ANDROID_STRIP_WIDTH = 64;
export const ANDROID_STRIP_EDGE = 8;
export const ANDROID_STRIP_TAB = 56;
export const ANDROID_STRIP_PAD = 8;
export const ANDROID_STRIP_MINI_HEIGHT = 116;
export const ANDROID_STRIP_GAP = 6;
export const ANDROID_STRIP_TABS = 4;
export const ANDROID_TAB_PATHS: ReadonlySet<string> = new Set(['/', '/library', '/tidal', '/playlists']);
/** Width tab pages give up on the right so the strip never covers them. */
export function androidStripReserve(rightInset: number) {
    return rightInset + ANDROID_STRIP_EDGE + ANDROID_STRIP_WIDTH + ANDROID_STRIP_GAP;
}
/** The collapsed mini inside the strip, 4dp above the stacked tabs. */
export function androidStripMini(insets: { right: number; bottom: number }) {
    return {
        right: insets.right + ANDROID_STRIP_EDGE, width: ANDROID_STRIP_WIDTH, height: ANDROID_STRIP_MINI_HEIGHT,
        bottom: insets.bottom + ANDROID_STRIP_EDGE + ANDROID_STRIP_PAD + ANDROID_STRIP_TABS * ANDROID_STRIP_TAB + 4,
    };
}
export const TAB_BAR_FLOAT_OFFSET = 12;
export const MINI_GAP_FROM_TAB = 6;
export const DETAIL_HEIGHT = 78;
export const DETAIL_EXTRA_BOTTOM = 0;
export const MINI_ARTWORK_SIZE = 48;
export const MINI_ARTWORK_LEFT = 10;
export const BG_CROSSFADE_START = 0.75;
export const BG_CROSSFADE_END = 1.0;

export function isPlayerDetailRoute(pathname: string): boolean {
    return (
        pathname.startsWith('/album') ||
        pathname.startsWith('/artist') ||
        pathname.startsWith('/playlist/') ||
        pathname === '/playlist-create' ||
        pathname.startsWith('/tidal-album') ||
        pathname.startsWith('/tidal-artist') ||
        pathname.startsWith('/tidal-playlist')
    );
}
