export const MINI_HEIGHT = 66;
export const MINI_MARGIN = 0;
export const TAB_BAR_HEIGHT = 70;
// Shared Android dock geometry: navigation, mini controls and expanding shell.
export const ANDROID_DOCK_INSET = 20;
export const ANDROID_MINI_RADIUS = 24;
export const ANDROID_MINI_OFFSET = 4;
// Unfolded/tablet windows keep the dock at phone width, centred, instead of spanning the screen.
export const ANDROID_DOCK_MAX_WIDTH = 560;
export function androidDockSides(width: number, insets: { left: number; right: number }) {
    const left = Math.max(ANDROID_DOCK_INSET, insets.left + 8);
    const right = Math.max(ANDROID_DOCK_INSET, insets.right + 8);
    const spare = Math.max(0, width - left - right - ANDROID_DOCK_MAX_WIDTH) / 2;
    return { left: left + spare, right: right + spare };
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
