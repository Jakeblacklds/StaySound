import { parseFilename, sanitizeFilename } from './audioUtils';
import type { Track } from '../types/audio';

/**
 * Pure scan collection: how one MediaStore row, plus what sits next to the file, becomes a Track.
 * Kept free of React Native imports so the Kotlin port (android-core ScanCollector) can be checked against
 * this exact code with generated golden fixtures (scripts/tests/scan-collect-golden-cases.ts).
 * The reading itself (folders, sidecar files) stays with the caller.
 */

export type ScanDirectoryEntry = {
    name: string;
    uri: string;
};

export type NativeScanTrack = {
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
    artworkEntries?: ScanDirectoryEntry[];
};

export type TidalMetadataSidecar = Partial<Pick<Track, 'title' | 'artist' | 'album' | 'artwork' | 'trackNumber' | 'year' | 'quality' | 'codec' | 'sampleRate' | 'bitDepth' | 'source' | 'tidalId' | 'tidalAlbumId' | 'isrc'>>;

export const UNKNOWN_TITLES = new Set(['unknown', 'unknown title']);
export const UNKNOWN_ARTISTS = new Set(['unknown', 'unknown artist']);
const GENERIC_ALBUMS = new Set(['unknown', 'unknown album', 'staysound', 'download', 'downloads', 'music']);
const IMAGE_EXTENSIONS = ['.jpg', '.jpeg', '.png'];
const SUPPORTED_AUDIO_EXTENSIONS = new Set(['mp3', 'm4a', 'aac', 'flac', 'wav', 'ogg', 'opus']);

export function normalizeValue(value?: string): string {
    return (value ?? '').trim().toLowerCase();
}

export function normalizeArtworkUri(value?: string | null): string | undefined {
    if (typeof value !== 'string') return undefined;
    const trimmed = value.trim();
    if (!trimmed) return undefined;
    if (trimmed.startsWith('http://')) {
        return `https://${trimmed.slice('http://'.length)}`;
    }
    return trimmed;
}

export function stripExtension(value: string): string {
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

export function isPlayableScanRow(track: NativeScanTrack): boolean {
    return isSupportedAudioContainer(track.displayName, track.uri) && !isJunkScannedAudio(track);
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

export function isKnownAlbumValue(album?: string): boolean {
    const normalizedAlbum = normalizeValue(album);
    return !!normalizedAlbum && !GENERIC_ALBUMS.has(normalizedAlbum);
}

export function isLikelyTidalDownload(relativePath?: string): boolean {
    return normalizeValue(relativePath).includes('staysound');
}

/** A downloaded album leaves "Artist - Album.jpg" beside its songs: the cover names the album. */
function inferAlbumFromEntries(entries: ScanDirectoryEntry[], artist: string | undefined): string | undefined {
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

function findArtworkInEntries(entries: ScanDirectoryEntry[], artist?: string, album?: string): string | undefined {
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

function getFormatFromValue(value: string): string | undefined {
    const match = value.toLowerCase().match(/\.([a-z0-9]+)(\?|$)/);
    if (!match) return undefined;
    return match[1].toUpperCase();
}

/**
 * `entries` is the folder listing beside the file and `sidecar` its "<name>.json", when there is one.
 * Their reading decides nothing here; `now` dates a row MediaStore left undated.
 */
export function collectScannedTrack(
    track: NativeScanTrack,
    sidecar: TidalMetadataSidecar | null,
    entries: ScanDirectoryEntry[],
    now: number,
): Track {
    const nativeArtworkEntries = Array.isArray(track.artworkEntries) ? track.artworkEntries : [];
    const parsed = parseFilename(track.displayName || track.uri);
    const artist = sidecar?.artist
        || ((!track.artist || UNKNOWN_ARTISTS.has(normalizeValue(track.artist))) ? parsed.artist : track.artist);
    const inferredAlbum = !sidecar?.album && shouldUseParsedAlbum(track.album) && parsed.album === 'Unknown Album'
        ? (inferAlbumFromEntries(entries, artist) || inferAlbumFromEntries(nativeArtworkEntries, artist))
        : undefined;
    const album = sidecar?.album
        || (shouldUseParsedAlbum(track.album)
            ? (parsed.album !== 'Unknown Album' ? parsed.album : (inferredAlbum || 'Unknown Album'))
            : track.album);
    const title = sidecar?.title
        || (shouldUseParsedTitle(track.title, track.displayName || track.uri) ? parsed.title : track.title);
    const artwork = findArtworkInEntries(entries, artist, album)
        || findArtworkInEntries(nativeArtworkEntries, artist, album)
        || sidecar?.artwork
        || track.artwork;

    return {
        id: track.id,
        uri: track.uri,
        title,
        artist,
        album,
        duration: track.durationMs || 0,
        artwork: normalizeArtworkUri(artwork),
        albumId: track.albumId,
        trackNumber: sidecar?.trackNumber,
        year: sidecar?.year,
        quality: sidecar?.quality,
        codec: sidecar?.codec,
        sampleRate: sidecar?.sampleRate,
        bitDepth: sidecar?.bitDepth,
        source: sidecar?.source || (isLikelyTidalDownload(track.relativePath) ? 'tidal' : undefined),
        tidalId: sidecar?.tidalId,
        tidalAlbumId: sidecar?.tidalAlbumId,
        isrc: sidecar?.isrc,
        dateAdded: track.dateAddedMs || now,
        format: getFormatFromValue(track.displayName || track.uri),
        relativePath: track.relativePath,
        _filename: track.displayName || undefined,
    };
}
