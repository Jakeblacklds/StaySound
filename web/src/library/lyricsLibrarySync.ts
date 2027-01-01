/**
 * Saves the lyrics of the whole library in the background (desktop only), so
 * songs whose lyrics were never opened can still be read offline.
 *
 * One song at a time with a pause in between: these are free community
 * services, and a burst over a whole library would get the listener blocked.
 */

import type { Track } from '@staysound/types/audio';
import { useSyncExternalStore } from 'react';
import { getKaraokeTrackPath } from '../karaoke/karaokeDesktop';
import { listCachedLyricsKeys, readCachedLyrics, writeCachedLyrics } from '../storage/webLyricsCache';
import { findLyricsForTrack, getLyricsTrackKey, toCacheEntry } from './lyricsSources';

const ENABLED_KEY = 'staysound.lyricsSync';
const MISSES_KEY = 'staysound.lyricsSync.misses';
/** A song without lyrics today may get them later; ask again after this. */
const MISS_RETRY_MS = 30 * 24 * 60 * 60 * 1000;
/** Failures in a row that mean the network is down rather than one bad song. */
const MAX_FAILURES = 3;

export interface LyricsSyncTiming {
  startMs: number;
  betweenMs: number;
  offlineMs: number;
}

const DEFAULT_TIMING: LyricsSyncTiming = { startMs: 15_000, betweenMs: 4_000, offlineMs: 5 * 60_000 };

export interface LyricsSyncState {
  enabled: boolean;
  status: 'idle' | 'running' | 'offline';
  total: number;
  saved: number;
  /** Songs every provider was asked about and none had. */
  missing: number;
}

function readEnabled(): boolean {
  try { return window.localStorage.getItem(ENABLED_KEY) !== 'off'; } catch { return true; }
}

function readMisses(): Map<string, number> {
  try {
    const stored = JSON.parse(window.localStorage.getItem(MISSES_KEY) ?? '{}') as Record<string, number>;
    return new Map(Object.entries(stored).filter(([, at]) => Date.now() - at < MISS_RETRY_MS));
  } catch {
    return new Map();
  }
}

/** Local songs with enough metadata to search, once per lyrics key. */
function searchableTracks(tracks: Iterable<Track>): Map<string, Track> {
  const byKey = new Map<string, Track>();
  for (const track of tracks) {
    if (!track.title.trim() || !track.artist.trim() || /^(unknown|desconocido)/i.test(track.artist.trim())) continue;
    if (!getKaraokeTrackPath(track)) continue;
    const key = getLyricsTrackKey(track);
    if (!byKey.has(key)) byKey.set(key, track);
  }
  return byKey;
}

export class LyricsLibrarySync {
  private listeners = new Set<() => void>();

  private state: LyricsSyncState = {
    enabled: readEnabled(), status: 'idle', total: 0, saved: 0, missing: 0,
  };

  private library = new Map<string, Track>();

  private savedKeys = new Set<string>();

  private misses = readMisses();

  private running = false;

  /** Ends the current pause early. */
  private wake: (() => void) | null = null;

  constructor(private timing: LyricsSyncTiming = DEFAULT_TIMING) {}

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  getState = (): LyricsSyncState => this.state;

  setLibrary(tracks: Iterable<Track>): void {
    this.library = searchableTracks(tracks);
    this.publish();
    void this.run();
  }

  setEnabled(enabled: boolean): void {
    try { window.localStorage.setItem(ENABLED_KEY, enabled ? 'on' : 'off'); } catch { /* this session only */ }
    this.publish({ enabled });
    this.wake?.();
    void this.run();
  }

  private publish(patch: Partial<LyricsSyncState> = {}): void {
    let saved = 0;
    let missing = 0;
    for (const key of this.library.keys()) {
      if (this.savedKeys.has(key)) saved += 1;
      else if (this.misses.has(key)) missing += 1;
    }
    this.state = { ...this.state, total: this.library.size, saved, missing, ...patch };
    for (const listener of this.listeners) listener();
  }

  private pause(ms: number): Promise<void> {
    return new Promise(resolve => {
      const done = () => {
        clearTimeout(timer);
        window.removeEventListener('online', done);
        this.wake = null;
        resolve();
      };
      const timer = setTimeout(done, ms);
      window.addEventListener('online', done);
      this.wake = done;
    });
  }

  private nextTrack(skipped: Set<string>): [string, Track] | null {
    for (const entry of this.library) {
      if (!this.savedKeys.has(entry[0]) && !this.misses.has(entry[0]) && !skipped.has(entry[0])) return entry;
    }
    return null;
  }

  private async run(): Promise<void> {
    if (this.running || !this.state.enabled || this.library.size === 0) return;
    this.running = true;
    // Songs that failed go last, for one more try, so they never block the rest.
    const skipped = new Set<string>();
    let retried = false;
    let failures = 0;
    try {
      this.savedKeys = new Set(await listCachedLyricsKeys());
      this.publish();
      if (this.nextTrack(skipped)) await this.pause(this.timing.startMs);

      while (this.state.enabled) {
        const next = this.nextTrack(skipped);
        if (!next) {
          if (retried || skipped.size === 0) break;
          retried = true;
          skipped.clear();
          this.publish({ status: 'offline' });
          await this.pause(this.timing.offlineMs);
          continue;
        }
        if (navigator.onLine === false) {
          this.publish({ status: 'offline' });
          await this.pause(this.timing.offlineMs);
          continue;
        }
        if (this.state.status !== 'running') this.publish({ status: 'running' });

        const [key, track] = next;
        const outcome = await this.save(key, track);
        if (outcome === 'failed') {
          skipped.add(key);
          failures += 1;
          if (failures >= MAX_FAILURES) {
            failures = 0;
            this.publish({ status: 'offline' });
            await this.pause(this.timing.offlineMs);
            continue;
          }
        } else {
          failures = 0;
        }
        this.publish();
        if (outcome !== 'present' && this.state.enabled && this.nextTrack(skipped)) {
          await this.pause(this.timing.betweenMs);
        }
      }
    } finally {
      this.running = false;
      this.publish({ status: 'idle' });
    }
  }

  private async save(key: string, track: Track): Promise<'saved' | 'present' | 'missing' | 'failed'> {
    // The player may have saved it since the list was read.
    if (await readCachedLyrics(key)) {
      this.savedKeys.add(key);
      return 'present';
    }
    const { candidates, complete } = await findLyricsForTrack(track)
      .catch(() => ({ candidates: [], complete: false }));
    if (candidates.length > 0) {
      // Never replace what the player found, or the user picked, meanwhile.
      if (!await readCachedLyrics(key)) {
        await writeCachedLyrics(toCacheEntry(key, candidates, candidates[0].id, Date.now()));
      }
      this.savedKeys.add(key);
      return 'saved';
    }
    if (!complete) return 'failed';
    this.misses.set(key, Date.now());
    try {
      window.localStorage.setItem(MISSES_KEY, JSON.stringify(Object.fromEntries(this.misses)));
    } catch { /* asked again next launch */ }
    return 'missing';
  }
}

export const lyricsLibrarySync = new LyricsLibrarySync();

export function useLyricsLibrarySync(): LyricsSyncState {
  return useSyncExternalStore(lyricsLibrarySync.subscribe, lyricsLibrarySync.getState);
}
