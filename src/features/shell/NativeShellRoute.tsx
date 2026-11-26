import { NativeShellScreen } from '@/modules/android-shell/src';
import { LyricsRepository } from '@/src/services/lyricsRepository';
import { useSettingsStore } from '@/src/stores/settingsStore';
import { usePlayerStore } from '@/src/stores/playerStore';
import { useTheme } from '@/src/theme';
import type { AppleWordLyricsCandidate } from '@/src/services/lyricsRepository';
import { useLyricsChoiceStore } from '@/src/stores/lyricsChoiceStore';
import { useIsFocused } from '@/src/navigation/navigation';
import { router } from '@/src/navigation/navigation';
import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useAnimatedProps } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

export default function NativeShellRoute({ kind }: { kind: 'lyrics' | 'modal' }) {
    const track = usePlayerStore(s => s.currentTrack);
    const playing = usePlayerStore(s => s.isPlaying);
    const position = usePlayerStore(s => s.positionShared);
    const lyricsSources = useSettingsStore(s => s.lyricsSources);
    const { theme, isDark } = useTheme();
    const insets = useSafeAreaInsets();
    const focused = useIsFocused();
    const [karaoke, setKaraoke] = useState(true);
    const identity = JSON.stringify([track?.id, track?.title, track?.artist]);
    const [result, setResult] = useState<{ identity: string; choices: AppleWordLyricsCandidate[]; error?: boolean } | null>(null);
    const chosen = useLyricsChoiceStore(s => (track ? s.byTrack[track.id] : undefined));
    const closing = useRef(false);
    useEffect(() => { if (focused) closing.current = false; }, [focused]);
    useEffect(() => {
        if (kind !== 'lyrics' || !track?.title || !track.artist) {
            setResult(null);
            return;
        }
        let cancelled = false;
        const loadLyrics = async () => {
            try {
                // Same providers and ranking as the Android player and Tauri: word timing first,
                // then line by line, with every other lyric kept for the picker.
                const choices = await LyricsRepository.resolveLyricsChoices(
                    track.title.trim(), track.artist.trim(), track.album?.trim(),
                    track.duration ? track.duration / 1000 : undefined, track.id,
                    (track as { isrc?: string }).isrc, lyricsSources,
                );
                if (!cancelled) setResult({ identity, choices });
            } catch {
                if (!cancelled) setResult({ identity, choices: [], error: true });
            }
        };
        void loadLyrics();
        return () => { cancelled = true; };
    }, [kind, identity, lyricsSources, track?.album, track?.artist, track?.duration, track?.id, track?.title]);
    const resolved = result?.identity === identity;
    const choices = useMemo(() => (resolved ? result.choices : []), [resolved, result]);
    const selected = choices.find(option => option.id === chosen) ?? choices[0] ?? null;
    const payload = selected?.payload ?? null;
    const lineSynced = !!payload?.lyrics.length && payload.lyrics.every(word => word.n === true);
    const loading = kind === 'lyrics' && !!track?.title && !!track.artist && !resolved;
    const id = kind === 'lyrics' ? identity : 'modal';
    const model = useMemo(() => JSON.stringify({
        kind, id, title: kind === 'lyrics' ? track?.title || 'Lyrics' : 'StaySound',
        artist: track?.artist || 'Unknown Artist', playing, karaoke, loading,
        hasLyrics: !!payload?.lyrics.length, offset: payload?.meta.offset || 0, lineSynced,
        message: resolved && result?.error ? 'No se pudieron cargar las letras.' : 'No hay lyrics para esta cancion',
        choiceId: selected?.id ?? '',
        choices: choices.map(option => ({
            id: option.id, title: option.trackName ?? option.label, artist: option.artistName ?? track?.artist ?? '',
            album: option.albumName, duration: option.durationSec, provider: option.providerLabel,
            wordLevel: option.wordLevel, exact: option.isExactMatch,
        })),
        colors: theme.colors, dark: isDark,
    }), [kind, id, track?.title, track?.artist, playing, karaoke, loading, payload, lineSynced, resolved, result?.error,
        selected?.id, choices, theme.colors, isDark]);
    const lyrics = useMemo(() => JSON.stringify(payload?.lyrics || []), [payload]);
    const animatedProps = useAnimatedProps(() => ({ positionMs: position.value }));
    return NativeShellScreen ? <NativeShellScreen style={{ flex: 1 }} model={model} lyrics={lyrics}
        active={focused} topInset={insets.top} bottomInset={insets.bottom} animatedProps={animatedProps}
        onAction={({ nativeEvent: event }) => {
            if (!focused || closing.current || event.id !== id || event.kind !== kind) return;
            if (event.action === 'back') {
                closing.current = true;
                if (router.canGoBack()) router.back(); else router.replace('/');
            } else if (event.action === 'mode') setKaraoke(value => !value);
            else if (event.action === 'choice' && event.value && track?.id
                && choices.some(option => option.id === event.value)) useLyricsChoiceStore.getState().choose(track.id, String(event.value));
            else if (event.action === 'seek' && Number.isFinite(event.position)
                && JSON.stringify([usePlayerStore.getState().currentTrack?.id, usePlayerStore.getState().currentTrack?.title,
                    usePlayerStore.getState().currentTrack?.artist]) === identity) {
                void usePlayerStore.getState().seek(Math.max(0, event.position! - (payload?.meta.offset || 0)));
            }
        }} /> : null;
}
