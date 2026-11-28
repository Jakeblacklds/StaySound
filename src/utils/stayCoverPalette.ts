import type { AlbumColors } from '../services/colorExtractor';
import { pickReadableColor } from './colorContrast';

/**
 * Mirrors modules/player-chrome StayCover.kt (same FNV-1a hash, mulberry32 stream, and 8 palettes)
 * so dynamic colors match the generated StaySound cover when a track has no album artwork.
 */
const PALETTES: readonly [string, string, string, string][] = [
    ['#D9472B', '#F2C14E', '#1C1C1C', '#F3EBDD'],
    ['#1F3B5A', '#E8DCC4', '#C8553D', '#0E1A26'],
    ['#2F4A3A', '#9BC4A5', '#F2E8CF', '#141A16'],
    ['#6B2D5C', '#F4B6C2', '#F0E3A0', '#1E0F1B'],
    ['#E9E4D8', '#1C1C1C', '#D9472B', '#B9B2A2'],
    ['#3C5BD8', '#84D2F6', '#F5F1E8', '#101A3D'],
    ['#E9A23B', '#B5452E', '#F0E3A0', '#2A1A12'],
    ['#0B0B0C', '#F4F4F5', '#8A8A8F', '#2A2A2D'],
];

function fnv1a(text: string): number {
    let h = 0x811c9dc5 | 0;
    for (const ch of text) {
        const cp = ch.codePointAt(0) ?? 0;
        h = Math.imul(h ^ cp, 16777619);
    }
    return h;
}

function drawTwo(seed: number): [number, number] {
    let a = (seed === 0 ? 1 : seed) | 0;
    const next = () => {
        a = (a + 0x6d2b79f5) | 0;
        let t = Math.imul(a ^ (a >>> 15), 1 | a);
        t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
    return [next(), next()];
}

function hexLuminance(hex: string): number {
    const clean = hex.replace('#', '');
    const n = parseInt(clean, 16);
    const channels = [(n >> 16) & 255, (n >> 8) & 255, n & 255].map(v => {
        const s = v / 255;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    });
    return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
}

/** Raw channel spread. Unlike HSL saturation it doesn't rate a pale cream as vivid. */
function hexChroma(hex: string): number {
    const n = parseInt(hex.slice(1), 16);
    const channels = [(n >> 16) & 255, (n >> 8) & 255, n & 255];
    return Math.max(...channels) - Math.min(...channels);
}

export function stayCoverSeed(title?: string, artist?: string): string {
    return `${title ?? ''}${artist ?? ''}`;
}

export function getStayCoverColors(seed: string): AlbumColors {
    const [r0, r1] = drawTwo(fnv1a(seed));
    const idx = Math.min(PALETTES.length - 1, Math.max(0, Math.floor(r0 * PALETTES.length)));
    const p = PALETTES[idx];
    const background = r1 < 0.5 ? p[0] : p[3];

    // p[1] and p[2] are painted by all five layouts, so the accent is always on the cover.
    // p[1] leads unless it is near-neutral (cream, ink) next to a clearly colored p[2].
    const swap = hexChroma(p[1]) < 40 && hexChroma(p[2]) >= 40;
    const primary = swap ? p[2] : p[1];
    const secondary = swap ? p[1] : p[2];

    const isDark = hexLuminance(background) < 0.179;
    const text = isDark ? '#FFFFFF' : '#0B0B0C';
    const onPrimary = pickReadableColor(primary, ['#FFFFFF', '#0B0B0C']);

    return {
        primary,
        secondary,
        background,
        text,
        onPrimary,
        onSurface: text,
        accent: primary,
        isDark,
    };
}
