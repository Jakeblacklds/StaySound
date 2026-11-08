import {
  createCanonicalLyricsKey,
  forceRefreshLyrics as nativeForceRefreshLyrics,
  getLyrics as nativeGetLyrics,
  normalizeLyricsKeyPart,
} from 'karaoke-view';
import type { KaraokeLyricsJSON } from '../types';
import { appleWordLyricsService, type AppleWordLyricsOption } from './appleWordLyricsService';
import { lrcLibService } from './lrcLibService';
import {
  DEFAULT_LYRICS_SOURCE_IDS,
  getLyricsSourceMeta,
  type LyricsSourceId,
  sanitizeLyricsSourceIds,
} from './lyricsSources';
import { FileSystemStorage } from './storage';

export interface LyricsPayload extends KaraokeLyricsJSON { }
export interface AppleWordLyricsCandidate {
  id: string;
  label: string;
  source: 'lrc-red' | 'binimum' | 'kpoe' | 'lrclib';
  sourceId: LyricsSourceId;
  providerLabel: string;
  wordLevel: boolean;
  payload: LyricsPayload;
  lyricsUrl?: string;
  timingType?: string;
  trackName?: string;
  artistName?: string;
  albumName?: string;
  durationSec?: number;
  isExactMatch: boolean;
}

/** Lyrics that travel with a song passed to another StaySound nearby. */
export interface SharedLyrics {
  options: AppleWordLyricsCandidate[];
  attemptedSources: LyricsSourceId[];
  lrc: LyricsPayload | null;
}

type AppleWordLyricsCachePayload = {
  options: AppleWordLyricsCandidate[];
  /** Which sources were queried when this entry was written (for cache invalidation). */
  attemptedSources?: LyricsSourceId[];
  /** Epoch ms when this entry was written (used to expire negative/empty results). */
  savedAt?: number;
};

class LyricsRepositoryService {
  // v5/v3 invalidate line-only misses from lookups with all featured artists;
  // apple v6 re-reads word lyrics so they carry duet sides and translations.
  private readonly APPLE_CACHE_PREFIX = 'apple-word-cache-v6';
  private readonly TRACK_APPLE_CACHE_PREFIX = 'apple-word-track-cache-v6';
  private readonly LRC_CACHE_PREFIX = 'lrc-lib-cache-v3';
  private readonly TRACK_LRC_CACHE_PREFIX = 'lrc-lib-track-cache-v3';
  // How long a "we tried and Apple/KPoe had nothing" result is trusted before re-checking.
  // Kept short (5 minutes) because the word service swallows network errors as empty results,
  // so a transient failure could otherwise suppress lyrics for too long.
  private readonly NEGATIVE_CACHE_TTL_MS = 5 * 60 * 1000;

  private cleanCacheMetadata(value: string): string {
    return value
      .replace(/\s*[\(\[].*?[\)\]]/g, '')
      .replace(/\s*-\s*(Remastered|Original Mix|Single Version|Edit|Mix|Radio|Official|Lyric|Video).*$/gi, '')
      .replace(/\s+/g, ' ')
      .trim();
  }

  private getLrcCacheKeyForCanonical(canonical: string): string {
    return `${this.LRC_CACHE_PREFIX}-${encodeURIComponent(canonical)}`;
  }

  private getAppleCacheKeyForCanonical(canonical: string): string {
    return `${this.APPLE_CACHE_PREFIX}-${encodeURIComponent(canonical)}`;
  }

  private getTrackLrcCacheKey(trackId: string): string {
    return `${this.TRACK_LRC_CACHE_PREFIX}-${encodeURIComponent(trackId.trim())}`;
  }

  private getTrackAppleCacheKey(trackId: string): string {
    return `${this.TRACK_APPLE_CACHE_PREFIX}-${encodeURIComponent(trackId.trim())}`;
  }

  private getLrcCacheCandidateKeys(songTitle: string, artist: string): string[] {
    const candidates = new Set<string>();
    const titleVariants = [songTitle, this.cleanCacheMetadata(songTitle)].filter(Boolean);
    const artistVariants = [artist, this.cleanCacheMetadata(artist)].filter(Boolean);

    for (const title of titleVariants) {
      for (const artistName of artistVariants) {
        const canonical = this.canonicalKey(title, artistName);
        candidates.add(this.getLrcCacheKeyForCanonical(canonical));
      }
    }

    return [...candidates];
  }

  private getAppleCacheCandidateKeys(songTitle: string, artist: string): string[] {
    const candidates = new Set<string>();
    const titleVariants = [songTitle, this.cleanCacheMetadata(songTitle)].filter(Boolean);
    const artistVariants = [artist, this.cleanCacheMetadata(artist)].filter(Boolean);

    for (const title of titleVariants) {
      for (const artistName of artistVariants) {
        const canonical = this.canonicalKey(title, artistName);
        candidates.add(this.getAppleCacheKeyForCanonical(canonical));
      }
    }

    return [...candidates];
  }

  private hasLyrics(payload: KaraokeLyricsJSON | null | undefined): payload is KaraokeLyricsJSON {
    return Boolean(payload && Array.isArray(payload.lyrics) && payload.lyrics.length > 0);
  }

  private toAppleCandidate(option: AppleWordLyricsOption): AppleWordLyricsCandidate | null {
    if (!this.hasLyrics(option.payload)) return null;
    return {
      id: option.id,
      label: option.label,
      source: option.source,
      sourceId: option.sourceId,
      providerLabel: option.providerLabel,
      wordLevel: option.wordLevel,
      payload: option.payload as LyricsPayload,
      lyricsUrl: option.lyricsUrl,
      timingType: option.timingType,
      trackName: option.trackName,
      artistName: option.artistName,
      albumName: option.albumName,
      durationSec: option.durationSec,
      isExactMatch: option.isExactMatch,
    };
  }

  private hasWordLevelPayload(payload: KaraokeLyricsJSON | null | undefined): boolean {
    const lyrics = payload?.lyrics;
    if (!Array.isArray(lyrics) || lyrics.length === 0) return false;
    return lyrics.some(word => word.n !== true);
  }

  /** Backfill provider fields onto candidates written before multi-source existed. */
  private hydrateCachedOption(option: AppleWordLyricsCandidate): AppleWordLyricsCandidate {
    const sourceId: LyricsSourceId = option.sourceId
      ?? (option.source === 'kpoe' ? 'lyricsplus' : option.source === 'lrclib' ? 'lrclib' : 'apple');
    const meta = getLyricsSourceMeta(sourceId);
    return {
      ...option,
      sourceId,
      providerLabel: option.providerLabel ?? meta?.label ?? sourceId,
      wordLevel: typeof option.wordLevel === 'boolean' ? option.wordLevel : this.hasWordLevelPayload(option.payload),
    };
  }

  private normalizeCachedAppleOptions(rawValue: string): { options: AppleWordLyricsCandidate[]; attemptedSources: LyricsSourceId[] | null; savedAt: number | null } {
    try {
      const parsed = JSON.parse(rawValue) as AppleWordLyricsCachePayload | LyricsPayload;
      if (Array.isArray((parsed as AppleWordLyricsCachePayload).options)) {
        const payload = parsed as AppleWordLyricsCachePayload;
        const options = payload.options
          .filter(option => this.hasLyrics(option?.payload) && typeof option.isExactMatch === 'boolean')
          .map(option => this.hydrateCachedOption(option));
        const attemptedSources = Array.isArray(payload.attemptedSources)
          ? sanitizeLyricsSourceIds(payload.attemptedSources)
          : null;
        const savedAt = typeof payload.savedAt === 'number' ? payload.savedAt : null;
        return { options, attemptedSources, savedAt };
      }

      if (this.hasLyrics(parsed as LyricsPayload)) {
        return {
          options: [this.hydrateCachedOption({
            id: 'legacy-1',
            label: 'Opción 1',
            source: 'binimum',
            sourceId: 'apple',
            providerLabel: 'Apple Music',
            wordLevel: this.hasWordLevelPayload(parsed as LyricsPayload),
            payload: parsed as LyricsPayload,
            isExactMatch: false,
          })],
          attemptedSources: null,
          savedAt: null,
        };
      }
    } catch {
      return { options: [], attemptedSources: null, savedAt: null };
    }

    return { options: [], attemptedSources: null, savedAt: null };
  }

  /**
   * True when we already queried Apple/KPoe for this track recently and got nothing, so
   * there's no point hammering the network again on every replay. Expires after the TTL.
   */
  private async hasFreshEmptyAppleAttempt(songTitle: string, artist: string, trackId: string | undefined, requiredServiceSources: LyricsSourceId[]): Promise<boolean> {
    const required = requiredServiceSources;

    const isFreshNegative = (raw: string | null): boolean => {
      if (!raw) return false;
      const parsed = this.normalizeCachedAppleOptions(raw);
      if (parsed.options.length > 0) return false; // positive entry, not a negative marker
      if (!parsed.attemptedSources || parsed.savedAt == null) return false;
      if (Date.now() - parsed.savedAt > this.NEGATIVE_CACHE_TTL_MS) return false;
      const attempted = new Set(parsed.attemptedSources);
      return required.every(source => attempted.has(source));
    };

    if (trackId?.trim()) {
      if (isFreshNegative(await FileSystemStorage.getItem(this.getTrackAppleCacheKey(trackId)))) {
        return true;
      }
    }
    for (const cacheKey of this.getAppleCacheCandidateKeys(songTitle, artist)) {
      if (isFreshNegative(await FileSystemStorage.getItem(cacheKey))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns cached candidates. When `requiredSources` is provided, the cache only
   * counts as a hit if every requested source was already attempted — otherwise we
   * report a miss so newly-enabled sources get fetched. Returned options are then
   * filtered to the requested sources.
   */
  async getCachedAppleWordLyricsOptions(songTitle: string, artist: string, trackId?: string, requiredSources?: LyricsSourceId[]): Promise<AppleWordLyricsCandidate[]> {
    if (!songTitle.trim() || !artist.trim()) return [];

    // Include LRCLIB word candidates in coverage and source filtering.
    const requiredList: LyricsSourceId[] | null = requiredSources
      ? sanitizeLyricsSourceIds(requiredSources)
      : null;
    const required = requiredList && requiredList.length > 0 ? requiredList : null;

    const accept = (parsed: { options: AppleWordLyricsCandidate[]; attemptedSources: LyricsSourceId[] | null }): AppleWordLyricsCandidate[] | null => {
      if (parsed.options.length === 0) return null;
      if (!required) return parsed.options;

      // Miss when we can't prove every requested source was tried (forces refetch).
      if (!parsed.attemptedSources) return null;
      const attempted = new Set(parsed.attemptedSources);
      if (!required.every(source => attempted.has(source))) return null;

      const requestedSet = new Set(required);
      const filtered = parsed.options.filter(option => requestedSet.has(option.sourceId));
      return filtered.length > 0 ? filtered : null;
    };

    if (trackId?.trim()) {
      const trackCacheKey = this.getTrackAppleCacheKey(trackId);
      const trackRaw = await FileSystemStorage.getItem(trackCacheKey);
      if (trackRaw) {
        const result = accept(this.normalizeCachedAppleOptions(trackRaw));
        if (result) {
          console.log('[LyricsRepository] Apple track cache hit:', trackCacheKey, result.length);
          return result;
        }
      }
    }

    for (const cacheKey of this.getAppleCacheCandidateKeys(songTitle, artist)) {
      const raw = await FileSystemStorage.getItem(cacheKey);
      if (!raw) continue;

      const result = accept(this.normalizeCachedAppleOptions(raw));
      if (result) {
        console.log('[LyricsRepository] Apple cache hit:', cacheKey, result.length);
        return result;
      }
    }

    return [];
  }

  async getCachedLrcLibLyrics(songTitle: string, artist: string, trackId?: string): Promise<LyricsPayload | null> {
    if (!songTitle.trim() || !artist.trim()) return null;

    if (trackId?.trim()) {
      const trackCacheKey = this.getTrackLrcCacheKey(trackId);
      const trackRaw = await FileSystemStorage.getItem(trackCacheKey);
      if (trackRaw) {
        try {
          const parsed = JSON.parse(trackRaw) as LyricsPayload;
          if (this.hasLyrics(parsed)) {
            console.log('[LyricsRepository] LRC track cache hit:', trackCacheKey);
            return parsed;
          }
        } catch {
          // Fall through to canonical cache keys
        }
      }
    }

    for (const cacheKey of this.getLrcCacheCandidateKeys(songTitle, artist)) {
      const raw = await FileSystemStorage.getItem(cacheKey);
      if (!raw) continue;

      try {
        const parsed = JSON.parse(raw) as LyricsPayload;
        if (this.hasLyrics(parsed)) {
          console.log('[LyricsRepository] LRC cache hit:', cacheKey);
          return parsed;
        }
      } catch {
        continue;
      }
    }

    return null;
  }

  private async saveCachedAppleWordLyricsOptions(songTitle: string, artist: string, options: AppleWordLyricsCandidate[], attemptedSources: LyricsSourceId[], trackId?: string): Promise<void> {
    const safeOptions = options.filter(option => this.hasLyrics(option.payload));
    // Persist even with zero results (a TTL'd negative marker) so we remember we already
    // tried Apple/KPoe and stop re-hitting the network for LRC-only songs on every replay.
    const serialized = JSON.stringify({ options: safeOptions, attemptedSources, savedAt: Date.now() });

    if (trackId?.trim()) {
      const trackCacheKey = this.getTrackAppleCacheKey(trackId);
      await FileSystemStorage.setItem(trackCacheKey, serialized);
      console.log('[LyricsRepository] Apple track cache saved:', trackCacheKey, safeOptions.length);
    }
    for (const cacheKey of this.getAppleCacheCandidateKeys(songTitle, artist)) {
      await FileSystemStorage.setItem(cacheKey, serialized);
      console.log('[LyricsRepository] Apple cache saved:', cacheKey, safeOptions.length);
    }
  }

  private async saveCachedLrcLibLyrics(songTitle: string, artist: string, payload: LyricsPayload, trackId?: string): Promise<void> {
    if (!this.hasLyrics(payload)) return;
    if (trackId?.trim()) {
      const trackCacheKey = this.getTrackLrcCacheKey(trackId);
      await FileSystemStorage.setItem(trackCacheKey, JSON.stringify(payload));
      console.log('[LyricsRepository] LRC track cache saved:', trackCacheKey);
    }
    for (const cacheKey of this.getLrcCacheCandidateKeys(songTitle, artist)) {
      await FileSystemStorage.setItem(cacheKey, JSON.stringify(payload));
      console.log('[LyricsRepository] LRC cache saved:', cacheKey);
    }
  }

  /** What this phone already has cached for a track, to travel with it when it is passed nearby. */
  async exportSharedLyrics(songTitle: string, artist: string, trackId?: string): Promise<SharedLyrics> {
    const [options, lrc] = await Promise.all([
      this.getCachedAppleWordLyricsOptions(songTitle, artist, trackId),
      this.getCachedLrcLibLyrics(songTitle, artist, trackId),
    ]);
    let attemptedSources: LyricsSourceId[] = [];
    for (const key of [...(trackId?.trim() ? [this.getTrackAppleCacheKey(trackId)] : []), ...this.getAppleCacheCandidateKeys(songTitle, artist)]) {
      const raw = await FileSystemStorage.getItem(key);
      const parsed = raw ? this.normalizeCachedAppleOptions(raw) : null;
      if (parsed?.options.length) { attemptedSources = parsed.attemptedSources ?? []; break; }
    }
    return {
      options,
      attemptedSources,
      lrc,
    };
  }

  /** Seeds the caches for a track received nearby, so it opens with the sender's lyrics and no lookup. */
  async importSharedLyrics(songTitle: string, artist: string, trackId: string, shared: Partial<SharedLyrics> | null | undefined): Promise<void> {
    if (!shared || !songTitle.trim() || !artist.trim()) return;
    const options = (Array.isArray(shared.options) ? shared.options : [])
      .filter(option => option && typeof option.id === 'string' && getLyricsSourceMeta(option.sourceId) && this.hasLyrics(option.payload))
      .map(option => this.hydrateCachedOption({ ...option, isExactMatch: option.isExactMatch === true }));
    if (options.length > 0) {
      const attempted = sanitizeLyricsSourceIds([...(shared.attemptedSources ?? []), ...options.map(option => option.sourceId)]);
      await this.saveCachedAppleWordLyricsOptions(songTitle, artist, options, attempted, trackId);
    }
    if (shared.lrc && this.hasLyrics(shared.lrc)) await this.saveCachedLrcLibLyrics(songTitle, artist, shared.lrc, trackId);
  }

  canonicalKey(songTitle: string, artist: string): string {
    return createCanonicalLyricsKey(songTitle, artist);
  }

  normalize(value: string): string {
    return normalizeLyricsKeyPart(value);
  }

  async getLyrics(songTitle: string, artist: string): Promise<LyricsPayload | null> {
    if (!songTitle.trim() || !artist.trim()) return null;

    try {
      const result = await nativeGetLyrics(songTitle, artist);
      return result?.payload ?? null;
    } catch {
      return null;
    }
  }

  async getAppleWordLyrics(songTitle: string, artist: string, album?: string, durationSec?: number, trackId?: string, isrc?: string, sources?: LyricsSourceId[]): Promise<LyricsPayload | null> {
    const options = await this.getAppleWordLyricsOptions(songTitle, artist, album, durationSec, trackId, isrc, sources);
    return options[0]?.payload ?? null;
  }

  /**
   * Wipes every cached Apple/KPoe and LRCLIB entry for a track (track-id key + all
   * canonical title/artist keys, including the negative markers) so the next lookup is a
   * genuine fresh network search. Used by the "buscar de nuevo" action.
   */
  async clearTrackLyricsCache(songTitle: string, artist: string, trackId?: string): Promise<void> {
    const keys = new Set<string>();
    if (trackId?.trim()) {
      keys.add(this.getTrackAppleCacheKey(trackId));
      keys.add(this.getTrackLrcCacheKey(trackId));
    }
    for (const key of this.getAppleCacheCandidateKeys(songTitle, artist)) keys.add(key);
    for (const key of this.getLrcCacheCandidateKeys(songTitle, artist)) keys.add(key);

    await Promise.all([...keys].map(key => FileSystemStorage.removeItem(key).catch(() => { })));
    console.log('[LyricsRepository] Cleared lyrics cache for:', songTitle, '/', artist, `(${keys.size} keys)`);
  }

  /**
   * Aggregated lyrics candidates — one (or more) per enabled source. Apple/KPoe come
   * from the word service; LRCLIB is fetched here so it joins the same picker. The
   * resulting set is cached together with which sources were attempted.
   */
  async getAppleWordLyricsOptions(songTitle: string, artist: string, album?: string, durationSec?: number, trackId?: string, isrc?: string, sources?: LyricsSourceId[]): Promise<AppleWordLyricsCandidate[]> {
    if (!songTitle.trim() || !artist.trim()) return [];

    const enabledSources = sources ? sanitizeLyricsSourceIds(sources) : [...DEFAULT_LYRICS_SOURCE_IDS];

    const cached = await this.getCachedAppleWordLyricsOptions(songTitle, artist, trackId, enabledSources);
    if (cached.length > 0) {
      return cached;
    }

    // Keep lrc.red first, but include contributed LRCLIB words in the picker.
    const serviceSources = enabledSources;
    if (serviceSources.length === 0) return [];

    // Skip the network if we recently tried these exact sources and got nothing — this is
    // what stops LRC-only songs from "reloading" on every replay. Expires after the TTL.
    if (await this.hasFreshEmptyAppleAttempt(songTitle, artist, trackId, serviceSources)) {
      console.log('[LyricsRepository] Apple/KPoe recently empty, skipping network:', songTitle, '/', artist);
      return [];
    }

    const options: AppleWordLyricsCandidate[] = [];
    let fetchFailed = false;
    let lrclibAnswered = true;
    try {
      // Desktop searches these independently. A lrc.red hit must not hide a
      // user's LRCLIB contribution; preserve both while keeping lrc.red first.
      const [lrcRedOptions, lrclib] = await Promise.all([
        enabledSources.includes('lrc-red')
          ? appleWordLyricsService.searchWordLyricsOptions(songTitle, artist, album, durationSec, isrc, ['lrc-red'])
          : Promise.resolve([]),
        enabledSources.includes('lrclib')
          ? this.lookupLrcLib(songTitle, artist, durationSec, trackId, album, true)
          : Promise.resolve({ payload: null, complete: true }),
      ]);
      lrclibAnswered = lrclib.complete;
      const lrclibPayload = lrclib.payload;
      for (const option of lrcRedOptions) {
        const candidate = this.toAppleCandidate(option);
        if (candidate) options.push(candidate);
      }
      if (lrclibPayload && this.hasWordLevelPayload(lrclibPayload)) {
        options.push({
          id: 'lrclib-word', label: 'LRCLIB', source: 'lrclib', sourceId: 'lrclib',
          providerLabel: 'LRCLIB', wordLevel: true, payload: lrclibPayload,
          timingType: 'word', trackName: songTitle, artistName: artist,
          albumName: album, durationSec, isExactMatch: true,
        });
      }
      const remaining = enabledSources.filter(source => source !== 'lrclib' && source !== 'lrc-red');
      if (!options.length && remaining.length) {
        const result = await appleWordLyricsService.searchWordLyricsOptions(songTitle, artist, album, durationSec, isrc, remaining);
        for (const option of result) {
          const candidate = this.toAppleCandidate(option);
          if (candidate) options.push(candidate);
        }
      }
    } catch (error) {
      fetchFailed = true;
      console.warn('[LyricsRepository] Apple/KPoe lyrics failed:', error);
    }

    // Persist results, and also persist a negative marker on a clean "nothing found" run.
    // A thrown/failed fetch is NOT cached, so transient errors keep retrying next time.
    // Neither is an unanswered LRCLIB: it stays out of the attempted sources until it replies.
    if (options.length > 0 || (!fetchFailed && lrclibAnswered)) {
      const attempted = lrclibAnswered ? serviceSources : serviceSources.filter(source => source !== 'lrclib');
      await this.saveCachedAppleWordLyricsOptions(songTitle, artist, options, attempted, trackId);
    }
    return options;
  }

  /**
   * Every lyric the sources returned, best first, so the first entry can be shown without
   * asking: exact word timing, exact line timing, LRCLIB line timing, the older native cache,
   * then candidates that matched a different recording. Nothing is dropped; the listener
   * can still switch to any of them from the lyrics settings.
   */
  rankLyricsChoices(
    appleOptions: AppleWordLyricsCandidate[],
    lrcLib: LyricsPayload | null | undefined,
    legacy: LyricsPayload | null | undefined,
    meta: { title: string; artist: string; album?: string; durationSec?: number },
  ): AppleWordLyricsCandidate[] {
    const entries: Array<{ rank: number; candidate: AppleWordLyricsCandidate }> = [];
    for (const candidate of appleOptions) {
      if (!this.hasLyrics(candidate.payload)) continue;
      const base = candidate.isExactMatch ? 0 : 3;
      entries.push({ rank: base + (candidate.wordLevel ? 0 : 1), candidate });
    }
    const fallback = (id: string, label: string, payload: LyricsPayload, rank: number) => {
      if (entries.some(entry => entry.candidate.payload === payload)) return;
      entries.push({
        rank,
        candidate: {
          id, label, source: 'lrclib', sourceId: 'lrclib', providerLabel: label,
          wordLevel: this.hasWordLevelPayload(payload), payload, timingType: 'line',
          trackName: meta.title, artistName: meta.artist, albumName: meta.album,
          durationSec: meta.durationSec, isExactMatch: true,
        },
      });
    };
    if (this.hasLyrics(lrcLib) && !appleOptions.some(option => option.sourceId === 'lrclib' && option.wordLevel)) {
      fallback('lrclib-line', 'LRCLIB', lrcLib as LyricsPayload, this.hasWordLevelPayload(lrcLib) ? 0 : 1);
    }
    if (this.hasLyrics(legacy)) fallback('cache-line', 'Caché', legacy as LyricsPayload, 2);
    // Array#sort is stable, so equal ranks keep the order the providers returned.
    return entries.sort((a, b) => a.rank - b.rank).map(entry => entry.candidate);
  }

  /** Full lookup used by screens that do not own the staged player flow (the karaoke route). */
  async resolveLyricsChoices(
    songTitle: string, artist: string, album?: string, durationSec?: number, trackId?: string,
    isrc?: string, sources?: LyricsSourceId[],
  ): Promise<AppleWordLyricsCandidate[]> {
    if (!songTitle.trim() || !artist.trim()) return [];
    const enabled = sources ? sanitizeLyricsSourceIds(sources) : [...DEFAULT_LYRICS_SOURCE_IDS];
    const apple = await this.getAppleWordLyricsOptions(songTitle, artist, album, durationSec, trackId, isrc, enabled);
    const lrcLib = enabled.includes('lrclib')
      ? await this.getLrcLibLyrics(songTitle, artist, durationSec, trackId, album).catch(() => null)
      : null;
    const hasWords = apple.some(option => option.wordLevel);
    const legacy = !hasWords && !this.hasLyrics(lrcLib) ? await this.getLyrics(songTitle, artist) : null;
    return this.rankLyricsChoices(apple, lrcLib, legacy, { title: songTitle, artist, album, durationSec });
  }

  async forceRefreshLyrics(songTitle: string, artist: string): Promise<LyricsPayload | null> {
    if (!songTitle.trim() || !artist.trim()) return null;

    try {
      const result = await nativeForceRefreshLyrics(songTitle, artist);
      return result?.payload ?? null;
    } catch {
      return null;
    }
  }

  /**
   * Fetches lyrics from LRCLIB.
   * Uses the shared desktop/Android reader, including Lyricsfile word timing.
   * durationSec must be in SECONDS (not milliseconds).
   */
  async getLrcLibLyrics(songTitle: string, artist: string, durationSec?: number, trackId?: string, album?: string): Promise<LyricsPayload | null> {
    return (await this.lookupLrcLib(songTitle, artist, durationSec, trackId, album)).payload;
  }

  /**
   * `recheckLineOnly` looks past a cached line-by-line lyric, because someone may have
   * uploaded word timing since. `complete` is false when LRCLIB could not be searched.
   */
  private async lookupLrcLib(songTitle: string, artist: string, durationSec?: number, trackId?: string, album?: string, recheckLineOnly = false): Promise<{ payload: LyricsPayload | null; complete: boolean }> {
    if (!songTitle.trim() || !artist.trim()) return { payload: null, complete: true };
    console.log(`[LyricsRepository] getLrcLibLyrics: "${songTitle}" / "${artist}" / ${durationSec}s`);

    const cached = await this.getCachedLrcLibLyrics(songTitle, artist, trackId);
    if (cached && (!recheckLineOnly || this.hasWordLevelPayload(cached))) {
      return { payload: cached, complete: true };
    }

    const { payload, complete } = await lrcLibService.lookup(songTitle, artist, durationSec, album);
    console.log('[LyricsRepository] JS LRCLIB result:', payload ? `OK (${payload.lyrics?.length} lines)` : 'null');
    if (!this.hasLyrics(payload)) return { payload: cached, complete };
    // The cache never expires, so an answer that skipped the search must not settle it.
    if (complete) await this.saveCachedLrcLibLyrics(songTitle, artist, payload as LyricsPayload, trackId);
    return { payload: payload as LyricsPayload, complete };
  }
}

export const LyricsRepository = new LyricsRepositoryService();
