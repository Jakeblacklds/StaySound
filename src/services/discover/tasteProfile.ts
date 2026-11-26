import { create } from 'zustand';
import { createJSONStorage, persist } from 'zustand/middleware';
import { FileSystemStorage } from '../storage';
import { usePlayerStore } from '../../stores/playerStore';
import { useLibraryStore } from '../../stores/libraryStore';
import { useOnboardingStore } from '../../stores/onboardingStore';

/** A song counts as "listened" after this long; leaving earlier counts as a skip. */
const LISTENED_MS = 30_000;
/** Older listens fade: a play three weeks ago weighs half of one today. */
const HALF_LIFE_MS = 21 * 24 * 60 * 60 * 1000;

type ArtistScore = { name: string; score: number; updatedAt: number };

interface TasteState {
    artists: Record<string, ArtistScore>;
    /** Artists the listener said "No me interesa" to. */
    hidden: string[];
    record: (artist: string, delta: number) => void;
    hide: (artist: string) => void;
}

const keyOf = (name: string) => name.trim().toLocaleLowerCase();

function decayed(entry: ArtistScore, now: number) {
    return entry.score * Math.pow(0.5, (now - entry.updatedAt) / HALF_LIFE_MS);
}

export const useTasteProfile = create<TasteState>()(persist((set) => ({
    artists: {},
    hidden: [],
    record: (artist, delta) => set(state => {
        const key = keyOf(artist);
        if (!key) return state;
        const now = Date.now();
        const previous = state.artists[key];
        const score = Math.max(0, (previous ? decayed(previous, now) : 0) + delta);
        return { artists: { ...state.artists, [key]: { name: artist.trim(), score, updatedAt: now } } };
    }),
    hide: (artist) => set(state => ({ hidden: Array.from(new Set([...state.hidden, keyOf(artist)])) })),
}), {
    name: 'staysound-taste',
    storage: createJSONStorage(() => FileSystemStorage),
    partialize: ({ artists, hidden }) => ({ artists, hidden }) as unknown as TasteState,
}));

/** First credited artist: "Bad Bunny, Feid" → "Bad Bunny". */
export function primaryArtist(artist: string) {
    return artist.split(/,|&| feat\.? | ft\.? | x /i)[0]?.trim() ?? artist;
}

/**
 * Listens to the player: when the song changes, the one that just ended adds to its artist
 * if it played past 30 s and subtracts a little if it was skipped. Returns an unsubscribe.
 */
export function startTasteTracking(): () => void {
    let current: { id: string; artist: string } | null = null;
    let furthest = 0;
    return usePlayerStore.subscribe((next) => {
        const track = next.currentTrack;
        if (track && current && track.id === current.id) {
            furthest = Math.max(furthest, next.position);
            return;
        }
        if (current) {
            // position is milliseconds (playerStore.setPosition)
            useTasteProfile.getState().record(primaryArtist(current.artist), furthest >= LISTENED_MS ? 1 : -0.3);
        }
        current = track ? { id: track.id, artist: track.artist } : null;
        furthest = next.position;
    });
}

/**
 * The artists the listener cares about most, best first. Listening history leads; with
 * little history the library (by number of songs) and the artists picked at onboarding fill in.
 */
export function topArtists(limit: number): string[] {
    const now = Date.now();
    const { artists, hidden } = useTasteProfile.getState();
    const hiddenSet = new Set(hidden);
    const scores = new Map<string, { name: string; score: number }>();
    const add = (name: string, score: number) => {
        const key = keyOf(name);
        if (!key || hiddenSet.has(key)) return;
        const previous = scores.get(key);
        scores.set(key, { name: previous?.name ?? name.trim(), score: (previous?.score ?? 0) + score });
    };
    Object.values(artists).forEach(entry => add(entry.name, decayed(entry, now) * 3));
    useLibraryStore.getState().getAllArtists().forEach(artist => add(primaryArtist(artist.name), Math.log2(1 + artist.trackCount)));
    useOnboardingStore.getState().tasteArtists.forEach(artist => add(artist.name, 1.5));
    return Array.from(scores.values()).sort((a, b) => b.score - a.score).slice(0, limit).map(entry => entry.name);
}

export function isHiddenArtist(name: string) {
    return useTasteProfile.getState().hidden.includes(keyOf(name));
}

export function libraryArtistKeys(): Set<string> {
    return new Set(useLibraryStore.getState().getAllArtists().map(artist => keyOf(primaryArtist(artist.name))));
}
