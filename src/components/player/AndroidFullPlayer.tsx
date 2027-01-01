import { NativeFullPlayerView, type FullPlayerAction } from '@/modules/player-chrome/src';
import { useDynamicColorsWithOptions, usePlayerColors } from '@/src/hooks';
import { usePlayerLyrics } from '@/src/hooks/usePlayerLyrics';
import { searchTidalArtists } from '@/src/services/tidalService';
import { useLibraryStore, usePlayerStore, useNotificationStore } from '@/src/stores';
import { useSettingsStore, type SpectrumTheme } from '@/src/stores/settingsStore';
import { useUIStore } from '@/src/stores/uiStore';
import { useTheme, usePerformanceProfile } from '@/src/theme';
import { deepenAlbumPalette } from '@/src/utils/albumSurface';
import { ensureColorContrast, mixHexColors, pickReadableColor } from '@/src/utils/colorContrast';
import { stayCoverSeed } from '@/src/utils/stayCoverPalette';
import type { LyricsSourceId } from '@/src/services/lyricsSources';
import { canSendNearby, passTracksNearby } from '@/src/services/nearbyShareService';
import { isNearbyShareAvailable } from '@/modules/nearby-share/src';
import { StatusBar } from 'expo-status-bar';
import { useContentPathname, useRouter } from '@/src/navigation/navigation';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Share, StyleSheet, useWindowDimensions, type NativeSyntheticEvent } from 'react-native';
import Animated, { Easing, Extrapolation, interpolate, useAnimatedProps, useAnimatedReaction, useAnimatedStyle, useEvent, useReducedMotion, useSharedValue, withTiming } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { buildPhraseLyricsLines } from './parts/PlayerLyricsLayer';
import { LYRICS_FONT_OPTIONS } from './lyricsFonts';
import { LYRICS_MOTION_OPTIONS } from './lyricsMotionProfiles';
import { getQualityBadge, getTrackTechLabel } from './playerUtils';
import { androidStripMini, ANDROID_STRIP_MINI_HEIGHT, ANDROID_STRIP_MINI_MAX_WIDTH, ANDROID_DOCK_INSET, ANDROID_MINI_OFFSET, ANDROID_MINI_RADIUS, ANDROID_TAB_PATHS, DETAIL_HEIGHT, MINI_HEIGHT,
    TAB_BAR_HEIGHT, MINI_INTRO_MS, isPlayerDetailRoute, miniIntroRise, miniIntroWiden, usesAndroidRail } from './playerLayout';

/** Data/service adapter only. The complete Android player scene is rendered by Kotlin. */
export function AndroidFullPlayer() {
    const { theme, config, isDark } = useTheme();
    const profile = usePerformanceProfile();
    const insets = useSafeAreaInsets();
    const window = useWindowDimensions();
    const router = useRouter();
    const pathname = useContentPathname();
    const track = usePlayerStore(s => s.currentTrack);
    const pending = usePlayerStore(s => s.pendingTrackPreview);
    const visible = usePlayerStore(s => s.playerVisible);
    const isPlaying = usePlayerStore(s => s.isPlaying);
    const isLoading = usePlayerStore(s => s.isLoading);
    const shuffle = usePlayerStore(s => s.shuffleEnabled);
    const repeat = usePlayerStore(s => s.repeatMode);
    const queue = usePlayerStore(s => s.queue);
    const queueIndex = usePlayerStore(s => s.queueIndex);
    const position = usePlayerStore(s => s.positionShared);
    const favorite = useLibraryStore(s => track ? !!s.tracks.get(track.id)?.favorite : false);
    const playlists = useLibraryStore(s => s.playlists);
    const spectrumTheme = useSettingsStore(s => s.spectrumTheme);
    const spectrumDelay = useSettingsStore(s => s.spectrumDelayMs);
    const sources = useSettingsStore(s => s.lyricsSources);
    const lyricsFont = useSettingsStore(s => s.lyricsFont);
    const lyricsTranslate = useSettingsStore(s => s.lyricsTranslate);
    const language = useSettingsStore(s => s.language);
    const blocked = useUIStore(s => s.actionSheetVisible || s.confirmModalVisible);
    const [lyricsVisible, setLyricsVisible] = useState(false);
    const [refreshNonce, setRefreshNonce] = useState(0);
    const backRequest = 0; // Back is handled by the Kotlin navigation container.
    const artistNavigation = useRef(false);
    const expansion = useSharedValue(0);
    useEffect(() => { usePlayerStore.getState().setExpansion(expansion); }, [expansion]);
    useEffect(() => { if (!visible) setLyricsVisible(false); }, [visible]);

    const artwork = track?.artwork || track?.artworkThumb;
    const coverSeed = track ? stayCoverSeed(track.title, track.artist) : undefined;
    const { colors: albumColors } = useDynamicColorsWithOptions(artwork, {
        enabled: profile.enableDynamicColors, deepenDarkBackground: true, alwaysDeepen: true, fallbackSeed: coverSeed,
    });
    const useThemeColors = !profile.enableDynamicColors;
    const colors = useMemo(() => useThemeColors ? deepenAlbumPalette({
        primary: theme.colors.primary, secondary: theme.colors.secondary, background: theme.colors.background,
        text: theme.colors.onSurface, onPrimary: theme.colors.onPrimary, onSurface: theme.colors.onSurface,
        accent: theme.colors.primary, isDark,
    }) : albumColors, [useThemeColors, theme.colors, isDark, albumColors]);
    const protectedColors = usePlayerColors({
        themeBackground: theme.colors.background, themePrimary: theme.colors.primary, isDark,
        shouldUseThemePlayerColors: useThemeColors, playerColors: colors, accentColor: colors.primary, textColor: colors.text,
    });
    const onPrimary = pickReadableColor(colors.primary, [colors.onPrimary, theme.colors.onPrimary, '#05070D', '#FFFFFF']);
    const lyricsState = usePlayerLyrics({ visible, currentTrack: track, refreshNonce, nativeTimeline: true });
    const previewLines = useMemo(() => buildPhraseLyricsLines(lyricsState.displayLyrics),
        [lyricsState.displayLyrics]);
    const lyricsDocument = useMemo(() => JSON.stringify({
        lines: lyricsState.displayLyrics?.lyrics ?? [], previewLines,
    }), [lyricsState.displayLyrics, previewLines]);
    // Line-timed lyrics have no per-word timing, so they must not sweep across the line.
    const lineSynced = useMemo(() => {
        const words = lyricsState.displayLyrics?.lyrics;
        return !!words?.length && words.every(word => word.n === true);
    }, [lyricsState.displayLyrics]);
    const lyricsConfig = useMemo(() => ({
        loading: lyricsState.isLyricsLoading || lyricsState.isDownloadingLrc,
        resolved: lyricsState.hasResolvedLyricsAttempt, hasLyrics: !!lyricsState.displayLyrics?.lyrics.length,
        controlsExpanded: lyricsState.lyricsControlsExpanded, offset: lyricsState.lyricsTimingOffsetMs,
        profile: lyricsState.appliedMotionProfile, motionId: lyricsState.selectedMotionOptionId,
        motionIcon: lyricsState.activeMotionOption?.icon ?? 'water',
        font: lyricsFont, fontLabel: LYRICS_FONT_OPTIONS.find(f => f.id === lyricsFont)?.label ?? 'Clásica',
        // Every lyric found for the track stays selectable; the first one is already showing.
        choiceId: lyricsState.activeSyncedLyricsOption?.id ?? '',
        choiceLabel: lyricsState.activeSyncedLyricsOption
            ? `${lyricsState.activeSyncedLyricsOption.providerLabel} · ${lineSynced ? 'línea' : 'palabra'}` : '',
        lineSynced,
        // Kotlin shows the source's own translations and machine-translates the rest into the app language.
        translate: lyricsTranslate, translateTo: language,
        choices: lyricsState.trackLyricsOptions.map(option => ({
            id: option.id, title: option.trackName ?? option.label, artist: option.artistName ?? track?.artist ?? '',
            album: option.albumName, duration: option.durationSec, provider: option.providerLabel,
            wordLevel: option.wordLevel, exact: option.isExactMatch,
        })),
    }), [lyricsState.isLyricsLoading, lyricsState.isDownloadingLrc, lyricsState.hasResolvedLyricsAttempt,
        lyricsState.displayLyrics, lyricsState.lyricsControlsExpanded, lyricsState.lyricsTimingOffsetMs,
        lyricsState.appliedMotionProfile, lyricsState.selectedMotionOptionId, lyricsState.activeMotionOption,
        lyricsFont, lyricsState.activeSyncedLyricsOption, lyricsState.trackLyricsOptions, lineSynced, track?.artist,
        lyricsTranslate, language]);
    const miniCanPreview = !!pending && (!track || track.id === pending.id ||
        track.source === 'tidal' || track.source === 'tidal_stream' || track.source === 'spotify' || !!track.cloudOnly);
    const miniTrack = miniCanPreview ? pending : track;
    const nearbyReady = useMemo(() => isNearbyShareAvailable(), []);
    const model = useMemo(() => JSON.stringify({
        track: track ? { id: track.id, title: track.title, artist: track.artist, artwork: artwork ?? '',
            duration: track.duration, tech: getTrackTechLabel(track), quality: getQualityBadge(track).label } : null,
        miniTrack: miniTrack ? { id: miniTrack.id, title: miniTrack.title, artist: miniTrack.artist, artwork: pending?.artwork || artwork || '' } : null,
        miniLoading: miniCanPreview || (isLoading && (track?.source === 'tidal' || track?.source === 'tidal_stream')),
        playing: isPlaying, loading: isLoading, shuffle, repeat, favorite, dark: isDark,
        lite: config.lightweightMode || profile.mode === 'lite',
        effects: !config.lightweightMode && profile.enableAnimatedBackgrounds && profile.mode !== 'lite',
        spectrumTheme, spectrumDelay, sources, lyricsState: lyricsConfig,
        playlists: Array.from(playlists.values()).map(p => ({ id: p.id, name: p.name })),
        nearby: nearbyReady && canSendNearby(track),
    }), [track, artwork, pending?.artwork, miniTrack, miniCanPreview, isLoading, isPlaying, shuffle, repeat, favorite, isDark,
        config.lightweightMode, profile.mode, profile.enableAnimatedBackgrounds, spectrumTheme, spectrumDelay, sources, lyricsConfig, playlists, nearbyReady]);
    const palette = useMemo(() => ({
        accent: colors.primary, meshAccent: colors.accent, secondary: colors.secondary, text: colors.text, background: colors.background,
        surface: theme.colors.surface, onPrimary, spectrum: protectedColors.protectedSpectrumGlowColor,
        miniTitle: theme.colors.onSurface,
        miniFill: theme.colors.primaryContainer,
        miniInk: pickReadableColor(theme.colors.primaryContainer, [theme.colors.onPrimaryContainer, theme.colors.onSurface]),
        miniControl: ensureColorContrast(mixHexColors(theme.colors.onSurface, theme.colors.primary, 0.45), theme.colors.surface, {
            minRatio: 4.5, targetColor: theme.colors.onSurface, fallbackColor: theme.colors.onSurface,
        }),
        optionsSurface: theme.colors.surface,
        optionsText: theme.colors.onSurface,
        optionsSecondary: theme.colors.onSurfaceVariant,
        optionsAccent: theme.colors.primary,
        lyricsSurface: protectedColors.lyricsBaseSurface, lyricsText: protectedColors.lyricsTextColor,
        lyricsAccent: protectedColors.protectedAccentColor, lyricsHighlight: protectedColors.lyricsHighlightColor,
        lyricsGlow: protectedColors.protectedGlowColor, lyricsSpectrum: protectedColors.protectedSpectrumGlowColor,
        lyricsInactive: protectedColors.protectedInactiveColor, lyricsSecondary: protectedColors.secondaryLyricsTextColor,
        lyricsRail: protectedColors.motionRailBackground, lyricsBorder: protectedColors.motionRailBorder,
        lyricsChrome: protectedColors.chromeSurfaceColor,
    }), [colors, theme.colors, onPrimary, protectedColors]);
    const queueSnapshot = useMemo(() => {
        const index = queueIndex >= 0 && queueIndex < queue.length ? queueIndex : Math.max(0, queue.findIndex(t => t.id === track?.id));
        const revision = JSON.stringify([queueIndex, queue.map(t => t.id)]);
        const item = (i: number) => ({ index: i, id: queue[i].id, title: queue[i].title, artist: queue[i].artist,
            artwork: queue[i].artworkThumb || (queue[i].artwork?.startsWith('data:') ? '' : queue[i].artwork) || '' });
        return { revision, base: index + 1, current: queue[index] ? item(index) : null,
            upcoming: queue.slice(index + 1).map((_, offset) => item(index + offset + 1)) };
    }, [queue, queueIndex, track?.id]);
    const queueJson = useMemo(() => JSON.stringify(queueSnapshot), [queueSnapshot]);
    // Phones and the folded cover: the mini rests on the bottom dock. Unfolded (wide window, switched live as
    // the device opens or closes) tab pages float it as a round pill centred along the bottom, beside the corner tab strip.
    // Details always get a bottom bar; other unfolded pages without tabs (settings, equalizer) keep the same pill.
    const wide = usesAndroidRail(window.width);
    const mode = isPlayerDetailRoute(pathname) ? 'detail' : !wide ? 'dock' : ANDROID_TAB_PATHS.has(pathname) ? 'strip' : 'floating';
    const rect = useMemo(() => {
        if (mode === 'strip') return androidStripMini(window.width, insets);
        if (mode === 'floating') {
            const height = ANDROID_STRIP_MINI_HEIGHT;
            const width = Math.min(ANDROID_STRIP_MINI_MAX_WIDTH, window.width - 2 * Math.max(ANDROID_DOCK_INSET, insets.left + 8, insets.right + 8));
            return { left: (window.width - width) / 2, width, bottom: insets.bottom + 16, height, radius: height / 2 };
        }
        if (mode === 'detail') return { left: 0, width: window.width, bottom: insets.bottom, height: DETAIL_HEIGHT, radius: 0 };
        const left = Math.max(ANDROID_DOCK_INSET, insets.left + 8); const right = Math.max(ANDROID_DOCK_INSET, insets.right + 8);
        // The dock is 62dp tall, 4dp above the gesture inset (NavigationHostView); the mini clears it by 8dp.
        const bottom = TAB_BAR_HEIGHT + insets.bottom + ANDROID_MINI_OFFSET;
        return { left, width: window.width - left - right, bottom, height: MINI_HEIGHT, radius: ANDROID_MINI_RADIUS };
    }, [mode, window.width, insets]);
    const geometry = useMemo(() => ({ width: window.width, height: window.height, top: insets.top, bottom: insets.bottom,
        miniHeight: rect.height, miniBottom: rect.bottom, miniRadius: rect.radius, miniWidth: rect.width,
    }), [window.width, window.height, insets.top, insets.bottom, rect]);
    const onTransition = useEvent<NativeSyntheticEvent<{ progress: number }>>(event => {
        'worklet'; expansion.value = event.progress;
    }, ['onTransition']);
    // The first song of a session brings the mini in (MiniIntro); later songs only swap its text. Emptying the
    // queue arms it again. Opening the player mid-entrance finishes it at once.
    const intro = useSharedValue(0);
    const hasTrack = !!track;
    const reduceMotion = useReducedMotion();
    useEffect(() => {
        if (!hasTrack) { intro.value = 0; return; }
        intro.value = reduceMotion ? 1 : withTiming(1, { duration: MINI_INTRO_MS, easing: Easing.linear });
    }, [hasTrack, reduceMotion, intro]);
    useAnimatedReaction(() => expansion.value > 0.001, (opening) => { if (opening && intro.value < 1) intro.value = 1; }, [expansion, intro]);
    const animatedProps = useAnimatedProps(() => ({ positionMs: position.value, intro: intro.value }));
    // The collapsed rect glides between route modes; the first one is placed without motion.
    const collapsedLeft = useSharedValue(rect.left); const collapsedWidth = useSharedValue(rect.width);
    const collapsedBottom = useSharedValue(rect.bottom); const collapsedHeight = useSharedValue(rect.height);
    useEffect(() => {
        const glide = { duration: 360, easing: Easing.bezier(0.05, 0.7, 0.1, 1) };
        collapsedLeft.value = withTiming(rect.left, glide); collapsedWidth.value = withTiming(rect.width, glide);
        collapsedBottom.value = withTiming(rect.bottom, glide); collapsedHeight.value = withTiming(rect.height, glide);
    }, [rect, collapsedLeft, collapsedWidth, collapsedBottom, collapsedHeight]);
    const frame = useAnimatedStyle(() => {
        const p = expansion.value; const w = window.width; const h = window.height;
        // Arriving, the collapsed frame is a disc (as wide as it is tall) that climbs in and opens about its centre.
        const t = intro.value; const rise = miniIntroRise(t);
        const collapsedW = interpolate(miniIntroWiden(t), [0, 1], [collapsedHeight.value, collapsedWidth.value]);
        const collapsedL = collapsedLeft.value + (collapsedWidth.value - collapsedW) / 2;
        // The dock's slide: the bar rises and widens, its bottom edge reaching the screen's by 32%.
        return {
            left: collapsedL * (1 - p), width: interpolate(p, [0, 1], [collapsedW, w]),
            height: interpolate(p, [0, 1], [collapsedHeight.value, h]),
            bottom: interpolate(p, [0, 0.32, 1], [collapsedBottom.value, 0, 0], Extrapolation.CLAMP),
            opacity: Math.min(1, t / 0.2),
            transform: [{ translateY: (1 - rise) * 44 }, { scale: 0.6 + 0.4 * rise }],
        };
    }, [window.width, window.height]);

    const openArtist = useCallback(async () => {
        const current = usePlayerStore.getState().currentTrack;
        if (!current?.artist?.trim() || artistNavigation.current) return;
        artistNavigation.current = true;
        usePlayerStore.getState().setPlayerVisible(false);
        try {
            let id = current.artistId?.trim() ?? '';
            if (!/^\d+$/.test(id)) {
                const normalize = (s: string) => s.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, ' ').trim();
                const matches = await searchTidalArtists(current.artist);
                const match = matches.find(a => normalize(a.name) === normalize(current.artist)) ?? matches[0];
                id = match ? String(match.id) : '';
            }
            if (id && pathname !== `/tidal-artist/${id}`) router.navigate({ pathname: '/tidal-artist/[id]', params: { id, name: current.artist } });
        } finally { artistNavigation.current = false; }
    }, [pathname, router]);
    const onAction = useCallback(({ nativeEvent: event }: NativeSyntheticEvent<FullPlayerAction>) => {
        const player = usePlayerStore.getState(); const library = useLibraryStore.getState(); const settings = useSettingsStore.getState();
        const current = player.currentTrack;
        // A queued native action must never operate on a replacement track or stale queue position.
        const trackAction = ['seek', 'favorite', 'artist', 'album', 'share', 'playlistAdd', 'playlistCreate', 'nearbySend'];
        if (trackAction.includes(event.action) && current?.id !== event.trackId) return;
        const run = async () => {
            switch (event.action) {
                case 'open': player.setPlayerVisible(true); break;
                case 'close': player.setPlayerVisible(false); break;
                case 'toggle': await player.togglePlayPause(); break;
                case 'next': await player.next(); break;
                case 'previous': await player.previous(); break;
                case 'seek': if (Number.isFinite(event.position)) await player.seek(event.position!); break;
                case 'shuffle': player.toggleShuffle(); break;
                case 'repeat': player.cycleRepeatMode(); break;
                case 'favorite': if (current) library.toggleFavorite(current.id); break;
                case 'artist': await openArtist(); break;
                case 'album': if (current?.albumId && current.album) { player.setPlayerVisible(false); router.navigate({ pathname: '/tidal-album/[id]', params: { id: current.albumId, name: current.album } }); } break;
                case 'equalizer': player.setPlayerVisible(false); router.push('/equalizer'); break;
                case 'share': if (current) await Share.share({ message: `Check out ${current.title} by ${current.artist} on StaySound!`, title: 'StaySound Shared Track' }); break;
                case 'nearbySend': if (current) await passTracksNearby([current], palette.accent); break;
                case 'playlistAdd': if (current && event.id && library.playlists.has(event.id)) library.addToPlaylist(event.id, current.id); break;
                case 'playlistCreate': if (current && event.name?.trim()) library.addToPlaylist(library.createPlaylist(event.name.trim()), current.id); break;
                case 'lyricsState': setLyricsVisible(!!event.visible); break;
                case 'refreshLyrics': setRefreshNonce(n => n + 1); break;
                case 'lyricsOffset': lyricsState.applyLyricsOffsetStep(event.step ?? 0); break;
                case 'lyricsReset': lyricsState.setLyricsTimingOffsetMs(0); break;
                case 'lyricsControls': lyricsState.setLyricsControlsExpanded(previous => !previous); break;
                case 'lyricsChoice': if (event.id) lyricsState.handleSelectLyricsOption(event.id); break;
                case 'lyricsMotion': if (LYRICS_MOTION_OPTIONS.some(o => o.id === event.id)) lyricsState.setSelectedMotionOptionId(event.id as typeof lyricsState.selectedMotionOptionId); break;
                case 'lyricsTranslate': settings.setLyricsTranslate(!settings.lyricsTranslate); break;
                case 'lyricsFont': { const i = LYRICS_FONT_OPTIONS.findIndex(f => f.id === settings.lyricsFont); settings.setLyricsFont(LYRICS_FONT_OPTIONS[(i + 1) % LYRICS_FONT_OPTIONS.length].id); break; }
                case 'spectrumTheme': if (['aurora', 'columns', 'caustics', 'refractionVeil'].includes(String(event.value))) settings.setSpectrumTheme(event.value as SpectrumTheme); break;
                case 'spectrumDelay': if (typeof event.value === 'number') settings.setSpectrumDelayMs(event.value); break;
                case 'source': if (event.id) settings.setLyricsSourceEnabled(event.id as LyricsSourceId, !!event.enabled); break;
                case 'queuePlay': case 'queueRemove': case 'queueReorder': {
                    if (event.revision !== JSON.stringify([player.queueIndex, player.queue.map(t => t.id)])) return;
                    if (event.action === 'queueReorder') {
                        if (event.from != null && event.to != null && event.from >= 0 && event.to >= 0 && event.from < queueSnapshot.upcoming.length && event.to < queueSnapshot.upcoming.length)
                            await player.reorderQueue(queueSnapshot.base + event.from, queueSnapshot.base + event.to);
                    } else if (event.index != null && player.queue[event.index]?.id === event.id) {
                        if (event.action === 'queuePlay') await player.skipTo(event.index); else player.removeFromQueue(event.index);
                    }
                    break;
                }
            }
        };
        void run().catch(error => { console.error('[NativeFullPlayer]', error); useNotificationStore.getState().showNotification('No se pudo completar la acción', 'error'); });
    }, [openArtist, router, lyricsState, queueSnapshot, palette.accent]);
    if (!NativeFullPlayerView || !track) return null;
    return <>
        <StatusBar hidden={visible} animated style={visible ? 'light' : (isDark ? 'light' : 'dark')} />
        <Animated.View style={[styles.root, frame]}>
            <NativeFullPlayerView style={styles.fill} model={model} visible={visible} blocked={blocked}
                layoutConfig={geometry} palette={palette} queue={queueJson} lyrics={lyricsDocument}
                backRequest={backRequest} onAction={onAction} onTransition={onTransition} animatedProps={animatedProps} />
        </Animated.View>
    </>;
}
const styles = StyleSheet.create({ root: { position: 'absolute', zIndex: 10001, overflow: 'hidden' }, fill: { flex: 1 } });
