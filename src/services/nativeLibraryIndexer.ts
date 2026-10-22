import * as FileSystem from 'expo-file-system/legacy';
import { EventSubscription } from 'expo-modules-core';
import { Platform } from 'react-native';
import { TidalSearchResult, Track } from '../types/audio';
import { FileSystemStorage } from './storage';

// Lazy accessor to avoid potential circular module init in Hermes release builds.
// tidalService imports settingsStore/notificationStore which are initialized after
// nativeLibraryIndexer, so we defer the reference until first use.
let _searchTidal: ((query: string) => Promise<TidalSearchResult[]>) | null = null;
function getSearchTidal(): (query: string) => Promise<TidalSearchResult[]> {
    if (!_searchTidal) {
        // eslint-disable-next-line @typescript-eslint/no-var-requires
        _searchTidal = require('./tidalService').searchTidal as (query: string) => Promise<TidalSearchResult[]>;
    }
    return _searchTidal;
}

type NativeScanTrack = {
    id: string;
    uri: string;
    title: string;
    artist: string;
    album: string;
    durationMs: number;
    dateAddedMs: number;
    artwork?: string;
    albumId?: string;
    relativePath?: string;
    displayName?: string;
    size?: number;
    artworkEntries?: DirectoryEntryRef[];
};

type TidalMetadataSidecar = Partial<Pick<Track, 'title' | 'artist' | 'album' | 'artwork' | 'trackNumber' | 'year' | 'quality' | 'codec' | 'sampleRate' | 'bitDepth' | 'source' | 'tidalId' | 'tidalAlbumId' | 'isrc'>>;

type NativeLibraryIndexerApi = {
    isLibraryIndexerAvailable: () => boolean;
    scanTracksNative: (folderPattern?: string) => Promise<NativeScanTrack[]>;
    resolveContentUriToFileUri?: (contentUri: string) => Promise<string | null>;
    addAudioLibraryChangedListener?: (listener: (event: AudioLibraryChangedEvent) => void) => EventSubscription;
};

export type AudioLibraryChangedEvent = {
    uri?: string;
    changedAt: number;
};

type DirectoryEntryRef = {
    name: string;
    uri: string;
};

type PersistedPublicDownloadsPermission = {
    directoryUri: string;
};

const TIDAL_PUBLIC_DOWNLOADS_PERMISSION_KEY = 'tidal-public-downloads-permission';
const MAX_CONCURRENT_TIDAL_HYDRATIONS = 3;

let nativeApi: NativeLibraryIndexerApi | null = null;
const directoryEntriesCache = new Map<string, Promise<DirectoryEntryRef[]>>();
const metadataSidecarCache = new Map<string, Promise<TidalMetadataSidecar | null>>();
const tidalHydrationCache = new Map<string, Promise<TidalMetadataSidecar | null>>();
// Tracks Tidal had no match for this session, so the next batch reaches tracks not tried yet.
const tidalArtworkMisses = new Set<string>();
const tidalHydrationMisses = new Set<string>();
let activeHydrationCount = 0;
const pendingHydrationResolvers: Array<() => void> = [];
const MAX_BACKGROUND_HYDRATION_BATCH = 48;

function getNativeApi(): NativeLibraryIndexerApi | null {
    if (nativeApi) return nativeApi;
    if (Platform.OS !== 'android') return null;

    try {
        nativeApi = require('library-indexer') as NativeLibraryIndexerApi;
        return nativeApi;
    } catch {
        return null;
    }
}

export function canUseNativeLibraryIndexer(): boolean {
    const api = getNativeApi();
    if (!api) return false;

    try {
        return api.isLibraryIndexerAvailable();
    } catch {
        return false;
    }
}

export async function resolveContentUriToFileUriNative(contentUri: string): Promise<string | null> {
    const api = getNativeApi();
    if (!api?.resolveContentUriToFileUri || !contentUri?.trim()) return null;

    try {
        return await api.resolveContentUriToFileUri(contentUri.trim());
    } catch {
        return null;
    }
}

export function addAudioLibraryChangedListenerNative(
    listener: (event: AudioLibraryChangedEvent) => void
): EventSubscription | null {
    const api = getNativeApi();
    if (!api?.addAudioLibraryChangedListener) return null;

    try {
        return api.addAudioLibraryChangedListener(listener);
    } catch {
        return null;
    }
}

import { parseFilename, sanitizeFilename } from './audioUtils';

const UNKNOWN_TITLES = new Set(['unknown', 'unknown title']);
const UNKNOWN_ARTISTS = new Set(['unknown', 'unknown artist']);
const GENERIC_ALBUMS = new Set(['unknown', 'unknown album', 'staysound', 'download', 'downloads', 'music']);
const IMAGE_EXTENSIONS = ['.jpg', '.jpeg', '.png'];
const SUPPORTED_AUDIO_EXTENSIONS = new Set(['mp3', 'm4a', 'aac', 'flac', 'wav', 'ogg', 'opus']);

function normalizeValue(value?: string): string {
    return (value ?? '').trim().toLowerCase();
}

function normalizeMatchValue(value?: string): string {
    return (value ?? '')
        .normalize('NFD')
        .replace(/[\u0300-\u036f]/g, '')
        .toLowerCase()
        .replace(/[^a-z0-9]+/g, ' ')
        .trim();
}

function normalizeArtworkUri(value?: string | null): string | undefined {
    if (typeof value !== 'string') return undefined;
    const trimmed = value.trim();
    if (!trimmed) return undefined;
    if (trimmed.startsWith('http://')) {
        return `https://${trimmed.slice('http://'.length)}`;
    }
    return trimmed;
}

function ensureTrailingSlash(value: string): string {
    return value.endsWith('/') ? value : `${value}/`;
}

function stripExtension(value: string): string {
    return value.replace(/\.[^/.]+$/, '').trim();
}

function getAudioExtension(value?: string): string | null {
    if (!value) return null;

    const normalized = value.toLowerCase().split('?')[0];
    const extensionMatch = normalized.match(/\.([a-z0-9]+)$/);
    return extensionMatch?.[1] ?? null;
}

function isSupportedAudioContainer(displayName?: string, uri?: string): boolean {
    const extension = getAudioExtension(displayName) ?? getAudioExtension(uri);
    if (!extension) {
        // Keep unknown-extension entries; some MediaStore rows expose content:// URIs without visible extension.
        return true;
    }
    return SUPPORTED_AUDIO_EXTENSIONS.has(extension);
}

function isJunkScannedAudio(track: NativeScanTrack): boolean {
    const relativePath = normalizeValue(track.relativePath).replace(/\\/g, '/');
    const uri = normalizeValue(track.uri).replace(/\\/g, '/');
    const displayName = normalizeValue(track.displayName);
    const combined = `${relativePath}/${uri}/${displayName}`;

    if (combined.includes('/cache/staysound/downloads/')) return true;
    if (combined.includes('/android/data/') && combined.includes('/cache/')) return true;

    const size = typeof track.size === 'number' ? track.size : undefined;
    const duration = typeof track.durationMs === 'number' ? track.durationMs : undefined;
    const isStaySoundDownload = relativePath.includes('staysound');
    const looksLikeAudio = /\.(flac|mp3|m4a|aac|wav|ogg|opus)$/i.test(track.displayName ?? track.uri);
    return Boolean(isStaySoundDownload && looksLikeAudio && (
        (size !== undefined && size < 16 * 1024)
        || (duration !== undefined && duration <= 0)
    ));
}

function getSafEntityName(uri: string): string {
    const decoded = decodeURIComponent(uri);
    const lastSlash = decoded.lastIndexOf('/');
    const lastSegment = lastSlash >= 0 ? decoded.slice(lastSlash + 1) : decoded;
    const colonIndex = lastSegment.lastIndexOf(':');
    const withoutProvider = colonIndex >= 0 ? lastSegment.slice(colonIndex + 1) : lastSegment;
    const pathParts = withoutProvider.split('/').filter(Boolean);
    return pathParts[pathParts.length - 1] ?? withoutProvider;
}

function shouldUseParsedTitle(rawTitle: string | undefined, displayName: string): boolean {
    const normalizedTitle = normalizeValue(rawTitle);
    if (!normalizedTitle || UNKNOWN_TITLES.has(normalizedTitle)) return true;

    const normalizedDisplayName = normalizeValue(stripExtension(displayName));
    return !!normalizedDisplayName && normalizedTitle === normalizedDisplayName;
}

function shouldUseParsedAlbum(rawAlbum: string | undefined): boolean {
    const normalizedAlbum = normalizeValue(rawAlbum);
    return !normalizedAlbum || GENERIC_ALBUMS.has(normalizedAlbum);
}

function isKnownAlbumValue(album?: string): boolean {
    const normalizedAlbum = normalizeValue(album);
    return !!normalizedAlbum && !GENERIC_ALBUMS.has(normalizedAlbum);
}

function isWeakTitleValue(title?: string, displayName?: string): boolean {
    const normalizedTitle = normalizeValue(title);
    if (!normalizedTitle || UNKNOWN_TITLES.has(normalizedTitle)) return true;

    const normalizedDisplay = normalizeValue(stripExtension(displayName ?? ''));
    return !!normalizedDisplay && normalizedTitle === normalizedDisplay;
}

function isWeakArtistValue(artist?: string): boolean {
    const normalizedArtist = normalizeValue(artist);
    return !normalizedArtist || UNKNOWN_ARTISTS.has(normalizedArtist);
}

// MediaStore hands every track with an album id this URI, whether or not the album has art behind it.
function isMediaStoreAlbumArtUri(uri?: string): boolean {
    return typeof uri === 'string' && uri.startsWith('content://media/external/audio/albumart');
}

function isLikelyTidalDownload(relativePath?: string): boolean {
    return normalizeValue(relativePath).includes('staysound');
}

function getRelativeFolderUri(relativePath?: string): string | null {
    const normalizedRelativePath = relativePath?.replace(/\\/g, '/').trim() ?? '';
    if (!normalizedRelativePath || !normalizedRelativePath.toLowerCase().includes('staysound')) {
        return null;
    }

    const trimmedRelativePath = normalizedRelativePath.replace(/^\/+|\/+$/g, '');
    return ensureTrailingSlash(`file:///storage/emulated/0/${trimmedRelativePath}`);
}

function toFileDirectoryEntries(folderUri: string, names: string[]): DirectoryEntryRef[] {
    const baseUri = ensureTrailingSlash(folderUri);
    return names.map(name => ({ name, uri: `${baseUri}${name}` }));
}

async function getPersistedPublicDownloadsDirectoryUri(): Promise<string | null> {
    try {
        const raw = await FileSystemStorage.getItem(TIDAL_PUBLIC_DOWNLOADS_PERMISSION_KEY);
        if (!raw) return null;

        const parsed = JSON.parse(raw) as Partial<PersistedPublicDownloadsPermission>;
        const directoryUri = typeof parsed.directoryUri === 'string' ? parsed.directoryUri : null;
        if (!directoryUri) return null;

        await FileSystem.StorageAccessFramework.readDirectoryAsync(directoryUri);
        return directoryUri;
    } catch {
        return null;
    }
}

async function getDirectoryEntries(relativePath?: string): Promise<DirectoryEntryRef[]> {
    const persistedSafUri = await getPersistedPublicDownloadsDirectoryUri();
    if (persistedSafUri) {
        const cacheKey = `saf:${persistedSafUri}`;
        if (!directoryEntriesCache.has(cacheKey)) {
            directoryEntriesCache.set(cacheKey, FileSystem.StorageAccessFramework.readDirectoryAsync(persistedSafUri)
                .then(entries => entries.map(uri => ({ name: getSafEntityName(uri), uri })))
                .catch(() => []));
        }
        return await directoryEntriesCache.get(cacheKey)!;
    }

    const folderUri = getRelativeFolderUri(relativePath);
    if (!folderUri) return [];

    const cacheKey = `file:${folderUri}`;
    if (!directoryEntriesCache.has(cacheKey)) {
        directoryEntriesCache.set(cacheKey, FileSystem.readDirectoryAsync(folderUri)
            .then(entries => toFileDirectoryEntries(folderUri, entries))
            .catch(() => []));
    }

    return await directoryEntriesCache.get(cacheKey)!;
}

async function readMetadataSidecar(relativePath: string | undefined, displayName: string | undefined): Promise<TidalMetadataSidecar | null> {
    const baseName = displayName ? stripExtension(displayName) : '';
    if (!baseName) return null;

    const entries = await getDirectoryEntries(relativePath);
    const metadataFilename = `${baseName}.json`;
    const cacheKey = `${normalizeValue(metadataFilename)}|${entries.length}`;

    if (!metadataSidecarCache.has(cacheKey)) {
        metadataSidecarCache.set(cacheKey, (async () => {
            const match = entries.find(entry => entry.name.toLowerCase() === metadataFilename.toLowerCase());
            if (!match) return null;

            try {
                const raw = await FileSystem.readAsStringAsync(match.uri);
                return JSON.parse(raw) as TidalMetadataSidecar;
            } catch {
                return null;
            }
        })());
    }

    return await metadataSidecarCache.get(cacheKey)!;
}

async function inferAlbumFromSidecar(relativePath: string | undefined, artist: string | undefined): Promise<string | undefined> {
    const safeArtist = artist?.trim();
    if (!safeArtist) return undefined;

    const entries = await getDirectoryEntries(relativePath);
    if (entries.length === 0) return undefined;

    const sanitizedArtistPrefix = `${sanitizeFilename(safeArtist)} - `.toLowerCase();
    const rawArtistPrefix = `${safeArtist} - `.toLowerCase();

    const match = entries.find((entry) => {
        const lower = entry.name.toLowerCase();
        return IMAGE_EXTENSIONS.some(ext => lower.endsWith(ext))
            && (lower.startsWith(sanitizedArtistPrefix) || lower.startsWith(rawArtistPrefix));
    });

    if (!match) return undefined;

    const withoutExt = stripExtension(match.name);
    if (withoutExt.length <= safeArtist.length + 3) return undefined;

    const inferredAlbum = withoutExt.slice(withoutExt.indexOf(' - ') + 3).trim();
    return inferredAlbum || undefined;
}

function inferAlbumFromEntries(entries: DirectoryEntryRef[], artist: string | undefined): string | undefined {
    const safeArtist = artist?.trim();
    if (!safeArtist || entries.length === 0) return undefined;

    const sanitizedArtistPrefix = `${sanitizeFilename(safeArtist)} - `.toLowerCase();
    const rawArtistPrefix = `${safeArtist} - `.toLowerCase();

    const match = entries.find((entry) => {
        const lower = entry.name.toLowerCase();
        return IMAGE_EXTENSIONS.some(ext => lower.endsWith(ext))
            && (lower.startsWith(sanitizedArtistPrefix) || lower.startsWith(rawArtistPrefix));
    });

    if (!match) return undefined;

    const withoutExt = stripExtension(match.name);
    if (withoutExt.length <= safeArtist.length + 3) return undefined;

    const inferredAlbum = withoutExt.slice(withoutExt.indexOf(' - ') + 3).trim();
    return inferredAlbum || undefined;
}

async function findSidecarArtwork(relativePath?: string, artist?: string, album?: string): Promise<string | undefined> {
    const safeArtist = artist?.trim();
    const safeAlbum = album?.trim();
    if (!safeArtist || !safeAlbum) return undefined;

    const entries = await getDirectoryEntries(relativePath);
    if (entries.length === 0) return undefined;

    const normalizedCandidates = new Set([
        `${sanitizeFilename(`${safeArtist} - ${safeAlbum}`)}.jpg`.toLowerCase(),
        `${sanitizeFilename(`${safeArtist} - ${safeAlbum}`)}.jpeg`.toLowerCase(),
        `${sanitizeFilename(`${safeArtist} - ${safeAlbum}`)}.png`.toLowerCase(),
        `${safeArtist} - ${safeAlbum}.jpg`.toLowerCase(),
        `${safeArtist} - ${safeAlbum}.jpeg`.toLowerCase(),
        `${safeArtist} - ${safeAlbum}.png`.toLowerCase(),
    ]);

    const match = entries.find(entry => normalizedCandidates.has(entry.name.toLowerCase()));
    return match?.uri;
}

function findArtworkInEntries(entries: DirectoryEntryRef[], artist?: string, album?: string): string | undefined {
    const safeArtist = artist?.trim();
    const safeAlbum = album?.trim();
    if (!safeArtist || !safeAlbum || entries.length === 0) return undefined;

    const normalizedCandidates = new Set([
        `${sanitizeFilename(`${safeArtist} - ${safeAlbum}`)}.jpg`.toLowerCase(),
        `${sanitizeFilename(`${safeArtist} - ${safeAlbum}`)}.jpeg`.toLowerCase(),
        `${sanitizeFilename(`${safeArtist} - ${safeAlbum}`)}.png`.toLowerCase(),
        `${safeArtist} - ${safeAlbum}.jpg`.toLowerCase(),
        `${safeArtist} - ${safeAlbum}.jpeg`.toLowerCase(),
        `${safeArtist} - ${safeAlbum}.png`.toLowerCase(),
    ]);

    const match = entries.find(entry => normalizedCandidates.has(entry.name.toLowerCase()));
    return match?.uri;
}

async function withTidalHydrationSlot<T>(task: () => Promise<T>): Promise<T> {
    if (activeHydrationCount >= MAX_CONCURRENT_TIDAL_HYDRATIONS) {
        await new Promise<void>(resolve => pendingHydrationResolvers.push(resolve));
    }

    activeHydrationCount += 1;
    try {
        return await task();
    } finally {
        activeHydrationCount = Math.max(0, activeHydrationCount - 1);
        const next = pendingHydrationResolvers.shift();
        next?.();
    }
}

function scoreTidalMatch(candidate: TidalSearchResult, title: string, artist: string, album?: string): number {
    const normalizedTitle = normalizeMatchValue(title);
    const normalizedArtist = normalizeMatchValue(artist);
    const normalizedAlbum = normalizeMatchValue(album);
    const candidateTitle = normalizeMatchValue(candidate.title);
    const candidateArtist = normalizeMatchValue(candidate.artist);
    const candidateAlbum = normalizeMatchValue(candidate.album);

    let score = 0;

    if (candidateTitle === normalizedTitle) score += 8;
    else if (candidateTitle.includes(normalizedTitle) || normalizedTitle.includes(candidateTitle)) score += 4;

    if (candidateArtist === normalizedArtist) score += 8;
    else if (candidateArtist.includes(normalizedArtist) || normalizedArtist.includes(candidateArtist)) score += 4;

    if (normalizedAlbum) {
        if (candidateAlbum === normalizedAlbum) score += 5;
        else if (candidateAlbum && (candidateAlbum.includes(normalizedAlbum) || normalizedAlbum.includes(candidateAlbum))) score += 2;
    }

    return score;
}

function findBestTidalMatch(results: TidalSearchResult[], title: string, artist: string, album?: string, minScore = 12): TidalSearchResult | null {
    let bestMatch: TidalSearchResult | null = null;
    let bestScore = 0;

    for (const candidate of results) {
        const score = scoreTidalMatch(candidate, title, artist, album);
        if (score > bestScore) {
            bestScore = score;
            bestMatch = candidate;
        }
    }

    console.log(`[NativeLibraryIndexer] TidalMatch for "${artist} - ${title}": bestScore=${bestScore}/${minScore}, matched=${bestScore >= minScore ? (bestMatch?.title + ' / ' + bestMatch?.artworkUrl) : 'NONE'}, candidates=${results.length}`);
    return bestScore >= minScore ? bestMatch : null;
}

async function hydrateMetadataFromTidal(title: string, artist: string, album: string | undefined, relativePath?: string): Promise<TidalMetadataSidecar | null> {
    if (!isLikelyTidalDownload(relativePath)) return null;
    if (!title || UNKNOWN_TITLES.has(normalizeValue(title))) return null;
    if (!artist || UNKNOWN_ARTISTS.has(normalizeValue(artist))) return null;

    const cacheKey = hydrationCacheKey(title, artist, album);
    if (!tidalHydrationCache.has(cacheKey)) {
        tidalHydrationCache.set(cacheKey, withTidalHydrationSlot(async () => {
            console.log(`[NativeLibraryIndexer] hydrateMetadataFromTidal: searching for "${artist} - ${title}" (Tidal download path)`);
            const results = await getSearchTidal()(`${artist} ${title}`.trim());
            console.log(`[NativeLibraryIndexer] hydrateMetadataFromTidal: got ${results.length} results for "${artist} - ${title}"`);
            const match = findBestTidalMatch(results, title, artist, album);
            if (!match) {
                console.log(`[NativeLibraryIndexer] hydrateMetadataFromTidal: NO match for "${artist} - ${title}"`);
                tidalHydrationMisses.add(cacheKey);
                return null;
            }

            console.log(`[NativeLibraryIndexer] hydrateMetadataFromTidal: matched "${match.artist} - ${match.title}", artwork=${match.artworkUrl ?? 'NONE'}`);
            return {
                title: match.title,
                artist: match.artist,
                album: match.album,
                artwork: normalizeArtworkUri(match.artworkUrl),
                trackNumber: match.trackNumber,
                year: match.year,
                quality: match.quality,
                source: 'tidal',
                tidalId: match.id,
                tidalAlbumId: match.albumId,
                isrc: match.isrc,
            } satisfies TidalMetadataSidecar;
        }).catch((err) => {
            console.warn(`[NativeLibraryIndexer] hydrateMetadataFromTidal error for "${artist} - ${title}": ${err}`);
            tidalHydrationCache.delete(cacheKey);
            return null;
        }));
    }

    return await tidalHydrationCache.get(cacheKey)!;
}

function hydrationCacheKey(title: string, artist: string, album?: string): string {
    return `${normalizeMatchValue(artist)}|${normalizeMatchValue(title)}|${normalizeMatchValue(album)}`;
}

function artworkCacheKey(title: string, artist: string): string {
    return `artwork:${normalizeMatchValue(artist)}|${normalizeMatchValue(title)}`;
}

/**
 * Search Tidal for artwork for a local track (no path gating).
 * Used for tracks that have title+artist but no artwork.
 */
async function fetchArtworkFromTidal(title: string, artist: string, album?: string): Promise<string | null> {
    if (!title || UNKNOWN_TITLES.has(normalizeValue(title))) return null;
    if (!artist || UNKNOWN_ARTISTS.has(normalizeValue(artist))) return null;

    const cacheKey = artworkCacheKey(title, artist);
    if (!tidalHydrationCache.has(cacheKey)) {
        tidalHydrationCache.set(cacheKey, withTidalHydrationSlot(async () => {
            console.log(`[NativeLibraryIndexer] fetchArtworkFromTidal: searching artwork for "${artist} - ${title}"`);
            const results = await getSearchTidal()(`${artist} ${title}`.trim());
            console.log(`[NativeLibraryIndexer] fetchArtworkFromTidal: got ${results.length} results for "${artist} - ${title}"`);
            // Lower minScore to 10 for artwork-only (we only need title+artist to match)
            const match = findBestTidalMatch(results, title, artist, album, 10);
            if (!match?.artworkUrl) {
                console.log(`[NativeLibraryIndexer] fetchArtworkFromTidal: NO artwork match for "${artist} - ${title}"`);
                tidalArtworkMisses.add(cacheKey);
                return null;
            }
            console.log(`[NativeLibraryIndexer] fetchArtworkFromTidal: artwork found for "${artist} - ${title}" → ${match.artworkUrl}`);
            // Return as TidalMetadataSidecar with only artwork populated
            return { artwork: normalizeArtworkUri(match.artworkUrl) } as TidalMetadataSidecar;
        }).catch((err) => {
            console.warn(`[NativeLibraryIndexer] fetchArtworkFromTidal error for "${artist} - ${title}": ${err}`);
            // A failed search is retried on the next pass instead of reading as "no cover".
            tidalHydrationCache.delete(cacheKey);
            return null;
        }));
    }

    return ((await tidalHydrationCache.get(cacheKey)!) as any)?.artwork ?? null;
}

function normalizeFolderPattern(folderPattern?: unknown): string | undefined {
    if (typeof folderPattern !== 'string') return undefined;
    const trimmed = folderPattern.trim();
    return trimmed.length > 0 ? trimmed : undefined;
}

function shouldHydrateTrackFromApi(track: Pick<Track, 'title' | 'artist' | 'album' | 'artwork' | 'relativePath' | '_filename'>): boolean {
    return isLikelyTidalDownload(track.relativePath)
        && (
            isWeakTitleValue(track.title, track._filename)
            || isWeakArtistValue(track.artist)
            || !isKnownAlbumValue(track.album)
            || !track.artwork
            || isMediaStoreAlbumArtUri(track.artwork)
        )
        && !tidalHydrationMisses.has(hydrationCacheKey(track.title, track.artist, track.album));
}

function mergeHydratedTrack(track: Track, apiMetadata: TidalMetadataSidecar | null): Track {
    if (!apiMetadata) return track;

    return {
        ...track,
        title: isWeakTitleValue(track.title, track._filename) ? (apiMetadata.title || track.title) : track.title,
        artist: isWeakArtistValue(track.artist) ? (apiMetadata.artist || track.artist) : track.artist,
        album: isKnownAlbumValue(track.album) ? track.album : (apiMetadata.album || track.album),
        artwork: normalizeArtworkUri(apiMetadata.artwork) || normalizeArtworkUri(track.artwork),
        trackNumber: track.trackNumber || apiMetadata.trackNumber,
        year: track.year || apiMetadata.year,
        quality: track.quality || apiMetadata.quality,
        codec: track.codec || apiMetadata.codec,
        sampleRate: track.sampleRate || apiMetadata.sampleRate,
        bitDepth: track.bitDepth || apiMetadata.bitDepth,
        source: track.source || apiMetadata.source,
        tidalId: track.tidalId || apiMetadata.tidalId,
        tidalAlbumId: track.tidalAlbumId || apiMetadata.tidalAlbumId,
        isrc: track.isrc || apiMetadata.isrc,
    };
}

async function mapConcurrent<T, R>(
    items: T[],
    limit: number,
    worker: (item: T, index: number) => Promise<R | null>
): Promise<R[]> {
    const results: R[] = [];
    let currentIndex = 0;

    async function runWorker() {
        while (currentIndex < items.length) {
            const itemIndex = currentIndex++;
            const result = await worker(items[itemIndex], itemIndex);
            if (result) results.push(result);
        }
    }

    const workers = Array.from({ length: Math.min(limit, items.length) }, () => runWorker());
    await Promise.all(workers);
    return results;
}

export async function scanMusicNative(folderPattern?: string): Promise<Track[]> {
    const api = getNativeApi();
    if (!api) return [];

    const nativeTracks = await api.scanTracksNative(normalizeFolderPattern(folderPattern));
    const playableTracks = nativeTracks.filter(track => isSupportedAudioContainer(track.displayName, track.uri) && !isJunkScannedAudio(track));

    if (playableTracks.length !== nativeTracks.length) {
        console.log('[NativeLibraryIndexer] Skipping unsupported audio containers:', nativeTracks.length - playableTracks.length);
    }

    return await Promise.all(playableTracks.map(async (track) => {
        const sidecarMetadata = await readMetadataSidecar(track.relativePath, track.displayName);
        const nativeArtworkEntries = Array.isArray(track.artworkEntries) ? track.artworkEntries : [];
        const parsed = parseFilename(track.displayName || track.uri);
        const resolvedArtist = sidecarMetadata?.artist
            || ((!track.artist || UNKNOWN_ARTISTS.has(normalizeValue(track.artist))) ? parsed.artist : track.artist);
        const inferredAlbum = !sidecarMetadata?.album && shouldUseParsedAlbum(track.album) && parsed.album === 'Unknown Album'
            ? ((await inferAlbumFromSidecar(track.relativePath, resolvedArtist)) || inferAlbumFromEntries(nativeArtworkEntries, resolvedArtist))
            : undefined;
        const resolvedAlbum = sidecarMetadata?.album
            || (shouldUseParsedAlbum(track.album)
                ? (parsed.album !== 'Unknown Album' ? parsed.album : (inferredAlbum || 'Unknown Album'))
                : track.album);
        const resolvedTitle = sidecarMetadata?.title
            || (shouldUseParsedTitle(track.title, track.displayName || track.uri) ? parsed.title : track.title);
        const sidecarArtwork = await findSidecarArtwork(track.relativePath, resolvedArtist, resolvedAlbum);
        const nativeSidecarArtwork = findArtworkInEntries(nativeArtworkEntries, resolvedArtist, resolvedAlbum);

        const finalTitle = sidecarMetadata?.title || resolvedTitle;
        const finalArtist = sidecarMetadata?.artist || resolvedArtist;
        const finalAlbum = isKnownAlbumValue(resolvedAlbum)
            ? resolvedAlbum
            : (sidecarMetadata?.album || resolvedAlbum);
        const finalArtwork = sidecarArtwork
            || nativeSidecarArtwork
            || sidecarMetadata?.artwork
            || track.artwork;

        return {
            id: track.id,
            uri: track.uri,
            title: finalTitle,
            artist: finalArtist,
            album: finalAlbum,
            duration: track.durationMs || 0,
            artwork: normalizeArtworkUri(finalArtwork),
            albumId: track.albumId,
            trackNumber: sidecarMetadata?.trackNumber,
            year: sidecarMetadata?.year,
            quality: sidecarMetadata?.quality,
            codec: sidecarMetadata?.codec,
            sampleRate: sidecarMetadata?.sampleRate,
            bitDepth: sidecarMetadata?.bitDepth,
            source: sidecarMetadata?.source || (isLikelyTidalDownload(track.relativePath) ? 'tidal' : undefined),
            tidalId: sidecarMetadata?.tidalId,
            tidalAlbumId: sidecarMetadata?.tidalAlbumId,
            isrc: sidecarMetadata?.isrc,
            dateAdded: track.dateAddedMs || Date.now(),
            format: getFormatFromValue(track.displayName || track.uri),
            relativePath: track.relativePath,
            _filename: track.displayName || undefined,
        };
    }));
}

export async function hydrateDeferredTidalMetadata(
    tracks: Track[],
    onBatchResolved: (updates: Track[]) => void,
    options?: { maxCandidates?: number }
): Promise<void> {
    const candidates = tracks
        .filter(track => shouldHydrateTrackFromApi(track))
        .slice(0, options?.maxCandidates ?? MAX_BACKGROUND_HYDRATION_BATCH);

    console.log(`[NativeLibraryIndexer] hydrateDeferredTidalMetadata: ${candidates.length} StaySound tracks need hydration out of ${tracks.length} total`);

    if (candidates.length === 0) return;

    const updates = await mapConcurrent(candidates, 2, async (track) => {
        try {
            const apiMetadata = await hydrateMetadataFromTidal(track.title, track.artist, track.album, track.relativePath);
            if (!apiMetadata) return null;

            const merged = mergeHydratedTrack(track, apiMetadata);
            const changed = merged.title !== track.title
                || merged.artist !== track.artist
                || merged.album !== track.album
                || merged.artwork !== track.artwork
                || merged.trackNumber !== track.trackNumber
                || merged.year !== track.year
                || merged.quality !== track.quality
                || merged.source !== track.source
                || merged.tidalId !== track.tidalId
                || merged.tidalAlbumId !== track.tidalAlbumId;

            return changed ? merged : null;
        } catch {
            return null;
        }
    });

    if (updates.length > 0) {
        console.log(`[NativeLibraryIndexer] hydrateDeferredTidalMetadata: resolved ${updates.length} StaySound track(s)`);
        onBatchResolved(updates);
    }
}

/**
 * Hydrate artwork for generic local tracks (not StaySound downloads) that are
 * missing artwork by searching Tidal. Runs in background after scan.
 * Max 60 tracks to avoid excessive API usage.
 */
export async function hydrateArtworkForLocalTracks(
    tracks: Track[],
    onBatchResolved: (updates: Track[]) => void,
    options?: {
        maxCandidates?: number;
        includeStaySoundDownloads?: boolean;
    }
): Promise<void> {
    const maxCandidates = typeof options?.maxCandidates === 'number' && options.maxCandidates > 0
        ? Math.floor(options.maxCandidates)
        : 60;
    const includeStaySoundDownloads = options?.includeStaySoundDownloads === true;

    const candidates = tracks.filter(track => {
        // By default skip StaySound downloads (handled by hydrateDeferredTidalMetadata),
        // but allow opting in for manual tooling.
        if (!includeStaySoundDownloads && isLikelyTidalDownload(track.relativePath)) return false;
        // Must have a meaningful title and artist for searching
        if (isWeakTitleValue(track.title, track._filename)) return false;
        if (isWeakArtistValue(track.artist)) return false;
        if (tidalArtworkMisses.has(artworkCacheKey(track.title, track.artist))) return false;
        // Target tracks with NO artwork OR tracks with only a low-quality
        // MediaStore albumart URI (content://media/external/audio/albumart/...).
        // These URIs often point to empty/missing album art; Tidal provides
        // a much higher-quality cover image.
        const hasRealArtwork = typeof track.artwork === 'string'
            && track.artwork.length > 0
            && !isMediaStoreAlbumArtUri(track.artwork);
        return !hasRealArtwork;
    }).slice(0, maxCandidates);

    console.log(`[NativeLibraryIndexer] hydrateArtworkForLocalTracks: ${candidates.length} local tracks need artwork (of ${tracks.length} total)`);

    if (candidates.length === 0) return;

    const updates: Track[] = [];
    await mapConcurrent(candidates, 2, async (track) => {
        try {
            const artworkUrl = await fetchArtworkFromTidal(track.title, track.artist, track.album);
            if (!artworkUrl) return null;

            updates.push({ ...track, artwork: artworkUrl });
            return updates[updates.length - 1];
        } catch {
            return null;
        }
    });

    if (updates.length > 0) {
        console.log(`[NativeLibraryIndexer] hydrateArtworkForLocalTracks: resolved artwork for ${updates.length} local track(s)`);
        onBatchResolved(updates);
    }
}

function getFormatFromValue(value: string): string | undefined {
    const match = value.toLowerCase().match(/\.([a-z0-9]+)(\?|$)/);
    if (!match) return undefined;
    return match[1].toUpperCase();
}
