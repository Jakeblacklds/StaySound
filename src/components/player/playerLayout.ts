export const MINI_HEIGHT = 66;
export const MINI_MARGIN = 0;
export const TAB_BAR_HEIGHT = 70;
// Shared Android dock geometry: navigation, mini controls and expanding shell.
export const ANDROID_DOCK_INSET = 20;
export const ANDROID_MINI_RADIUS = MINI_HEIGHT / 2;
export const ANDROID_MINI_OFFSET = 6;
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
// Unfolded Android tab pages (usesAndroidRail): a capsule of icon tabs in the bottom-right corner, sized to its tabs, and the
// mini player as a round pill centred along the bottom. Pages keep the full width and scroll under both.
// Mirrors StripGeometry.kt in modules/player-chrome.
export const ANDROID_STRIP_WIDTH = 64;
export const ANDROID_STRIP_EDGE = 8;
export const ANDROID_STRIP_TAB = 56;
export const ANDROID_STRIP_PAD = 8;
export const ANDROID_STRIP_TABS = 4;
export const ANDROID_STRIP_HEIGHT = ANDROID_STRIP_TABS * ANDROID_STRIP_TAB + 2 * ANDROID_STRIP_PAD;
export const ANDROID_STRIP_GAP = 6;
export const ANDROID_TAB_PATHS: ReadonlySet<string> = new Set(['/', '/library', '/tidal', '/playlists']);
/** Unfolded, the mini is a phone-sized pill rather than a bar across the whole screen. */
export const ANDROID_STRIP_MINI_HEIGHT = 58;
export const ANDROID_STRIP_MINI_MAX_WIDTH = 420;
/** The collapsed mini beside the strip: a round pill centred on the screen, level with the strip's bottom tab, never under the strip. */
export function androidStripMini(width: number, insets: { left: number; right: number; bottom: number }) {
    const side = Math.max(ANDROID_DOCK_INSET, insets.left + 8);
    const right = insets.right + ANDROID_STRIP_EDGE + ANDROID_STRIP_WIDTH + ANDROID_STRIP_GAP;
    const pill = Math.max(0, Math.min(ANDROID_STRIP_MINI_MAX_WIDTH, width - side - right));
    const left = Math.max(side, Math.min((width - pill) / 2, width - right - pill));
    const height = ANDROID_STRIP_MINI_HEIGHT;
    // Centred on the bottom tab (its centre sits PAD + TAB/2 above the strip's bottom edge).
    const bottom = insets.bottom + ANDROID_STRIP_EDGE + ANDROID_STRIP_PAD + ANDROID_STRIP_TAB / 2 - height / 2;
    return { left, width: pill, bottom, height, radius: height / 2 };
}
// The mini's first entrance of a session (one linear progress t, 0..1 over MINI_INTRO_MS): a disc holding the cover
// rises out of the bottom edge, then opens sideways into the bar. Mirrors MiniIntro in FullPlayerMotion.kt, which
// moves the cover and reveals the title and controls on the same t.
export const MINI_INTRO_MS = 1000;
const clamp01 = (x: number) => { 'worklet'; return Math.min(1, Math.max(0, x)); };
/** The disc's climb into place (ease-out cubic over the first 42%). */
export function miniIntroRise(t: number) { 'worklet'; const x = clamp01(t / 0.42); return 1 - (1 - x) ** 3; }
/** The disc opening into the bar (ease-out quint from 34%). */
export function miniIntroWiden(t: number) { 'worklet'; const x = clamp01((t - 0.34) / 0.66); return 1 - (1 - x) ** 5; }
/** Bottom padding for a tab page: its own on a phone; unfolded, at least enough for the last row to clear the strip. */
export function androidTabPageBottom(width: number, base: number, bottomInset: number) {
    const own = base + bottomInset;
    return usesAndroidRail(width) ? Math.max(own, bottomInset + ANDROID_STRIP_EDGE + ANDROID_STRIP_HEIGHT + 16) : own;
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
