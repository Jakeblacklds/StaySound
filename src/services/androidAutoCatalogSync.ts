import { NativeModules, Platform } from 'react-native';
import { generateArtistId } from './metadataService';
import { isTrackPlayable } from './trackPlayerService';
import { usePlayerStore } from '../stores/playerStore';
import { autoQuickAccess } from './androidAutoModel';
import { useLibraryStore } from '../stores/libraryStore';
import type { Album, Artist, Playlist, Track } from '../types/audio';

type AndroidAutoTrack = {
    id: string;
    uri: string;
    fallbackUri?: string;
    title: string;
    artist: string;
    album: string;
    artwork?: string;
    duration?: number;
    favorite: boolean;
};

type AndroidAutoSection = {
    id: string;
    name: string;
    subtitle?: string;
    artwork?: string;
    trackIds: string[];
};

type AndroidAutoCatalogSnapshot = {
    tracks: AndroidAutoTrack[];
    albums: AndroidAutoSection[];
    artists: AndroidAutoSection[];
    playlists: AndroidAutoSection[];
    quickAccess: ReturnType<typeof autoQuickAccess>;
    playback: { currentTrackId?: string; queueIds: string[]; position: number; shuffleEnabled: boolean; repeatMode: string };

};

type AndroidAutoCatalogModule = {
    updateCatalog: (catalogJson: string) => Promise<void>;
    getAutoState?: () => Promise<string>;
    acknowledgeAutoState?: (revision: number) => Promise<void>;
};

const nativeCatalogModule: AndroidAutoCatalogModule | null =
    Platform.OS === 'android' ? NativeModules.StaySoundAndroidAutoCatalog ?? null : null;

let syncTimeout: ReturnType<typeof setTimeout> | null = null;
let lastSerializedCatalog = '';
let syncInFlight: Promise<void> | null = null;
let syncRequested = false;
let retryCount = 0;

async function ensureLibraryStoreReady(): Promise<boolean> {
    const libraryStore = useLibraryStore as typeof useLibraryStore & {
        persist?: {
            rehydrate?: () => Promise<void> | void;
        };
    };

    const state = useLibraryStore.getState();
    if (state._hasHydrated) return true;

    try {
        await libraryStore.persist?.rehydrate?.();
    } catch {
        return useLibraryStore.getState()._hasHydrated;
    }

    return useLibraryStore.getState()._hasHydrated;
}

function normalizeText(value?: string | null): string {
    return value?.trim() || '';
}

function normalizeArtworkUri(value?: string | null): string | undefined {
    const uri = normalizeText(value);
    if (!uri) return undefined;

    // Android Auto/Media3 does not reliably render embedded data URIs.
    if (uri.startsWith('data:')) return undefined;

    if (
        uri.startsWith('content://')
        || uri.startsWith('file://')
        || uri.startsWith('http://')
        || uri.startsWith('https://')
    ) {
        return uri;
    }

    if (uri.startsWith('/')) {
        return `file://${uri}`;
    }

    return undefined;
}

function resolveTrackArtwork(track: Track): string | undefined {
    return normalizeArtworkUri(track.artworkThumb) ?? normalizeArtworkUri(track.artwork);
}

const MEDIA_STORE_AUDIO_RE = /^content:\/\/media\/[^/]+\/audio\/media\/\d+/i;

function normalizeRelativePath(relativePath?: string): string {
    return (relativePath ?? '').replace(/\\/g, '/').replace(/^\/+|\/+$/g, '');
}

function encodePathSegments(pathValue: string): string {
    return pathValue
        .split('/')
        .filter(Boolean)
        .map(segment => encodeURIComponent(segment))
        .join('/');
}

function buildFilePlaybackUri(track: Track): string | undefined {
    const relativePath = normalizeRelativePath(track.relativePath);
    const fileName = (track._filename ?? '').trim();
    if (!relativePath || !fileName) return undefined;

    return `file:///storage/emulated/0/${encodePathSegments(relativePath)}/${encodeURIComponent(fileName)}`;
}

/**
 * Produce a directly-playable URI for the native Android Auto catalog.
 *
 * The car plays from a headless service where content:// MediaStore URIs fail on
 * many devices, so we hand the native player the reconstructed file:// path —
 * mirroring trackPlayerService.resolveNativePlaybackUrl's primary branch. The
 * native side has no access to Expo FileSystem to resolve this at play time, so
 * it must be baked into the catalog snapshot.
 */
function resolvePlaybackUris(track: Track): Pick<AndroidAutoTrack, 'uri' | 'fallbackUri'> {
    const uri = normalizeText(track.uri);

    if (MEDIA_STORE_AUDIO_RE.test(uri)) {
        const fileUri = buildFilePlaybackUri(track);
        if (fileUri) {
            return {
                uri: fileUri,
                // Scoped-storage behavior differs by Android version and vendor.
                // Keep MediaStore as a native fallback if the reconstructed path
                // is not readable from the background playback service.
                fallbackUri: uri,
            };
        }
    }

    if (uri.startsWith('/')) return { uri: `file://${uri}` };

    return { uri };
}

function compareByName<T extends { name: string }>(a: T, b: T): number {
    return a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
}

function compareTracks(a: AndroidAutoTrack, b: AndroidAutoTrack): number {
    const artist = a.artist.localeCompare(b.artist, undefined, { sensitivity: 'base' });
    if (artist !== 0) return artist;

    const album = a.album.localeCompare(b.album, undefined, { sensitivity: 'base' });
    if (album !== 0) return album;

    return a.title.localeCompare(b.title, undefined, { sensitivity: 'base' });
}

function serializeTrack(track: Track): AndroidAutoTrack {
    return {
        id: track.id,
        ...resolvePlaybackUris(track),
        title: normalizeText(track.title) || 'Unknown Title',
        artist: normalizeText(track.artist) || 'Unknown Artist',
        album: normalizeText(track.album) || 'Unknown Album',
        artwork: resolveTrackArtwork(track),
        duration: track.duration,
        favorite: !!track.favorite,
    };
}

function serializeAlbum(album: Album, tracksById: Map<string, AndroidAutoTrack>): AndroidAutoSection {
    return {
        id: album.id,
        name: normalizeText(album.name) || 'Unknown Album',
        subtitle: normalizeText(album.artist) || undefined,
        artwork: normalizeArtworkUri(album.artworkThumb) ?? normalizeArtworkUri(album.artwork),
        trackIds: album.tracks.filter(trackId => tracksById.has(trackId)),
    };
}

function serializeArtist(artist: Artist, sourceTracks: Track[]): AndroidAutoSection {
    const trackIds = sourceTracks
        .filter(track => track.artistId === artist.id || generateArtistId(track.artist) === artist.id || track.artist === artist.name)
        .map(track => track.id);

    return {
        id: artist.id,
        name: normalizeText(artist.name) || 'Unknown Artist',
        artwork: normalizeArtworkUri(artist.artwork),
        trackIds,
    };
}

function serializePlaylist(playlist: Playlist, tracksById: Map<string, AndroidAutoTrack>): AndroidAutoSection {
    return {
        id: playlist.id,
        name: normalizeText(playlist.name) || 'Playlist',
        subtitle: playlist.trackIds.length > 0 ? `${playlist.trackIds.length} tracks` : undefined,
        artwork: normalizeArtworkUri(playlist.artwork),
        trackIds: playlist.trackIds.filter(trackId => tracksById.has(trackId)),
    };
}

function buildCatalogSnapshot(): AndroidAutoCatalogSnapshot {
    const state = useLibraryStore.getState();
    // Only expose tracks the native player can actually start; cloud-only / spotify://
    // / unsupported-container tracks would show in the car but play silence.
    const sourceTracks = Array.from(state.tracks.values()).filter(track => isTrackPlayable(track));
    const tracks = sourceTracks
        .map(serializeTrack)
        .sort(compareTracks);
    const tracksById = new Map(tracks.map(track => [track.id, track]));

    const albums = Array.from(state.albums.values())
        .map(album => serializeAlbum(album, tracksById))
        .filter(album => album.trackIds.length > 0)
        .sort(compareByName);

    const artists = Array.from(state.artists.values())
        .map(artist => serializeArtist(artist, sourceTracks))
        .filter(artist => artist.trackIds.length > 0)
        .sort(compareByName);

    const playlists = Array.from(state.playlists.values())
        .map(playlist => serializePlaylist(playlist, tracksById))
        .filter(playlist => playlist.trackIds.length > 0)
        .sort(compareByName);

    const player = usePlayerStore.getState();
    const quickAccess = autoQuickAccess(sourceTracks, player.recentlyPlayed.map(track => track.id), player.currentTrack?.id);
    const playableIds = new Set(tracksById.keys());
    return {
        tracks, albums, artists, playlists, quickAccess,
        playback: {
            currentTrackId: quickAccess.currentTrackId,
            queueIds: player.queue.map(track => track.id).filter(id => playableIds.has(id)),
            position: Math.max(0, Math.floor(player.position)),
            shuffleEnabled: player.shuffleEnabled,
            repeatMode: player.repeatMode,
        },
    };
}

async function syncCatalog(): Promise<void> {
    if (!nativeCatalogModule || !await ensureLibraryStoreReady()) return;
    // Hydrate before merging car edits, otherwise persisted phone state can overwrite them.
    try {
        if (!usePlayerStore.persist.hasHydrated()) await usePlayerStore.persist.rehydrate();
        const pending = nativeCatalogModule.getAutoState
            ? JSON.parse(await nativeCatalogModule.getAutoState()) as {
                playback?: { currentTrackId: string; queueIds: string[]; orderedQueueIds?: string[] };
                revision: number; favorites: Record<string, boolean>; recentlyPlayedIds?: string[];
                controls?: { shuffleEnabled: boolean; repeatMode: 'off' | 'one' | 'all' };
            } : null;
        if (pending) {
            for (const [id, favorite] of Object.entries(pending.favorites ?? {})) {
                const track = useLibraryStore.getState().tracks.get(id);
                if (track && !!track.favorite !== favorite) useLibraryStore.getState().toggleFavorite(id);
            }
            if (pending.recentlyPlayedIds) {
                const state = useLibraryStore.getState();
                const player = usePlayerStore.getState();
                const ids = [...new Set([...pending.recentlyPlayedIds, ...player.recentlyPlayed.map(track => track.id)])];
                usePlayerStore.setState({ recentlyPlayed: ids.map(id => state.tracks.get(id))
                    .filter((track): track is Track => !!track).slice(0, 50) });
            }
            if (pending.controls) usePlayerStore.setState(pending.controls);
            if (pending.playback) {
                const state = useLibraryStore.getState();
                const queue = pending.playback.queueIds.map(id => state.tracks.get(id))
                    .filter((track): track is Track => !!track);
                usePlayerStore.getState().adoptAndroidAutoQueue(queue, pending.playback.currentTrackId,
                    pending.playback.orderedQueueIds ?? pending.playback.queueIds);
            }
        }
        const serialized = JSON.stringify(buildCatalogSnapshot());
        if (serialized !== lastSerializedCatalog) {
            await nativeCatalogModule.updateCatalog(serialized);
            lastSerializedCatalog = serialized;
        }
        if (pending && (Object.keys(pending.favorites ?? {}).length || pending.controls || pending.recentlyPlayedIds)) {
            // Wait for durable phone writes before acknowledging the car's only copy.
            const libraryOptions = useLibraryStore.persist.getOptions();
            const playerOptions = usePlayerStore.persist.getOptions();
            await Promise.all([
                libraryOptions.storage?.setItem(libraryOptions.name!, {
                    state: libraryOptions.partialize!(useLibraryStore.getState()), version: libraryOptions.version,
                }),
                playerOptions.storage?.setItem(playerOptions.name!, {
                    state: playerOptions.partialize!(usePlayerStore.getState()), version: playerOptions.version,
                }),
            ]);
        }
        if (pending) await nativeCatalogModule.acknowledgeAutoState?.(pending.revision);
        retryCount = 0;
    } catch (error) {
        console.warn('[AndroidAutoCatalog] Failed to sync native catalog:', error);
        // A failed write must remain retryable even when the library is unchanged.
        if (retryCount++ < 3) scheduleAndroidAutoCatalogSync(2000 * retryCount);
    }
}

export function syncAndroidAutoCatalogNow(): Promise<void> {
    // Serialize reads, merges and acknowledgements to prevent overlapping stale writes.
    syncRequested = true;
    if (!syncInFlight) syncInFlight = (async () => {
        do { syncRequested = false; await syncCatalog(); } while (syncRequested);
    })().finally(() => { syncInFlight = null; });
    return syncInFlight;
}

export function scheduleAndroidAutoCatalogSync(delayMs = 400): void {
    if (!nativeCatalogModule) return;

    if (syncTimeout) {
        clearTimeout(syncTimeout);
    }

    syncTimeout = setTimeout(() => {
        syncTimeout = null;
        void syncAndroidAutoCatalogNow();
    }, delayMs);
}
