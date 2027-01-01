import { useLibraryTabRequest } from './libraryTabRequest';
import { useI18n } from '@/src/i18n';
import { useLibraryStore, useNotificationStore, usePlayerStore } from '@/src/stores';
import { getNativeLibraryPlayback } from '@/src/services/nativeLibraryPlayback';
import { resolveRemoteTrackForPlayback } from '@/src/services/remotePlaybackService';
import { passTracksNearby } from '@/src/services/nearbyShareService';
import { PICK_SCAN_FOLDER, pickScanFolder, scanFolderRelativeName } from '@/src/services/scanFolder';
import { useTheme, usePerformanceProfile } from '@/src/theme';
import { Album, Artist, Playlist, Track } from '@/src/types';
import { requireNativeViewManager, requireOptionalNativeModule } from 'expo-modules-core';
import { router } from '@/src/navigation/navigation';
import React, { useCallback, useDeferredValue, useEffect, useMemo } from 'react';
import { Platform, StyleSheet, useWindowDimensions, type NativeSyntheticEvent, type ViewProps } from 'react-native';
import { androidTabPageBottom } from '../../components/player/playerLayout';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

type LibraryAction = {
    action: 'songs' | 'shuffle' | 'albums' | 'artists' | 'artistsVisible' | 'scan' | 'queue'
        | 'playlist' | 'createPlaylist' | 'remove' | 'deleteFile' | 'nearbySend';
    id: string;
    value: string;
};
interface NativeProps extends ViewProps {
    catalog: string;
    appearance: Record<string, string>;
    labels: Record<string, string>;
    currentTrackId: string;
    playing: boolean;
    scanning: boolean;
    requestedTab: string;
    topInset: number;
    bottomInset: number;
    playbackOptions: { shuffle: boolean; contextLimit: number; recentIds: string[] };
    onAction: (event: NativeSyntheticEvent<LibraryAction>) => void;
}

// Old installed APKs can still run an OTA bundle until they install the native build.
export const hasNativeLibrary = Platform.OS === 'android'
    && requireOptionalNativeModule('StaySoundLibraryView') !== null;
const NativeView = hasNativeLibrary
    ? requireNativeViewManager<NativeProps>('StaySoundLibraryView')
    : null;

function values<T,>(source: Map<string, T> | unknown): T[] {
    if (source instanceof Map) return Array.from(source.values()) as T[];
    if (Array.isArray(source)) return source.map(([, item]) => item as T);
    return [];
}

const actionLabels = {
    es: {
        closeSearch: 'Cerrar búsqueda', options: 'Opciones', queue: 'Agregar a cola', queued: 'Agregada a la cola',
        playlist: 'Agregar a playlist', newPlaylist: 'Nueva playlist', playlistName: 'Nombre de la playlist',
        remove: 'Quitar de la biblioteca', deleteFile: 'Borrar del dispositivo', take: 'Quitar', delete: 'Borrar',
        removeMessage: '“{title}” sale de tu biblioteca. El archivo se queda en tu teléfono.',
        deleteFileMessage: '“{title}” se borra de tu teléfono y no se puede recuperar.',
        downloads: 'Descargas', music: 'Música', allFolders: 'Todas las carpetas', pickFolder: 'Elegir carpeta…',
        loadError: 'No se pudo cargar la biblioteca', noResults: 'Sin resultados',
        retry: 'Reintentar', actionError: 'No se pudo completar la acción. Inténtalo de nuevo.',
        favorite: 'Favorita', nowPlaying: 'Reproduciéndose ahora',
        pass: 'Pasar', selectedOne: '1 canción', selectedMany: '{n} canciones', selectAll: 'Todas', selectNone: 'Ninguna',
        cancelSelection: 'Dejar de elegir', picked: 'Elegida', play: 'Reproducir', shuffle: 'Aleatorio',
    },
    en: {
        closeSearch: 'Close search', options: 'Options', queue: 'Add to queue', queued: 'Added to queue',
        playlist: 'Add to playlist', newPlaylist: 'New playlist', playlistName: 'Playlist name',
        remove: 'Remove from library', deleteFile: 'Delete from device', take: 'Remove', delete: 'Delete',
        removeMessage: '“{title}” leaves your library. The file stays on your phone.',
        deleteFileMessage: '“{title}” is deleted from your phone and cannot be recovered.',
        downloads: 'Downloads', music: 'Music', allFolders: 'All folders', pickFolder: 'Choose folder…',
        loadError: 'Could not load the library', noResults: 'No results',
        retry: 'Retry', actionError: 'Could not complete this action. Please try again.',
        favorite: 'Favorite', nowPlaying: 'Now playing',
        pass: 'Pass on', selectedOne: '1 song', selectedMany: '{n} songs', selectAll: 'All', selectNone: 'None',
        cancelSelection: 'Stop choosing', picked: 'Chosen', play: 'Play', shuffle: 'Shuffle',
    },
};

export default function NativeLibraryScreen() {
    const { theme, config, isDark } = useTheme();
    const { t, language, locale } = useI18n();
    const insets = useSafeAreaInsets();
    const { width } = useWindowDimensions();
    const performance = usePerformanceProfile();
    const shuffle = usePlayerStore(s => s.shuffleEnabled);
    const recent = usePlayerStore(s => s.recentlyPlayed);
    const playbackOptions = useMemo(() => ({
        shuffle, contextLimit: performance.queueContextLimit, recentIds: recent.map(track => track.id),
    }), [shuffle, performance.queueContextLimit, recent]);
    const tracks = useLibraryStore(s => s.tracks);
    const albums = useLibraryStore(s => s.albums);
    const artists = useLibraryStore(s => s.artists);
    const playlists = useLibraryStore(s => s.playlists);
    const scanning = useLibraryStore(s => s.isScanning);
    const scanFolder = useLibraryStore(s => s.scanFolder);
    const requestedTab = useLibraryTabRequest(s => s.value);
    const currentTrackId = usePlayerStore(s => s.currentTrack?.id ?? '');
    const playing = usePlayerStore(s => s.isPlaying);

    // Native display/playback snapshots are prepared once per catalog revision. Scroll, search,
    // tab selection, row recycling and image loading are entirely owned by Kotlin.
    const snapshot = useMemo(() => ({ tracks, albums, artists, playlists }), [tracks, albums, artists, playlists]);
    const deferred = useDeferredValue(snapshot);
    const catalog = useMemo(() => JSON.stringify({
        songs: values<Track>(deferred.tracks).map(track => ({
            id: track.id, title: track.title, uri: track.uri, artist: track.artist, album: track.album,
            format: track.format, codec: track.codec, cloudOnly: track.cloudOnly,
            artworkThumb: track.artworkThumb, sampleRate: track.sampleRate, bitDepth: track.bitDepth, quality: track.quality,
            subtitle: track.album && track.album !== 'Unknown Album' ? `${track.artist} - ${track.album}` : track.artist,
            artwork: track.artworkThumb || track.artwork || '', fallbackArtwork: track.artwork || '',
            duration: track.duration, favorite: !!track.favorite,
        })),
        albums: values<Album>(deferred.albums).map(album => ({
            id: album.id, title: album.name, subtitle: album.artist,
            artwork: album.artworkThumb || album.artwork || '', fallbackArtwork: album.artwork || '',
        })),
        artists: values<Artist>(deferred.artists).map(artist => ({
            id: artist.id, title: artist.name, artwork: artist.artwork || '', count: artist.albumCount,
        })),
        playlists: values<Playlist>(deferred.playlists).sort((a, b) => b.updatedAt - a.updatedAt)
            .map(playlist => ({ id: playlist.id, name: playlist.name })),
    }), [deferred]);

    const labels = useMemo(() => {
        const result: Record<string, string> = {
            ...actionLabels[language], locale,
            album: language === 'es' ? 'álbum' : 'album',
            title: t('library.title'), search: t('library.searchPlaceholder'),
            songs: t('library.tab.songs'), albums: t('library.tab.albums'), artists: t('library.tab.artists'),
            scan: t('library.scanAction'), scanning: t('settings.library.scanning'), scanWhere: t('scan.where'),
            cancel: t('common.cancel'), create: t('common.create'),
            scanFolder, scanFolderName: scanFolderRelativeName(scanFolder),
        };
        for (const [tab, key] of [['songs', 'emptySongs'], ['albums', 'emptyAlbums'], ['artists', 'emptyArtists']] as const) {
            result[`${tab}.none.title`] = t(`library.${key}.none.title`);
        }
        return result;
    }, [language, locale, t, theme.colors.primary, scanFolder]);
    useEffect(() => {
        const subscription = getNativeLibraryPlayback()?.addListener('onPlaybackFailed', () => {
            useNotificationStore.getState().showNotification(actionLabels[language].actionError, 'error');
        });
        return () => subscription?.remove();
    }, [language, t]);

    const appearance = useMemo(() => ({
        motion: config.lightweightMode || performance.mode === 'lite' ? 'off' : 'on',
        dark: String(isDark),
        background: theme.colors.background, surface: theme.colors.surface,
        primary: theme.colors.primary, onPrimary: theme.colors.onPrimary, primaryContainer: theme.colors.primaryContainer,
        onPrimaryContainer: theme.colors.onPrimaryContainer, onBackground: theme.colors.onBackground,
        surfaceVariant: theme.colors.surfaceVariant, onSurface: theme.colors.onSurface,
        onSurfaceVariant: theme.colors.onSurfaceVariant, outline: theme.colors.outline,
        outlineVariant: theme.colors.outlineVariant || '', error: theme.colors.error,
    }), [theme.colors, isDark, config.lightweightMode, performance.mode]);

    const onAction = useCallback(({ nativeEvent: event }: NativeSyntheticEvent<LibraryAction>) => {
        const library = useLibraryStore.getState();
        const player = usePlayerStore.getState();
        const run = async () => {
            switch (event.action) {
                case 'albums':
                    if (library.albums.has(event.id)) router.push({ pathname: '/album/[id]', params: { id: event.id } });
                    return;
                case 'artists':
                    if (library.artists.has(event.id)) router.push({ pathname: '/artist/[id]', params: { id: event.id } });
                    return;
                case 'artistsVisible':
                    if (!library.isScanning) await library.refreshArtistPhotos();
                    return;
                case 'shuffle': {
                    const songs = values<Track>(library.tracks).sort((a, b) => a.title.localeCompare(b.title, locale));
                    if (!songs.length) return;
                    if (!player.shuffleEnabled) player.toggleShuffle();
                    await player.play(songs[Math.floor(Math.random() * songs.length)], songs);
                    return;
                }
                case 'scan': {
                    if (library.isScanning) return;
                    const folder = event.value === PICK_SCAN_FOLDER ? await pickScanFolder() : event.value;
                    if (folder !== null) await library.scanLibrary(folder);
                    return;
                }
                case 'nearbySend': {
                    // In the order they were chosen; a song deleted meanwhile just drops out.
                    const songs = event.value.split(',').map(id => library.tracks.get(id)).filter((item): item is Track => !!item);
                    await passTracksNearby(songs, theme.colors.primary);
                    return;
                }
            }
            // Resolve from the latest store: deletion or a rescan can race a native tap.
            const track = library.tracks.get(event.id);
            if (!track) return;
            switch (event.action) {
                case 'songs':
                    await player.play(track, values<Track>(library.tracks).sort((a, b) => a.title.localeCompare(b.title, locale)));
                    break;
                case 'queue':
                    if (await player.addToQueue(await resolveRemoteTrackForPlayback(track))) useNotificationStore.getState().showNotification(
                        `${actionLabels[language].queued} · ${track.title}`, 'success');
                    break;
                case 'playlist':
                    if (library.playlists.has(event.value)) library.addToPlaylist(event.value, track.id);
                    break;
                case 'createPlaylist': {
                    const name = event.value.trim();
                    if (name) library.addToPlaylist(library.createPlaylist(name), track.id);
                    break;
                }
                case 'remove': await library.deleteTrack(track.id, false); break;
                case 'deleteFile': await library.deleteTrack(track.id, true); break;
            }
        };
        void run().catch(error => {
            console.error('[NativeLibrary]', error);
            useNotificationStore.getState().showNotification(actionLabels[language].actionError, 'error');
        });
    }, [language, locale, t]);

    if (!NativeView) return null;
    // The navigation slot sizes only its direct child, so the Kotlin view must be that child.
    return <NativeView style={styles.screen} catalog={catalog} labels={labels} appearance={appearance}
        currentTrackId={currentTrackId} playing={playing} scanning={scanning} requestedTab={requestedTab} topInset={insets.top} bottomInset={androidTabPageBottom(width, 120, insets.bottom)}
        onAction={onAction} playbackOptions={playbackOptions} />;
}
const styles = StyleSheet.create({ screen: { flex: 1 } });
