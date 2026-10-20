/** Passing a song to another StaySound nearby: the bundle that leaves this phone and the import when one arrives. */
import * as FileSystem from 'expo-file-system/legacy';
import {
    finishNearbyReceive, hasNearbyPermissions, isNearbyShareAvailable, requestNearbyPermissions, sendNearby,
    type NearbyReceivedEvent, type NearbySendResult,
} from '@/modules/nearby-share/src';
import type { Track } from '../types/audio';
import { useLibraryStore } from '../stores/libraryStore';
import { useOnboardingStore } from '../stores/onboardingStore';
import { getArtworkThumbUri } from './artworkThumbnails';
import { LyricsRepository, type SharedLyrics } from './lyricsRepository';
import { generateAlbumId, generateArtistId, organizeIntoAlbums, organizeIntoArtists } from './metadataService';

const SHARED_FIELDS = [
    'title', 'artist', 'album', 'duration', 'albumId', 'artistId', 'trackNumber', 'year', 'genre', 'format', 'codec',
    'sampleRate', 'bitDepth', 'quality', 'source', 'tidalId', 'tidalAlbumId', 'spotifyId', 'spotifyUri', 'spotifyUrl', 'isrc',
] as const satisfies readonly (keyof Track)[];

type SharedTrack = Pick<Track, typeof SHARED_FIELDS[number]>;

interface ShareManifest {
    v: 1;
    track: SharedTrack;
    /** A remote cover travels as its URL; a local one travels as a file next to the audio. */
    artworkUrl?: string;
    lyrics: SharedLyrics;
}

export type NearbySendOutcome = NearbySendResult | 'unavailable' | 'denied' | 'notLocal';

const isLocalUri = (uri?: string) => !!uri && /^(file:|content:|\/)/.test(uri);

export function canSendNearby(track: Track | null | undefined): boolean {
    return !!track && !track.cloudOnly && isLocalUri(track.uri);
}

export async function sendTrackNearby(track: Track, accent: string): Promise<NearbySendOutcome> {
    if (!isNearbyShareAvailable()) return 'unavailable';
    if (!canSendNearby(track)) return 'notLocal';
    if (!hasNearbyPermissions() && !(await requestNearbyPermissions())) return 'denied';

    const lyrics = await LyricsRepository.exportSharedLyrics(track.title, track.artist, track.id)
        .catch((): SharedLyrics => ({ options: [], attemptedSources: [], lrc: null }));
    const shared = Object.fromEntries(SHARED_FIELDS.filter(key => track[key] !== undefined).map(key => [key, track[key]])) as SharedTrack;
    const manifest: ShareManifest = {
        v: 1,
        track: shared,
        artworkUrl: track.artwork && /^https?:/.test(track.artwork) ? track.artwork : undefined,
        lyrics,
    };
    return sendNearby({
        audioUri: track.uri,
        audioExtension: (/\.([a-z0-9]{2,5})$/i.exec(track.uri.split('?')[0].split('/').pop() ?? '')?.[1] ?? track.format ?? 'mp3').toLowerCase(),
        artworkUri: isLocalUri(track.artwork) ? track.artwork : undefined,
        manifest: JSON.stringify(manifest),
        title: track.title,
        artist: track.artist,
        sender: useOnboardingStore.getState().userName.trim(),
        accent,
    });
}

function hash(value: string): string {
    let h = 5381;
    for (let i = 0; i < value.length; i++) h = ((h << 5) + h + value.charCodeAt(i)) | 0;
    return (h >>> 0).toString(36);
}

function parseManifest(raw: string): ShareManifest | null {
    try {
        const parsed = JSON.parse(raw) as ShareManifest;
        if (parsed?.v !== 1 || typeof parsed.track?.title !== 'string' || !parsed.track.title.trim()) return null;
        return parsed;
    } catch {
        return null;
    }
}

async function fileExists(uri: string): Promise<boolean> {
    try { return (await FileSystem.getInfoAsync(uri)).exists; } catch { return false; }
}

/** Adds a song that arrived nearby to the library, with its lyrics already cached. */
async function importReceivedTrack(event: NearbyReceivedEvent): Promise<{ ok: boolean; message: string }> {
    const manifest = parseManifest(event.manifest);
    const discard = async () => {
        await FileSystem.deleteAsync(event.audioUri, { idempotent: true }).catch(() => {});
        if (event.artworkUri) await FileSystem.deleteAsync(event.artworkUri, { idempotent: true }).catch(() => {});
    };
    if (!manifest) { await discard(); return { ok: false, message: 'Llegó algo que no es una canción de StaySound.' }; }

    const shared = manifest.track;
    const title = shared.title.trim();
    const artist = String(shared.artist ?? '').trim() || 'Artista desconocido';
    const album = String(shared.album ?? '').trim() || title;
    const tidalId = typeof shared.tidalId === 'number' && Number.isFinite(shared.tidalId) ? shared.tidalId : undefined;
    const id = tidalId ? `tidal_${tidalId}` : `shared_${hash([title, artist, album, shared.duration ?? ''].join('\u001f').toLowerCase())}`;

    const library = useLibraryStore.getState();
    const existing = library.tracks.get(id);
    if (existing && !existing.cloudOnly && await fileExists(existing.uri)) {
        await discard();
        await LyricsRepository.importSharedLyrics(title, artist, existing.id, manifest.lyrics).catch(() => {});
        return { ok: true, message: 'Ya la tenías; le sumamos sus letras.' };
    }

    const now = Date.now();
    const artwork = event.artworkUri ?? (typeof manifest.artworkUrl === 'string' && /^https?:/.test(manifest.artworkUrl) ? manifest.artworkUrl : undefined);
    const track: Track = {
        ...shared,
        id,
        uri: event.audioUri,
        title,
        artist,
        album,
        duration: typeof shared.duration === 'number' ? shared.duration : 0,
        albumId: shared.albumId || generateAlbumId(album, artist),
        artistId: shared.artistId || generateArtistId(artist),
        source: shared.source === 'tidal' ? 'tidal' : 'local',
        artwork,
        artworkThumb: await getArtworkThumbUri(artwork).catch(() => undefined),
        dateAdded: now,
        downloadedAt: now,
        favorite: false,
    };

    const state = useLibraryStore.getState();
    const tracks = new Map(state.tracks);
    tracks.set(track.id, track);
    const all = Array.from(tracks.values());
    useLibraryStore.setState({
        tracks,
        albums: organizeIntoAlbums(all),
        artists: organizeIntoArtists(all, state.artists),
        catalogRevision: state.catalogRevision + 1,
    });

    await LyricsRepository.importSharedLyrics(title, artist, track.id, manifest.lyrics).catch(error => {
        console.warn('[NearbyShare] lyrics import failed', error);
    });
    return { ok: true, message: `De ${event.sender}, con su portada y sus letras.` };
}

export async function handleNearbyReceived(event: NearbyReceivedEvent): Promise<void> {
    let result: { ok: boolean; message: string };
    try {
        result = await importReceivedTrack(event);
    } catch (error) {
        console.error('[NearbyShare] import failed', error);
        result = { ok: false, message: 'No se pudo añadir a la biblioteca.' };
    }
    await finishNearbyReceive(event.transferId, result.ok, result.message);
}
