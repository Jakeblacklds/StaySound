import { useArtistInfo, useDynamicColors } from '@/src/hooks';
import { useI18n } from '@/src/i18n';
import { generateArtistId } from '@/src/services/metadataService';
import { passTracksNearby } from '@/src/services/nearbyShareService';
import { useLibraryStore, useNotificationStore, usePlayerStore } from '@/src/stores';
import { usePerformanceProfile, useTheme } from '@/src/theme';
import { ensureColorContrast, mixHexColors, pickReadableColor } from '@/src/utils/colorContrast';
import { Track } from '@/src/types';
import { requireNativeViewManager, requireOptionalNativeModule } from 'expo-modules-core';
import { router, useFocusEffect } from '@/src/navigation/navigation';
import React, { useCallback, useDeferredValue, useMemo, useRef } from 'react';
import { Platform, StatusBar, StyleSheet, type NativeSyntheticEvent, type ViewProps } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

type Kind = 'artist' | 'album';
type DetailAction = { action: 'play' | 'shuffle' | 'artist' | 'queue' | 'album' | 'back' | 'nearbySend'; kind: Kind; detailId: string; id: string; trackIds: string[] };
interface NativeProps extends ViewProps {
    catalog: string;
    selection: string;
    artistInfo: Record<string, string>;
    appearance: Record<string, string>;
    labels: Record<string, string>;
    currentTrackId: string;
    playing: boolean;
    topInset: number;
    bottomInset: number;
    onAction: (event: NativeSyntheticEvent<DetailAction>) => void;
}

// Feature detection keeps OTA bundles usable on older APKs, iOS and web.
export const hasNativeDetails = Platform.OS === 'android'
    && requireOptionalNativeModule('StaySoundDetailView') !== null;
const NativeView = hasNativeDetails ? requireNativeViewManager<NativeProps>('StaySoundDetailView') : null;
const labelsByLanguage = {
    es: { song: 'canción', songs: 'canciones', album: 'Álbum', albums: 'Álbumes',
        topSongs: 'Canciones', play: 'Reproducir', shuffle: 'Aleatorio', back: 'Volver', queue: 'Agregar a cola', cancel: 'Cerrar',
        about: 'Biografía', more: 'Leer más', less: 'Leer menos',
        notFound: 'Ya no está en tu biblioteca', empty: 'Sin canciones',
        error: 'No se pudo cargar', retry: 'Reintentar', actionError: 'No se pudo completar la acción',
        nowPlaying: 'Reproduciéndose ahora', favorite: 'Favorita', pass: 'Pasar a alguien cerca' },
    en: { song: 'song', songs: 'songs', album: 'Album', albums: 'Albums',
        topSongs: 'Songs', play: 'Play', shuffle: 'Shuffle', back: 'Back', queue: 'Add to queue', cancel: 'Close',
        about: 'Biography', more: 'Read more', less: 'Read less',
        notFound: 'No longer in your library', empty: 'No songs',
        error: 'Could not load', retry: 'Retry', actionError: 'Could not complete this action',
        nowPlaying: 'Now playing', favorite: 'Favorite', pass: 'Pass to someone nearby' },
};

export default function NativeDetailScreen({ kind, id }: { kind: Kind; id: string }) {
    const { theme, config, isDark } = useTheme();
    const performance = usePerformanceProfile();
    const { language } = useI18n();
    const insets = useSafeAreaInsets();
    const tracks = useLibraryStore(s => s.tracks);
    const albums = useLibraryStore(s => s.albums);
    const artists = useLibraryStore(s => s.artists);
    const currentTrackId = usePlayerStore(s => s.currentTrack?.id || '');
    const playing = usePlayerStore(s => s.isPlaying);
    const artist = kind === 'artist' ? artists.get(id) : undefined;
    const album = kind === 'album' ? albums.get(id) : undefined;
    const { info, isLoading } = useArtistInfo(artist?.name);
    const artwork = artist?.artwork || (kind === 'artist' ? info?.photo_url : album?.artwork || album?.artworkThumb);
    const { colors } = useDynamicColors(artwork || undefined, {
        enabled: performance.enableDynamicColors && config.dynamicColors, applyToTheme: false,
    });
    const snapshot = useMemo(() => ({ tracks, albums, artists }), [tracks, albums, artists]);
    const deferred = useDeferredValue(snapshot);
    // Only metadata and canonical relationships cross the bridge; Kotlin selects and lists.
    const catalog = useMemo(() => JSON.stringify({
        songs: Array.from(deferred.tracks.values(), track => ({
            id: track.id, title: track.title, artist: track.artist, album: track.album,
            artistId: track.artistId, canonicalArtistId: generateArtistId(track.artist),
            artwork: track.artwork || '', thumbnail: track.artworkThumb || '',
            duration: track.duration, favorite: !!track.favorite,
        })),
        albums: Array.from(deferred.albums.values(), item => ({
            id: item.id, title: item.name, artist: item.artist, trackIds: item.tracks,
            artwork: item.artwork || '', thumbnail: item.artworkThumb || '',
        })),
        artists: Array.from(deferred.artists.values(), item => ({
            id: item.id, name: item.name, artwork: item.artwork || '', albumIds: item.albums,
        })),
    }), [deferred]);
    const selection = useMemo(() => JSON.stringify({ kind, id }), [kind, id]);
    const artistInfo = useMemo(() => ({
        photo: info?.photo_url || '', biography: info?.biography || '', loading: String(isLoading),
    }), [info, isLoading]);
    const appearance = useMemo(() => {
        const useLocalPalette = performance.enableDynamicColors && config.dynamicColors;
        const primary = isDark
            ? (useLocalPalette ? ensureColorContrast(colors.primary, theme.colors.background, {
                minRatio: 4.5, targetColor: '#FFFFFF', fallbackColor: theme.colors.primary,
            }) : theme.colors.primary)
            : (useLocalPalette ? ensureColorContrast(colors.primary, theme.colors.background, {
                minRatio: 4.5, targetColor: '#0B0B0C', fallbackColor: theme.colors.primary,
            }) : theme.colors.primary);
        const onPrimary = pickReadableColor(primary, ['#FFFFFF', '#0B0B0C', theme.colors.onPrimary]);
        const paletteBackground = isDark
            ? (useLocalPalette ? colors.background : theme.colors.background)
            : (useLocalPalette ? mixHexColors(theme.colors.background, colors.primary, 0.14) : theme.colors.background);
        return {
            background: theme.colors.background,
            surface: theme.colors.surfaceVariant,
            outlineVariant: theme.colors.outlineVariant || '',
            primary,
            onPrimary,
            text: isDark ? (useLocalPalette ? colors.text : theme.colors.onBackground) : theme.colors.onBackground,
            paletteBackground,
            dark: String(isDark),
            motion: config.lightweightMode ? 'off' : 'on',
            lightweight: String(config.lightweightMode || !performance.enableAnimatedBackgrounds),
        };
    }, [theme.colors, colors, isDark, config.dynamicColors, config.lightweightMode, performance.enableDynamicColors, performance.enableAnimatedBackgrounds]);
    const focused = useRef(false);
    useFocusEffect(useCallback(() => { focused.current = true; return () => { focused.current = false; }; }, []));
    const onAction = useCallback(({ nativeEvent: event }: NativeSyntheticEvent<DetailAction>) => {
        if (!focused.current || event.kind !== kind || event.detailId !== id) return;
        const library = useLibraryStore.getState();
        const player = usePlayerStore.getState();
        const run = async () => {
            if (event.action === 'back') { router.back(); return; }
            if (event.action === 'album') {
                if (kind === 'artist' && library.artists.get(id)?.albums.includes(event.id) && library.albums.has(event.id)) {
                    router.push({ pathname: '/album/[id]', params: { id: event.id } });
                }
                return;
            }
            if (event.action === 'artist') {
                if (library.artists.has(event.id)) router.push({ pathname: '/artist/[id]', params: { id: event.id } });
                return;
            }
            // Validate stale taps against live state. Native order remains the playback context.
            const members = kind === 'artist' ? library.getTracksByArtist(id) : library.getTracksByAlbum(id);
            const allowed = new Set(members.map(track => track.id));
            if (event.action === 'nearbySend') {
                const songs = Array.from(new Set(event.trackIds)).filter(trackId => allowed.has(trackId))
                    .map(trackId => library.tracks.get(trackId)).filter((item): item is Track => !!item);
                await passTracksNearby(songs, theme.colors.primary);
                return;
            }
            const track = library.tracks.get(event.id);
            if (!track || !allowed.has(track.id)) return;
            if (event.action === 'queue') { await player.addToQueue(track); return; }
            if (event.action === 'play' || event.action === 'shuffle') {
                if (event.action === 'shuffle' && !player.shuffleEnabled) player.toggleShuffle();
                const context = Array.from(new Set(event.trackIds))
                    .filter(trackId => allowed.has(trackId)).map(trackId => library.tracks.get(trackId))
                    .filter((item): item is Track => !!item);
                if (context.some(item => item.id === track.id)) await player.play(track, context);
            }
        };
        void run().catch(error => {
            console.error('[NativeDetail]', error);
            useNotificationStore.getState().showNotification(labelsByLanguage[language].actionError, 'error');
        });
    }, [kind, id, language, theme.colors.primary]);

    if (!NativeView) return null;
    // The Kotlin container owns Android hardware and predictive Back.
    return <>
        <StatusBar barStyle={isDark ? 'light-content' : 'dark-content'} />
        <NativeView style={styles.screen} catalog={catalog} selection={selection} artistInfo={artistInfo}
            appearance={appearance} labels={labelsByLanguage[language]} currentTrackId={currentTrackId} playing={playing}
            topInset={insets.top} bottomInset={120 + insets.bottom} onAction={onAction} />
    </>;
}
const styles = StyleSheet.create({ screen: { flex: 1 } });
