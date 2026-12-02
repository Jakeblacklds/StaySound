import type { RemotePlaySearchEvent } from 'react-native-track-player';
import { useLibraryStore } from '../stores/libraryStore';
import { usePlayerStore } from '../stores/playerStore';
import type { Album, Playlist, Track } from '../types/audio';
import { normalizeAutoText as normalize, scoreAutoQuery } from './androidAutoModel';
import { isTrackPlayable } from './trackPlayerService';

const HYDRATION_TIMEOUT_MS = 5000;
const HYDRATION_POLL_MS = 120;

function sleep(ms: number) {
    return new Promise(resolve => setTimeout(resolve, ms));
}

function hasText(value?: string | null): value is string {
    return typeof value === 'string' && value.trim().length > 0;
}

function compareTracks(a: Track, b: Track): number {
    const artist = normalize(a.artist).localeCompare(normalize(b.artist));
    if (artist !== 0) return artist;

    const album = normalize(a.album).localeCompare(normalize(b.album));
    if (album !== 0) return album;

    const trackNumber = (a.trackNumber ?? Number.MAX_SAFE_INTEGER) - (b.trackNumber ?? Number.MAX_SAFE_INTEGER);
    if (trackNumber !== 0) return trackNumber;

    const title = normalize(a.title).localeCompare(normalize(b.title));
    if (title !== 0) return title;

    return (b.dateAdded ?? 0) - (a.dateAdded ?? 0);
}

function dedupeTracks(tracks: Track[]): Track[] {
    const seen = new Set<string>();
    const unique: Track[] = [];

    for (const track of tracks) {
        if (!track?.id || seen.has(track.id)) continue;
        seen.add(track.id);
        unique.push(track);
    }

    return unique;
}

async function ensureStoresReady() {
    const libraryStore = useLibraryStore as typeof useLibraryStore & {
        persist?: {
            rehydrate?: () => Promise<void> | void;
            hasHydrated?: () => boolean;
        };
    };
    const playerStore = usePlayerStore as typeof usePlayerStore & {
        persist?: {
            rehydrate?: () => Promise<void> | void;
            hasHydrated?: () => boolean;
        };
    };

    try {
        await Promise.all([
            libraryStore.persist?.hasHydrated?.() ? undefined : libraryStore.persist?.rehydrate?.(),
            playerStore.persist?.hasHydrated?.() ? undefined : playerStore.persist?.rehydrate?.(),
        ]);
    } catch {
        // Fall back to the current in-memory state if rehydration fails.
    }

    const start = Date.now();
    while (!useLibraryStore.getState()._hasHydrated && Date.now() - start < HYDRATION_TIMEOUT_MS) {
        await sleep(HYDRATION_POLL_MS);
    }

    return useLibraryStore.getState();
}

function getPlaylistTracks(state: ReturnType<typeof useLibraryStore.getState>, playlist: Playlist): Track[] {
    return playlist.trackIds
        .map(trackId => state.tracks.get(trackId))
        .filter((track): track is Track => !!track && isTrackPlayable(track));
}

function getAlbumTracks(state: ReturnType<typeof useLibraryStore.getState>, album: Album): Track[] {
    return album.tracks
        .map(trackId => state.tracks.get(trackId))
        .filter((track): track is Track => !!track && isTrackPlayable(track))
        .sort(compareTracks);
}

function getArtistTracks(state: ReturnType<typeof useLibraryStore.getState>, artistName: string): Track[] {
    const target = normalize(artistName);

    return Array.from(state.tracks.values())
        .filter(track => isTrackPlayable(track) && scoreAutoQuery(target, track.artist) > 0)
        .sort(compareTracks);
}

function findPlaylist(state: ReturnType<typeof useLibraryStore.getState>, playlistName?: string | null): Playlist | null {
    if (!hasText(playlistName)) return null;

    const target = normalize(playlistName);
    const items = Array.from(state.playlists.values());
    return items.find(item => normalize(item.name) === target)
        ?? uniqueMatch(items.filter(item => scoreAutoQuery(target, item.name) > 0));
}

function uniqueMatch<T>(items: T[]): T | null { return items.length === 1 ? items[0] : null; }

function findAlbum(state: ReturnType<typeof useLibraryStore.getState>, albumName?: string | null, artistName?: string | null): Album | null {
    if (!hasText(albumName)) return null;

    const targetAlbum = normalize(albumName);
    const targetArtist = normalize(artistName);

    const candidates = Array.from(state.albums.values()).filter(album => {
        if (!scoreAutoQuery(targetAlbum, album.name)) return false;
        if (targetArtist && !scoreAutoQuery(targetArtist, album.artist)) return false;
        return true;
    });
    return candidates.find(album => normalize(album.name) === targetAlbum) ?? uniqueMatch(candidates);
}

function scoreTrack(track: Track, request: RemotePlaySearchEvent): number {
    const constraints = [[request.title, track.title], [request.artist, track.artist], [request.album, track.album]];
    if (constraints.some(([query, value]) => hasText(query) && !scoreAutoQuery(query, value ?? ''))) return 0;
    const explicitScore = constraints.reduce((sum, [query, value]) => sum + scoreAutoQuery(query, value ?? ''), 0);
    const queryScore = scoreAutoQuery(request.query, track.title, track.artist, track.album);
    return explicitScore || queryScore;
}

function findBestTrack(state: ReturnType<typeof useLibraryStore.getState>, request: RemotePlaySearchEvent): Track | null {
    const tracks = Array.from(state.tracks.values()).filter(isTrackPlayable);
    if (tracks.length === 0) return null;

    const ranked = tracks
        .map(track => ({ track, score: scoreTrack(track, request) }))
        .filter(entry => entry.score > 0)
        .sort((a, b) => {
            if (b.score !== a.score) return b.score - a.score;
            return compareTracks(a.track, b.track);
        });

    if (ranked.length > 1 && ranked[0].score === ranked[1].score
        && normalize(ranked[0].track.title) !== normalize(ranked[1].track.title)) return null;
    return ranked[0]?.track ?? null;
}

async function playSelection(selectedTrack: Track, queue: Track[]): Promise<boolean> {
    if (!selectedTrack?.id) return false;

    const cleanQueue = dedupeTracks(queue);
    const queueContainsSelection = cleanQueue.some(track => track.id === selectedTrack.id);
    const finalQueue = queueContainsSelection ? cleanQueue : [selectedTrack, ...cleanQueue];

    await usePlayerStore.getState().play(selectedTrack, finalQueue);
    return true;
}

export async function playFromMediaId(mediaId: string): Promise<boolean> {
    const state = await ensureStoresReady();
    if (!state.tracks.size) return false;

    const separator = '::track::';
    const context = mediaId?.startsWith('ctx::') ? mediaId.slice(5, mediaId.lastIndexOf(separator)) : undefined;
    const trackId = context ? mediaId.slice(mediaId.lastIndexOf(separator) + separator.length) : mediaId;
    const track = state.tracks.get(trackId);
    if (!track || !isTrackPlayable(track)) return false;
    if (context?.startsWith('playlist::')) {
        const playlist = state.playlists.get(context.slice('playlist::'.length));
        if (playlist) return playSelection(track, getPlaylistTracks(state, playlist));
    }
    if (context?.startsWith('artist::')) {
        const artist = state.artists.get(context.slice('artist::'.length));
        if (artist) return playSelection(track, getArtistTracks(state, artist.name));
    }
    if (context === 'favorites') return playSelection(track, Array.from(state.tracks.values()).filter(item => item.favorite && isTrackPlayable(item)));
    if (context === 'songs') return playSelection(track, Array.from(state.tracks.values()).filter(isTrackPlayable).sort(compareTracks));

    const albumMatch = findAlbum(state, track.album, track.artist);
    const queue = albumMatch ? getAlbumTracks(state, albumMatch) : [track];

    return playSelection(track, queue);
}

export async function playFromSearch(request: RemotePlaySearchEvent): Promise<boolean> {
    const state = await ensureStoresReady();
    if (!state.tracks.size) return false;

    if (!hasText(request.query) && !hasText(request.title) && !hasText(request.artist) && !hasText(request.album) && !hasText(request.playlist)) {
        const player = usePlayerStore.getState();
        const currentTrack = player.currentTrack;
        if (!currentTrack) {
            const recent = player.recentlyPlayed.map(track => state.tracks.get(track.id)).find(track => track && isTrackPlayable(track));
            return recent ? playSelection(recent, [recent]) : false;
        }
        await usePlayerStore.getState().resume();
        return true;
    }

    let focus = normalize(request.focus).split(' ').pop();
    const query = normalize(request.query);
    if (!focus && query && !hasText(request.title) && !hasText(request.artist) && !hasText(request.album) && !hasText(request.playlist)) {
        const exactTitle = Array.from(state.tracks.values()).some(track => isTrackPlayable(track) && normalize(track.title) === query);
        if (!exactTitle && Array.from(state.artists.values()).some(artist => normalize(artist.name) === query)) focus = 'artist';
        else if (!exactTitle && Array.from(state.albums.values()).some(album => normalize(album.name) === query)) focus = 'album';
    }
    if (query === 'favoritos' || query === 'mis favoritos') {
        const favorites = Array.from(state.tracks.values()).filter(track => track.favorite && isTrackPlayable(track));
        return favorites[0] ? playSelection(favorites[0], favorites) : false;
    }

    if (focus === 'playlist' || hasText(request.playlist)) {
        const playlist = findPlaylist(state, request.playlist || request.query);
        if (playlist) {
            const playlistTracks = getPlaylistTracks(state, playlist);
            const selectedTrack = playlistTracks[0];
            if (selectedTrack) {
                return playSelection(selectedTrack, playlistTracks);
            }
        }
    }

    if (focus === 'album' || hasText(request.album)) {
        const album = findAlbum(state, request.album || request.query, request.artist);
        if (album) {
            const albumTracks = getAlbumTracks(state, album);
            const selectedTrack = hasText(request.title)
                ? albumTracks.find(track => normalize(track.title) === normalize(request.title))
                : albumTracks[0];

            if (selectedTrack) {
                return playSelection(selectedTrack, albumTracks);
            }
        }
    }

    if (focus === 'artist' || hasText(request.artist)) {
        const artistTracks = getArtistTracks(state, request.artist || request.query || '');
        if (artistTracks.length > 0) {
            const selectedTrack = hasText(request.title)
                ? artistTracks.find(track => normalize(track.title) === normalize(request.title))
                : artistTracks[0];

            if (selectedTrack) {
                return playSelection(selectedTrack, artistTracks);
            }
        }
    }

    const bestTrack = findBestTrack(state, request);
    if (!bestTrack) return false;

    const albumQueue = findAlbum(state, bestTrack.album, bestTrack.artist);
    const queue = albumQueue ? getAlbumTracks(state, albumQueue) : [bestTrack];

    return playSelection(bestTrack, queue);
}
