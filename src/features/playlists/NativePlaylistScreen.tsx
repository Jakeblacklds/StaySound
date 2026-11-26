import { requestSoulseekAuth } from '@/src/features/tidal/hooks/useSoulseekCredentials';
import { normalizeCardImageUri } from '@/src/features/tidal/model/tidalScreenUtils';
import { useTidalDownload } from '@/src/hooks';
import { useI18n } from '@/src/i18n';
import { passTracksNearby } from '@/src/services/nearbyShareService';
import { cloudTrackFromTidal, playResolvedRemoteTrack, resolveRemoteTrackForDownload, resolveRemoteTrackForPlayback } from '@/src/services/remotePlaybackService';
import { getSoulseekCredentials, SoulseekCompressedFallbackError } from '@/src/services/soulseekDownloadService';
import { commitImportedSpotifyPlaylist, previewSpotifyPlaylistFromUrl } from '@/src/services/spotifyChartsService';
import { searchTidal, searchTidalCatalogAll } from '@/src/services/tidalService';
import { useLibraryStore, usePlayerStore } from '@/src/stores';
import { useTheme } from '@/src/theme';
import { Track } from '@/src/types';
import type { TidalTrack } from '@/src/types/audio';
import * as Clipboard from 'expo-clipboard';
import * as FileSystem from 'expo-file-system/legacy';
import { requireNativeViewManager, requireOptionalNativeModule } from 'expo-modules-core';
import { router, useFocusEffect } from '@/src/navigation/navigation';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Platform, StyleSheet, useWindowDimensions, type NativeSyntheticEvent, type ViewProps } from 'react-native';
import { androidTabPageBottom } from '../../components/player/playerLayout';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

type Screen = 'list' | 'detail' | 'create';
type Action = { action: string; screen: Screen; playlistId: string; id: string; memberId: string;
  targetId: string; name: string; description: string; artwork: string; requestId: string; trackIds: string[] };
interface NativeProps extends ViewProps {
  catalog: string; selection: string; appearance: Record<string, string>; labels: Record<string, string>;
  playback: string; downloads: string; discover: string; response: string; topInset: number; bottomInset: number;
  onAction: (event: NativeSyntheticEvent<Action>) => void;
}
export const hasNativePlaylists = Platform.OS === 'android' && requireOptionalNativeModule('StaySoundPlaylistView') !== null;
const NativeView = hasNativePlaylists ? requireNativeViewManager<NativeProps>('StaySoundPlaylistView') : null;
const covers = `${FileSystem.documentDirectory}playlist_covers/`;
const spotifyUrl = (value: string) => /(spotify\.com\/playlist\/|spotify:playlist:)/i.test(value.trim());

// Use the store's existing local/remote matching; retain the relationship ID for removals.
function entries(state: ReturnType<typeof useLibraryStore.getState>, id: string) {
  const cloud = state.cloudPlaylistTracks.get(id);
  const memberIds = state.playlists.get(id)?.trackIds.filter(key => state.tracks.has(key) || cloud?.has(key)) ?? [];
  return state.getPlaylistTracks(id).map((track, index) => ({ memberId: memberIds[index], track }));
}
function metadata(track: Track) {
  return { id: track.id, title: track.title, artist: track.artist, album: track.album,
    artwork: track.artwork || track.artworkThumb || '', duration: track.duration, dateAdded: track.dateAdded,
    remote: !!track.cloudOnly, playable: !track.cloudOnly || !!(track.spotifyId || track.tidalId),
    tidalId: String(track.tidalId ?? ''), spotifyId: track.spotifyId ?? '' };
}

const catalogSong = (track: TidalTrack) => ({ id: String(track.id), title: track.title, artist: track.artist,
  album: track.album, artwork: normalizeCardImageUri(track.artworkUrl) || '', duration: track.durationMs });
const downloadable = (track: Track) => !!track.cloudOnly && !!(track.spotifyId || track.tidalId);
type CatalogSearch = { requestId: number; query: string; status: 'ready' | 'error'; error?: string; tracks: ReturnType<typeof catalogSong>[] };
type Batch = { total: number; done: number; current: string; queue: string[] };

export default function NativePlaylistScreen({ screen, id = '' }: { screen: Screen; id?: string }) {
  const { theme, config, isDark } = useTheme();
  const { t } = useI18n();
  const insets = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  const playlists = useLibraryStore(s => s.playlists);
  const tracks = useLibraryStore(s => s.tracks);
  const cloud = useLibraryStore(s => s.cloudPlaylistTracks);
  const current = usePlayerStore(s => s.currentTrack);
  const isPlaying = usePlayerStore(s => s.isPlaying);
  // The same Soulseek route Buscar downloads through; progress is keyed by catalogue ID.
  const { downloads, downloadFromSoulseek, cancelDownload } = useTidalDownload();
  const [resolving, setResolving] = useState<ReadonlySet<string>>(new Set());
  const [resolved, setResolved] = useState<Record<string, number>>({});
  const [finished, setFinished] = useState<ReadonlySet<string>>(new Set());
  const [batch, setBatch] = useState<Batch | null>(null);
  const batchRun = useRef<{ cancelled: boolean; skip: Set<string> } | null>(null);
  const resolvingRef = useRef(new Set<string>());
  const resolvedRef = useRef(new Map<string, number>());
  const [search, setSearch] = useState<CatalogSearch | null>(null);
  const [suggestions, setSuggestions] = useState<{ loading: boolean; tracks: ReturnType<typeof catalogSong>[] }>({ loading: false, tracks: [] });
  const found = useRef(new Map<string, TidalTrack>());
  const offered = useRef(new Map<string, TidalTrack>());
  const searchGeneration = useRef(0);
  const suggestionGeneration = useRef(0);
  const [response, setResponse] = useState('{}');
  const focused = useRef(false);
  const mounted = useRef(true);
  const importBusy = useRef(false);
  const lastClipboard = useRef('');
  const drafts = useRef(new Map<string, string>());
  const canceledDrafts = useRef(new Set<string>());
  const pickerBusy = useRef(false);
  useFocusEffect(useCallback(() => { focused.current = true; return () => { focused.current = false; }; }, []));
  const cleanupCover = useCallback(async (uri: string) => {
    if (!uri.startsWith(covers) || Array.from(useLibraryStore.getState().playlists.values()).some(p => p.artwork === uri)) return;
    await FileSystem.deleteAsync(uri, { idempotent: true }).catch(() => {});
  }, []);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false; searchGeneration.current++; suggestionGeneration.current++;
      if (batchRun.current) batchRun.current.cancelled = true;
      for (const uri of drafts.current.values()) void cleanupCover(uri); drafts.current.clear();
    };
  }, [cleanupCover]);
  const reply = useCallback((value: Record<string, unknown>) => {
    if (mounted.current) setResponse(JSON.stringify({ ...value, nonce: `${Date.now()}_${Math.random()}` }));
  }, []);
  const members = useMemo(() => screen === 'detail' ? entries(useLibraryStore.getState(), id) : [],
    [playlists, tracks, cloud, screen, id]);
  const catalog = useMemo(() => JSON.stringify({
    playlists: Array.from(playlists.values(), p => ({ id: p.id, name: p.name, description: p.description,
      artwork: p.artwork, updatedAt: p.updatedAt, readonly: !!p.readonly, entries: screen === 'detail' && p.id === id
      ? members.map(e => ({ memberId: e.memberId, song: metadata(e.track) })) : [] })),
    library: screen === 'detail' ? Array.from(tracks.values(), metadata) : [],
  }), [playlists, tracks, members, screen, id]);
  const selection = useMemo(() => JSON.stringify({ screen, id }), [screen, id]);
  const appearance = useMemo(() => ({ background: theme.colors.background, surface: theme.colors.surface,
    surfaceVariant: theme.colors.surfaceVariant, primary: theme.colors.primary, secondary: theme.colors.secondary, onPrimary: theme.colors.onPrimary,
    text: theme.colors.onBackground, subtle: theme.colors.onSurfaceVariant, outline: theme.colors.outline,
    outlineVariant: theme.colors.outlineVariant || '', error: theme.colors.error,
    dark: String(isDark), motion: config.lightweightMode ? 'off' : 'on', lightweight: String(config.lightweightMode) }), [theme, config.lightweightMode, isDark]);
  const labels = useMemo(() => ({ title: t('playlists.title'), emptyTitle: t('playlists.empty.title'),
    emptyDescription: t('playlists.empty.description'), create: t('playlists.create') }), [t]);
  const playback = useMemo(() => JSON.stringify({ id: current?.id ?? '', tidalId: String(current?.tidalId ?? ''),
    spotifyId: current?.spotifyId ?? '', playing: isPlaying }), [current?.id, current?.tidalId, current?.spotifyId, isPlaying]);
  // One status per relationship: queued (waiting in the batch), downloading, error, or done this session.
  const downloadSnapshot = useMemo(() => {
    const items: Record<string, { status: string; progress: number }> = {};
    let running = 0;
    for (const { memberId, track } of members) {
      if (!track.cloudOnly) { if (finished.has(memberId)) items[memberId] = { status: 'done', progress: 100 }; continue; }
      const tidalId = resolved[memberId] ?? track.tidalId;
      const state = tidalId ? downloads.get(tidalId) : undefined;
      if (resolving.has(memberId) || state?.status === 'downloading') {
        const progress = state?.status === 'downloading' ? state.progress : 0;
        items[memberId] = { status: 'downloading', progress: Math.round(progress * 100) };
        if (batch?.current === memberId) running = progress;
      } else if (batch?.queue.includes(memberId)) items[memberId] = { status: 'queued', progress: 0 };
      else if (state?.status === 'error') items[memberId] = { status: 'error', progress: 0 };
    }
    return JSON.stringify({ items, batch: batch
      ? { active: true, done: batch.done, total: batch.total, fraction: (batch.done + running) / Math.max(1, batch.total) }
      : { active: false } });
  }, [members, finished, resolved, resolving, downloads, batch]);
  const discover = useMemo(() => JSON.stringify({ search, suggestions }), [search, suggestions]);

  // Soulseek needs an account; without one the listener is taken to Buscar's sign-in sheet.
  const ensureSoulseek = useCallback(async () => {
    if (await getSoulseekCredentials().catch(() => null)) return true;
    reply({ message: 'Conecta tu cuenta de Soulseek para descargar.' });
    router.navigate('/tidal');
    setTimeout(requestSoulseekAuth, 350);
    return false;
  }, [reply]);
  // Resolves a playlist member to a catalogue song and downloads it. A batch never downgrades to MP3 by itself.
  const downloadMember = useCallback(async (memberId: string, track: Track, inBatch: boolean): Promise<'done' | 'unavailable' | 'stopped'> => {
    if (resolvingRef.current.has(memberId)) return 'stopped';
    resolvingRef.current.add(memberId);
    setResolving(new Set(resolvingRef.current));
    let remote: TidalTrack;
    try {
      remote = await resolveRemoteTrackForDownload(track);
      resolvedRef.current.set(memberId, remote.id);
      if (mounted.current) setResolved(value => ({ ...value, [memberId]: remote.id }));
    } finally {
      resolvingRef.current.delete(memberId);
      if (mounted.current) setResolving(new Set(resolvingRef.current));
    }
    const landed = () => {
      if (!useLibraryStore.getState().tracks.has(`tidal_${remote.id}`)) return false;
      if (mounted.current) setFinished(value => new Set(value).add(memberId));
      return true;
    };
    try {
      await downloadFromSoulseek(remote);
    } catch (error) {
      if (!(error instanceof SoulseekCompressedFallbackError)) throw error;
      if (!inBatch) Alert.alert('No hay FLAC', 'Soulseek encontró MP3 para esta canción.', [
        { text: 'Cancelar', style: 'cancel' },
        { text: 'Descargar MP3', onPress: () => { void downloadFromSoulseek(remote, { allowCompressedFallback: true }).then(landed).catch(() => {}); } },
      ]);
      return 'unavailable';
    }
    return landed() ? 'done' : 'stopped';
  }, [downloadFromSoulseek]);

  const onAction = useCallback(({ nativeEvent: event }: NativeSyntheticEvent<Action>) => {
    if (!focused.current || event.screen !== screen || event.playlistId !== id) return;
    const run = async () => {
      const library = useLibraryStore.getState();
      const player = usePlayerStore.getState();
      if (event.action === 'back') { router.back(); return; }
      if (screen === 'list') {
        if (event.action === 'openCreate') router.push('/playlist-create');
        if (event.action === 'open' && library.playlists.has(event.id)) router.push({ pathname: '/playlist/[id]', params: { id: event.id } });
        return;
      }
      if (screen === 'create') {
        if (event.action === 'create' && event.name.trim() && !importBusy.current) {
          importBusy.current = true;
          const createdId = library.createPlaylist(event.name.trim());
          router.replace({ pathname: '/playlist/[id]', params: { id: createdId } });
          return;
        }
        if (!['clipboard', 'import'].includes(event.action) || importBusy.current) return;
        let url = event.name.trim();
        if (event.action === 'clipboard') {
          url = (await Clipboard.getStringAsync()).trim();
          if (!focused.current || !mounted.current || lastClipboard.current === url) return;
          lastClipboard.current = url;
        }
        if (!spotifyUrl(url) || importBusy.current) return;
        importBusy.current = true;
        reply({ kind: 'import', loading: true, url, message: event.action === 'clipboard' ? 'Encontré una URL de Spotify en el portapapeles…' : '' });
        try {
          const imported = await previewSpotifyPlaylistFromUrl(url);
          // Back during import cancels the UI transaction; do not create a hidden playlist.
          if (!focused.current || !mounted.current) return;
          commitImportedSpotifyPlaylist(imported.playlist, imported.tracks);
          router.replace({ pathname: '/playlist/[id]', params: { id: imported.playlist.id } });
        } catch (error) {
          reply({ kind: 'import', loading: false, error: error instanceof Error ? error.message : 'No pude importar esa playlist de Spotify.' });
        } finally { importBusy.current = false; }
        return;
      }
      const playlist = library.playlists.get(id);
      if (!playlist) return;
      if (event.action === 'cancelCover') {
        canceledDrafts.current.add(event.requestId);
        const uri = drafts.current.get(event.requestId);
        drafts.current.delete(event.requestId);
        if (uri) await cleanupCover(uri);
        return;
      }
      if (event.action === 'pickCover' && !playlist.readonly && !pickerBusy.current) {
        pickerBusy.current = true;
        try {
          const picker = await import('expo-image-picker');
          const permission = await picker.requestMediaLibraryPermissionsAsync();
          if (!permission.granted) throw new Error('Allow gallery access to pick a playlist cover.');
          const result = await picker.launchImageLibraryAsync({ mediaTypes: ['images'], allowsEditing: true, aspect: [1, 1], quality: 0.85 });
          if (result.canceled || !result.assets[0]?.uri || !mounted.current || canceledDrafts.current.has(event.requestId)) return;
          await FileSystem.makeDirectoryAsync(covers, { intermediates: true });
          const uri = `${covers}playlist_${Date.now()}_${Math.random().toString(36).slice(2)}.jpg`;
          await FileSystem.copyAsync({ from: result.assets[0].uri, to: uri });
          if (!mounted.current || canceledDrafts.current.has(event.requestId)) { await cleanupCover(uri); return; }
          const previous = drafts.current.get(event.requestId);
          drafts.current.set(event.requestId, uri);
          if (previous) await cleanupCover(previous);
          reply({ kind: 'cover', requestId: event.requestId, uri });
        } finally { pickerBusy.current = false; }
        return;
      }
      if (event.action === 'edit' && !playlist.readonly && event.name.trim()) {
        // Only accept the current cover, removal, or a file owned by this edit session.
        const artwork = event.artwork === '' || event.artwork === playlist.artwork || event.artwork === drafts.current.get(event.requestId)
          ? event.artwork : playlist.artwork;
        library.updatePlaylist(id, { name: event.name.trim(), description: event.description, artwork });
        const draft = drafts.current.get(event.requestId);
        drafts.current.delete(event.requestId);
        if (draft && draft !== artwork) await cleanupCover(draft);
        if (playlist.artwork && playlist.artwork !== artwork) await cleanupCover(playlist.artwork);
        return;
      }
      if (event.action === 'deletePlaylist' && !playlist.readonly) {
        library.deletePlaylist(id);
        router.back();
        if (playlist.artwork) await cleanupCover(playlist.artwork);
        return;
      }
      // Read fresh: an add and its undo can arrive before React re-renders.
      const members = entries(library, id);
      if (event.action === 'nearbySend') {
        const wanted = new Set(event.trackIds);
        await passTracksNearby(members.filter(e => wanted.has(e.memberId)).map(e => e.track), theme.colors.primary);
        return;
      }
      if (event.action === 'toggle') {
        const track = library.tracks.get(event.id);
        if (playlist.readonly || !track || track.cloudOnly) return;
        const member = members.find(e => e.track.id === event.id);
        // The sheet's own tray reports the change.
        if (member) library.removeFromPlaylist(id, member.memberId); else library.addToPlaylist(id, track.id);
        return;
      }
      if (event.action === 'toggleRemote') {
        if (playlist.readonly) return;
        const member = members.find(e => e.memberId === `tidal_${event.id}` || String(e.track.tidalId ?? '') === event.id);
        if (member) { library.removeFromPlaylist(id, member.memberId); return; }
        const remote = found.current.get(event.id) ?? offered.current.get(event.id);
        if (!remote) return;
        // Already downloaded: join as the local file. Otherwise it stays in the cloud until downloaded.
        if (library.tracks.has(`tidal_${remote.id}`)) library.addToPlaylist(id, `tidal_${remote.id}`);
        else library.addCloudTrackToPlaylist(id, { ...cloudTrackFromTidal(remote), artwork: normalizeCardImageUri(remote.artworkUrl) });
        return;
      }
      if (event.action === 'catalogSearch') {
        const generation = ++searchGeneration.current;
        const query = event.name.trim();
        const requestId = Number(event.requestId);
        if (!query || playlist.readonly) return;
        try {
          const result = await searchTidalCatalogAll(query);
          if (!mounted.current || generation !== searchGeneration.current) return;
          const top = result.top?.kind === 'track' ? [result.top.track] : [];
          const list = Array.from(new Map([...top, ...result.tracks].map(track => [track.id, track])).values()).slice(0, 40);
          // Rows from the previous answer stay tappable while the next one loads.
          found.current = new Map([...Array.from(found.current).slice(-80), ...list.map(track => [String(track.id), track] as const)]);
          setSearch({ requestId, query, status: 'ready', tracks: list.map(catalogSong) });
        } catch (error) {
          if (!mounted.current || generation !== searchGeneration.current) return;
          setSearch({ requestId, query, status: 'error', tracks: [],
            error: error instanceof Error ? error.message : 'No se pudo consultar el catálogo.' });
        }
        return;
      }
      if (event.action === 'discover') {
        if (playlist.readonly) return;
        const generation = ++suggestionGeneration.current;
        // Seed with the artists this playlist leans on; an empty one borrows from the library.
        const tally = new Map<string, number>();
        for (const { track } of members) if (track.artist) tally.set(track.artist, (tally.get(track.artist) ?? 0) + 1);
        const seeds = tally.size
          ? Array.from(tally.entries()).sort((a, b) => b[1] - a[1]).slice(0, 2).map(([artist]) => artist)
          : library.getAllArtists().map(artist => artist.name).sort(() => Math.random() - 0.5).slice(0, 2);
        if (!seeds.length) { setSuggestions({ loading: false, tracks: [] }); return; }
        setSuggestions(value => ({ ...value, loading: true }));
        const results = await Promise.allSettled(seeds.map(seed => searchTidal(seed)));
        if (!mounted.current || generation !== suggestionGeneration.current) return;
        const present = new Set(members.map(e => String(e.track.tidalId ?? '')));
        // Alternate between the seeds so one artist does not fill the list.
        const lists = results.map(result => result.status === 'fulfilled' ? result.value : []);
        const mixed: TidalTrack[] = [];
        for (let index = 0; mixed.length < 10 && lists.some(list => index < list.length); index++) {
          for (const list of lists) {
            const track = list[index];
            if (!track || present.has(String(track.id)) || library.tracks.has(`tidal_${track.id}`)) continue;
            if (!mixed.some(item => item.id === track.id)) mixed.push(track);
          }
        }
        offered.current = new Map(mixed.map(track => [String(track.id), track]));
        setSuggestions({ loading: false, tracks: mixed.slice(0, 10).map(catalogSong) });
        return;
      }
      if (event.action === 'cancelAll') {
        const run = batchRun.current;
        if (!run) return;
        run.cancelled = true;
        const active = batch ? resolvedRef.current.get(batch.current) : undefined;
        if (active) await cancelDownload(active);
        return;
      }
      if (event.action === 'downloadAll') {
        if (batchRun.current || !(await ensureSoulseek())) return;
        const targets = members.filter(e => downloadable(e.track));
        if (!targets.length) return;
        const run = { cancelled: false, skip: new Set<string>() };
        batchRun.current = run;
        let done = 0; let landed = 0; let missing = 0;
        try {
          // One at a time: the Soulseek search queue stays calm and the phone stays cool.
          for (const [index, target] of targets.entries()) {
            if (run.cancelled || !mounted.current) break;
            if (!run.skip.has(target.memberId)) {
              setBatch({ total: targets.length, done, current: target.memberId,
                queue: targets.slice(index + 1).map(e => e.memberId).filter(key => !run.skip.has(key)) });
              const outcome = await downloadMember(target.memberId, target.track, true).catch((error: unknown) =>
                error instanceof Error && error.message.toLowerCase().includes('cancel') ? 'stopped' as const : 'unavailable' as const);
              if (run.cancelled) break;
              if (outcome === 'done') landed++; else if (outcome === 'unavailable') missing++;
            }
            done++;
          }
        } finally {
          batchRun.current = null;
          if (mounted.current) setBatch(null);
        }
        const songs = (count: number) => `${count} ${count === 1 ? 'canción' : 'canciones'}`;
        reply({ message: run.cancelled ? `Descarga detenida · ${songs(landed)} en tu biblioteca`
          : missing ? `${songs(landed)} descargadas · ${missing} sin copia disponible ahora`
            : `${songs(landed)} descargadas` });
        return;
      }
      if (event.action === 'libraryPlay') {
        const track = library.tracks.get(event.id);
        const queue = event.trackIds.map(key => library.tracks.get(key)).filter((s): s is Track => !!s && !s.cloudOnly);
        if (track && !track.cloudOnly && queue.some(s => s.id === track.id)) await player.play(track, queue);
        return;
      }
      const entry = members.find(e => e.memberId === event.memberId && e.track.id === event.id);
      if (!entry) return;
      const track = entry.track;
      if (event.action === 'remove' && !playlist.readonly) { library.removeFromPlaylist(id, entry.memberId); reply({ message: `Quitaste ${track.title}` }); }
      if (event.action === 'deleteTrack' || event.action === 'deleteFile') {
        if (!track.cloudOnly && library.tracks.has(track.id)) await library.deleteTrack(track.id, event.action === 'deleteFile');
      }
      const destination = library.playlists.get(event.targetId);
      if (event.action === 'addToPlaylist' && destination && !destination.readonly && library.tracks.has(track.id)) library.addToPlaylist(event.targetId, track.id);
      if (event.action === 'newWithTrack' && library.tracks.has(track.id)) {
        const createdId = library.createPlaylist(`My Playlist ${library.playlists.size + 1}`, 'Created from quick add');
        library.addToPlaylist(createdId, track.id);
      }
      if (event.action === 'queue') await player.addToQueue(await resolveRemoteTrackForPlayback(track));
      if (event.action === 'play' || event.action === 'shuffle') {
        const queue = members.map(e => e.track).filter(s => !s.cloudOnly || !!(s.spotifyId || s.tidalId));
        if (!queue.some(s => s.id === track.id)) return;
        if (event.action === 'shuffle' && !player.shuffleEnabled) player.toggleShuffle();
        if (queue.some(s => s.cloudOnly)) await playResolvedRemoteTrack(track, queue); else await player.play(track, queue);
      }
      if (event.action === 'download' && track.cloudOnly) {
        // The same control cancels: a running transfer stops, a queued one leaves the batch.
        const active = resolvedRef.current.get(entry.memberId) ?? track.tidalId;
        if (active && downloads.get(active)?.status === 'downloading') { await cancelDownload(active); return; }
        const run = batchRun.current;
        if (run && batch?.queue.includes(entry.memberId)) {
          run.skip.add(entry.memberId);
          setBatch(value => value && { ...value, queue: value.queue.filter(key => key !== entry.memberId) });
          return;
        }
        if (resolvingRef.current.has(entry.memberId) || !(await ensureSoulseek())) return;
        try {
          await downloadMember(entry.memberId, track, false);
        } catch (error) {
          const message = error instanceof Error ? error.message : 'No se pudo descargar la canción.';
          if (!message.toLowerCase().includes('cancel')) reply({ message });
        }
      }
    };
    void run().catch(error => reply({ message: error instanceof Error ? error.message : 'No se pudo completar la acción.' }));
  }, [screen, id, cleanupCover, reply, downloads, batch, cancelDownload, downloadMember, ensureSoulseek]);

  if (!NativeView) return null;
  return <NativeView style={styles.screen} catalog={catalog} selection={selection} appearance={appearance}
    labels={labels} playback={playback} downloads={downloadSnapshot} discover={discover} response={response}
    topInset={insets.top} bottomInset={androidTabPageBottom(width, screen === 'list' ? 190 : 120, insets.bottom)} onAction={onAction} />;
}
const styles = StyleSheet.create({ screen: { flex: 1 } });
