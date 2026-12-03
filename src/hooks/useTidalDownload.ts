import * as FileSystem from 'expo-file-system/legacy';
import { useCallback, useMemo, useRef, useState } from 'react';
import { getArtworkThumbUri } from '../services/artworkThumbnails';
import { extractMetadata, withTimeout } from '../services/fileScanner';
import { enrichTrackFromUri, organizeIntoAlbums, organizeIntoArtists } from '../services/metadataService';
import { describeSoulseekMatch, downloadSoulseekTrack, downloadSoulseekTrackFromMatch, SoulseekCompressedFallbackError, SoulseekStage, SoulseekTrackMatch } from '../services/soulseekDownloadService';
import { describeSoulseekStage, SOULSEEK_STEPS, soulseekDoneText } from '../services/soulseekStageText';
import { downloadTidalTrack, downloadYouTubeTrack, isValidAudioFile, YouTubeNotFoundError } from '../services/tidalService';
import { isYouTubeFallbackAvailable } from '../services/youtube/youtubeAudioService';
import { useLibraryStore, useSettingsStore } from '../stores';
import { ensureSoulseekAccount } from '../stores/soulseekPromptStore';
import { DownloadState, TidalTrack, Track } from '../types/audio';

const createIdleState = (): DownloadState => ({
    status: 'idle',
    progress: 0,
    updatedAt: Date.now(),
});

const SOULSEEK_FLOW_LOG = '[SoulseekFlow]';

function isCancellation(error: unknown, signal?: AbortSignal): boolean {
    if (signal?.aborted) return true;
    const message = error instanceof Error ? error.message : '';
    return message.toLowerCase().includes('cancel');
}
const CANONICAL_ARTWORK_DIR = `${FileSystem.documentDirectory ?? ''}StaySound/Artwork/`;

async function persistCanonicalArtwork(track: Track): Promise<Track> {
    const artworkUrl = track.artwork?.trim();
    if (!artworkUrl || !/^https?:\/\//i.test(artworkUrl) || !FileSystem.documentDirectory) {
        return track;
    }

    const catalogId = track.tidalAlbumId ?? track.tidalId;
    if (!catalogId) return track;

    try {
        const directoryInfo = await FileSystem.getInfoAsync(CANONICAL_ARTWORK_DIR);
        if (!directoryInfo.exists) {
            await FileSystem.makeDirectoryAsync(CANONICAL_ARTWORK_DIR, { intermediates: true });
        }

        const destination = `${CANONICAL_ARTWORK_DIR}tidal_${catalogId}.jpg`;
        const existing = await FileSystem.getInfoAsync(destination);
        if (!existing.exists || !existing.size) {
            await FileSystem.downloadAsync(artworkUrl, destination);
        }

        const persisted = await FileSystem.getInfoAsync(destination);
        return persisted.exists && persisted.size
            ? { ...track, artwork: destination }
            : track;
    } catch {
        return track;
    }
}

export function useTidalDownload(
    config: { qobuzFallback?: boolean; qobuzOnly?: boolean } = {},
) {
    const tracks = useLibraryStore(s => s.tracks);
    const tidalDownloadQuality = useSettingsStore(s => s.tidalDownloadQuality);
    const activeTasksRef = useRef<Map<number, FileSystem.DownloadResumable>>(new Map());
    const activeSoulseekTasksRef = useRef<Map<number, AbortController>>(new Map());
    const [downloads, setDownloads] = useState<Map<number, DownloadState>>(new Map());

    const updateDownload = useCallback((tidalId: number, partial: Partial<DownloadState>) => {
        setDownloads(prev => {
            const next = new Map(prev);
            const current = next.get(tidalId) ?? createIdleState();
            next.set(tidalId, {
                ...current,
                ...partial,
                updatedAt: Date.now(),
            });
            return next;
        });
    }, []);

    // Soulseek steps → { step, stageText } on the download state. Byte updates are throttled
    // to whole percents so the bridge isn't flooded while a file streams in.
    const language = useSettingsStore(s => s.language);
    const stageReporter = useCallback((tidalId: number) => {
        let format: string | undefined;
        let lastText = '';
        return {
            onStage: (stage: SoulseekStage | { stage: 'tagging' }) => {
                if (stage.stage === 'choosing') format = stage.format;
                const { step, text } = describeSoulseekStage(stage, language);
                if (text === lastText) return;
                lastText = text;
                updateDownload(tidalId, { status: 'downloading', step, stageText: text });
            },
            done: () => updateDownload(tidalId, {
                status: 'done', progress: 1, error: undefined, step: SOULSEEK_STEPS, stageText: soulseekDoneText(format, language),
            }),
        };
    }, [language, updateDownload]);

    const isDownloaded = useCallback((tidalId: number): boolean => {
        const existing = tracks.get(`tidal_${tidalId}`);
        return !!existing;
    }, [tracks]);

    const getDownloadedTrack = useCallback((tidalId: number) => {
        return tracks.get(`tidal_${tidalId}`) ?? null;
    }, [tracks]);

    const persistDownloadedTrack = useCallback((downloadedTrack: Track) => {
        const state = useLibraryStore.getState();
        const nextTracks = new Map(state.tracks);
        nextTracks.set(downloadedTrack.id, downloadedTrack);

        const allTracks = Array.from(nextTracks.values());
        const albums = organizeIntoAlbums(allTracks);
        const artists = organizeIntoArtists(allTracks, state.artists);

        useLibraryStore.setState({
            tracks: nextTracks,
            albums,
            artists,
        });
    }, []);

    const enrichSoulseekDownloadedTrack = useCallback(async (downloadedTrack: Track): Promise<Track> => {
        const trackWithArtwork = await persistCanonicalArtwork(downloadedTrack);
        const trackWithPathHints = enrichTrackFromUri(trackWithArtwork, trackWithArtwork.uri);
        let enrichedTrack = trackWithPathHints;

        try {
            const metadata = await withTimeout(extractMetadata(trackWithPathHints.uri), 4500);

            if (metadata) {
                enrichedTrack = {
                    ...trackWithPathHints,
                    // Keep TIDAL's catalog identity and artwork. Embedded Soulseek
                    // tags are useful only for technical audio properties.
                    genre: metadata.genre ?? trackWithPathHints.genre,
                    format: metadata.format || trackWithPathHints.format,
                    sampleRate: metadata.sampleRate ?? trackWithPathHints.sampleRate,
                    bitDepth: metadata.bitDepth ?? trackWithPathHints.bitDepth,
                };
            }
        } catch {
            // Technical metadata is best-effort; catalog data is already complete.
        }

        try {
            const artworkThumb = await getArtworkThumbUri(enrichedTrack.artwork);
            return artworkThumb ? { ...enrichedTrack, artworkThumb } : enrichedTrack;
        } catch {
            return enrichedTrack;
        }
    }, []);

    const youTubeAvailable = useMemo(() => isYouTubeFallbackAvailable(), []);

    /** YouTube Music copy: the direct source for LOW downloads and the last resort otherwise. */
    const runYouTubeDownload = useCallback(async (tidalTrack: TidalTrack, signal: AbortSignal) => {
        const es = language === 'es';
        updateDownload(tidalTrack.id, {
            status: 'downloading', progress: 0.01, error: undefined, step: 1,
            stageText: es ? 'Buscándola en YouTube Music…' : 'Looking on YouTube Music…',
        });
        const downloadedTrack = await downloadYouTubeTrack(tidalTrack, tidalDownloadQuality, {
            signal,
            onProgress: progress => {
                const pct = Math.min(99, Math.round(progress * 100));
                updateDownload(tidalTrack.id, {
                    status: 'downloading', progress, error: undefined, step: 4,
                    stageText: `${es ? 'Bajando de YouTube' : 'Downloading from YouTube'} · ${pct} %`,
                });
            },
        });
        persistDownloadedTrack(downloadedTrack);
        updateDownload(tidalTrack.id, {
            status: 'done', progress: 1, error: undefined, step: SOULSEEK_STEPS,
            stageText: soulseekDoneText(downloadedTrack.codec, language),
        });
    }, [language, persistDownloadedTrack, tidalDownloadQuality, updateDownload]);

    /** For the catalog download button: YouTube with its own cancel handle. */
    const attemptYouTube = useCallback(async (tidalTrack: TidalTrack): Promise<'done' | 'cancelled' | 'missed'> => {
        if (!youTubeAvailable) return 'missed';
        const controller = new AbortController();
        activeSoulseekTasksRef.current.set(tidalTrack.id, controller);
        try {
            await runYouTubeDownload(tidalTrack, controller.signal);
            return 'done';
        } catch (error) {
            if (isCancellation(error, controller.signal)) return 'cancelled';
            console.warn(`${SOULSEEK_FLOW_LOG} YouTube download missed`, { id: tidalTrack.id, error });
            return 'missed';
        } finally {
            activeSoulseekTasksRef.current.delete(tidalTrack.id);
        }
    }, [runYouTubeDownload, youTubeAvailable]);

    /** Soulseek had nothing: the catalog mirrors, then YouTube Music. */
    const downloadAfterSoulseekMiss = useCallback(async (
        tidalTrack: TidalTrack,
        signal: AbortSignal,
        soulseekError: unknown,
        options: { skipYouTube: boolean },
    ) => {
        const es = language === 'es';
        const cancelCatalogTask = () => {
            void activeTasksRef.current.get(tidalTrack.id)?.cancelAsync().catch(() => {});
        };
        signal.addEventListener('abort', cancelCatalogTask);
        updateDownload(tidalTrack.id, {
            status: 'downloading', progress: 0.01, error: undefined, step: 1,
            stageText: es ? 'No apareció en Soulseek · probando el catálogo…' : 'Not on Soulseek · trying the catalog…',
        });
        try {
            const catalogTrack = await downloadTidalTrack(tidalTrack, tidalDownloadQuality, {
                onProgress: progress => updateDownload(tidalTrack.id, { status: 'downloading', progress, error: undefined }),
                onTask: task => {
                    if (!task) {
                        activeTasksRef.current.delete(tidalTrack.id);
                        return;
                    }
                    activeTasksRef.current.set(tidalTrack.id, task);
                    if (signal.aborted) cancelCatalogTask();
                },
                qobuzFallback: true,
            });
            persistDownloadedTrack(catalogTrack);
            updateDownload(tidalTrack.id, {
                status: 'done', progress: 1, error: undefined, step: SOULSEEK_STEPS,
                stageText: soulseekDoneText(catalogTrack.format, language),
            });
            return;
        } catch (catalogError) {
            if (isCancellation(catalogError, signal)) throw catalogError;
            console.warn(`${SOULSEEK_FLOW_LOG} catalog fallback missed`, { id: tidalTrack.id, catalogError });
        } finally {
            signal.removeEventListener('abort', cancelCatalogTask);
            activeTasksRef.current.delete(tidalTrack.id);
        }

        if (!options.skipYouTube && youTubeAvailable) {
            try {
                await runYouTubeDownload(tidalTrack, signal);
                return;
            } catch (youTubeError) {
                if (isCancellation(youTubeError, signal)) throw youTubeError;
                if (youTubeError instanceof YouTubeNotFoundError) {
                    throw new Error(es
                        ? 'No la encontramos en Soulseek, en el catálogo ni en YouTube Music.'
                        : 'Not found on Soulseek, the catalog or YouTube Music.');
                }
                console.warn(`${SOULSEEK_FLOW_LOG} YouTube fallback failed`, { id: tidalTrack.id, youTubeError });
            }
        }
        throw soulseekError;
    }, [language, persistDownloadedTrack, runYouTubeDownload, tidalDownloadQuality, updateDownload, youTubeAvailable]);

    const download = useCallback(async (
        tidalTrack: TidalTrack,
        force = false,
        options: { throwOnError?: boolean } = {},
    ) => {
        const existing = tracks.get(`tidal_${tidalTrack.id}`);
        if (existing && !force) {
            const info = await FileSystem.getInfoAsync(existing.uri);
            const extension = existing.uri.split('.').pop()?.toLowerCase() || 'flac';
            if (info.exists && info.size > 0 && (await isValidAudioFile(existing.uri, extension))) {
                updateDownload(tidalTrack.id, { status: 'done', progress: 1, error: undefined });
                return;
            }
            // If it's 0B or invalid, we continue to download (effectively redownloading/repairing)
        }

        updateDownload(tidalTrack.id, { status: 'downloading', progress: 0, error: undefined });

        const lowQuality = tidalDownloadQuality === 'LOW';
        if (lowQuality) {
            const outcome = await attemptYouTube(tidalTrack);
            if (outcome === 'done') return;
            if (outcome === 'cancelled') {
                updateDownload(tidalTrack.id, { status: 'idle', progress: 0, error: undefined, stageText: undefined });
                if (options.throwOnError) throw new Error('Descarga cancelada');
                return;
            }
            updateDownload(tidalTrack.id, { status: 'downloading', progress: 0, error: undefined, stageText: undefined });
        }

        try {
            const downloadedTrack = await downloadTidalTrack(tidalTrack, tidalDownloadQuality, {
                onProgress: progress => {
                    updateDownload(tidalTrack.id, {
                        status: 'downloading',
                        progress,
                        error: undefined,
                    });
                },
                onTask: task => {
                    if (task) {
                        activeTasksRef.current.set(tidalTrack.id, task);
                        return;
                    }
                    activeTasksRef.current.delete(tidalTrack.id);
                },
                qobuzFallback: config.qobuzFallback,
                qobuzOnly: config.qobuzOnly,
            });

            persistDownloadedTrack(downloadedTrack);

            updateDownload(tidalTrack.id, { status: 'done', progress: 1, error: undefined });
        } catch (error) {
            const message = error instanceof Error ? error.message : 'Download failed';
            const cancelled = message.toLowerCase().includes('cancel');
            activeTasksRef.current.delete(tidalTrack.id);

            if (!cancelled && !lowQuality) {
                const outcome = await attemptYouTube(tidalTrack);
                if (outcome === 'done') return;
                if (outcome === 'cancelled') {
                    updateDownload(tidalTrack.id, { status: 'idle', progress: 0, error: undefined, stageText: undefined });
                    if (options.throwOnError) throw new Error('Descarga cancelada');
                    return;
                }
            }

            updateDownload(tidalTrack.id, {
                status: cancelled ? 'idle' : 'error',
                progress: 0,
                error: cancelled ? undefined : message,
                stageText: undefined,
            });
            if (options.throwOnError) {
                throw error;
            }
        } finally {
            activeTasksRef.current.delete(tidalTrack.id);
        }
    }, [attemptYouTube, persistDownloadedTrack, tracks, tidalDownloadQuality, updateDownload]);

    const downloadFromSoulseek = useCallback(async (
        tidalTrack: TidalTrack,
        options: { allowCompressedFallback?: boolean; force?: boolean } = {},
    ) => {
        console.log(`${SOULSEEK_FLOW_LOG} hook downloadFromSoulseek start`, {
            id: tidalTrack.id,
            title: tidalTrack.title,
            artist: tidalTrack.artist,
            quality: tidalDownloadQuality,
            allowCompressedFallback: Boolean(options.allowCompressedFallback),
            force: Boolean(options.force),
        });
        const existing = tracks.get(`tidal_${tidalTrack.id}`);
        if (existing && !options.force) {
            const info = await FileSystem.getInfoAsync(existing.uri);
            const extension = existing.uri.split('.').pop()?.toLowerCase() || 'flac';
            if (info.exists && info.size > 0 && (await isValidAudioFile(existing.uri, extension))) {
                console.log(`${SOULSEEK_FLOW_LOG} hook downloadFromSoulseek existing valid`, {
                    id: tidalTrack.id,
                    uri: existing.uri,
                    extension,
                    size: info.size,
                });
                updateDownload(tidalTrack.id, { status: 'done', progress: 1, error: undefined });
                return;
            }
        }

        // No account yet: ask for one right here and carry on once it's connected.
        if (!(await ensureSoulseekAccount())) {
            updateDownload(tidalTrack.id, { status: 'idle', progress: 0, error: undefined });
            return;
        }

        const controller = new AbortController();
        activeSoulseekTasksRef.current.set(tidalTrack.id, controller);
        updateDownload(tidalTrack.id, { status: 'downloading', progress: 0.01, error: undefined, step: 1, stageText: undefined });
        const report = stageReporter(tidalTrack.id);

        try {
            const lowQuality = tidalDownloadQuality === 'LOW' && youTubeAvailable;
            if (lowQuality) {
                try {
                    await runYouTubeDownload(tidalTrack, controller.signal);
                    return;
                } catch (youTubeError) {
                    if (isCancellation(youTubeError, controller.signal)) throw youTubeError;
                    console.log(`${SOULSEEK_FLOW_LOG} LOW via YouTube missed, trying Soulseek`, { id: tidalTrack.id });
                    updateDownload(tidalTrack.id, { status: 'downloading', progress: 0.01, error: undefined, step: 1, stageText: undefined });
                }
            }

            let downloadedTrack: Track;
            try {
                downloadedTrack = await downloadSoulseekTrack(tidalTrack, tidalDownloadQuality, {
                    allowCompressedFallback: options.allowCompressedFallback,
                    signal: controller.signal,
                    onStage: report.onStage,
                    onProgress: progress => {
                        updateDownload(tidalTrack.id, {
                            status: 'downloading',
                            progress,
                            error: undefined,
                        });
                    },
                });
            } catch (soulseekError) {
                // A cancel stays a cancel; "only MP3 on Soulseek" is the user's call and beats YouTube.
                if (isCancellation(soulseekError, controller.signal) || soulseekError instanceof SoulseekCompressedFallbackError) {
                    throw soulseekError;
                }
                console.log(`${SOULSEEK_FLOW_LOG} Soulseek missed, trying catalog then YouTube`, { id: tidalTrack.id });
                await downloadAfterSoulseekMiss(tidalTrack, controller.signal, soulseekError, { skipYouTube: lowQuality });
                return;
            }

            report.onStage({ stage: 'tagging' });
            const enrichedTrack = await enrichSoulseekDownloadedTrack(downloadedTrack);
            persistDownloadedTrack(enrichedTrack);
            report.done();
            console.log(`${SOULSEEK_FLOW_LOG} hook downloadFromSoulseek done`, {
                id: tidalTrack.id,
                uri: enrichedTrack.uri,
                format: enrichedTrack.format,
            });
        } catch (error) {
            const message = error instanceof Error ? error.message : 'Download failed';
            const cancelled = message.toLowerCase().includes('cancel');
            console.log(`${SOULSEEK_FLOW_LOG} hook downloadFromSoulseek error`, {
                id: tidalTrack.id,
                message,
            });

            updateDownload(tidalTrack.id, {
                status: cancelled ? 'idle' : 'error',
                progress: 0,
                error: cancelled ? undefined : message,
            });
            throw error;
        } finally {
            activeSoulseekTasksRef.current.delete(tidalTrack.id);
        }
    }, [downloadAfterSoulseekMiss, enrichSoulseekDownloadedTrack, persistDownloadedTrack, runYouTubeDownload, stageReporter, tracks, tidalDownloadQuality, updateDownload, youTubeAvailable]);

    const downloadFromSoulseekMatch = useCallback(async (
        tidalTrack: TidalTrack,
        match: SoulseekTrackMatch,
        options: { allowCompressedFallback?: boolean; force?: boolean } = {},
    ) => {
        const existing = tracks.get(`tidal_${tidalTrack.id}`);
        if (existing && !options.force) {
            const info = await FileSystem.getInfoAsync(existing.uri);
            const extension = existing.uri.split('.').pop()?.toLowerCase() || 'flac';
            if (info.exists && info.size > 0 && (await isValidAudioFile(existing.uri, extension))) {
                updateDownload(tidalTrack.id, { status: 'done', progress: 1, error: undefined });
                return;
            }
        }

        // No account yet: ask for one right here and carry on once it's connected.
        if (!(await ensureSoulseekAccount())) {
            updateDownload(tidalTrack.id, { status: 'idle', progress: 0, error: undefined });
            return;
        }

        const controller = new AbortController();
        activeSoulseekTasksRef.current.set(tidalTrack.id, controller);
        updateDownload(tidalTrack.id, { status: 'downloading', progress: 0.01, error: undefined, step: 2, stageText: undefined });
        const report = stageReporter(tidalTrack.id);
        report.onStage({ stage: 'choosing', sources: 1, format: describeSoulseekMatch(match) });

        try {
            const downloadedTrack = await downloadSoulseekTrackFromMatch(tidalTrack, tidalDownloadQuality, match, {
                allowCompressedFallback: options.allowCompressedFallback,
                signal: controller.signal,
                onStage: report.onStage,
                onProgress: progress => {
                    updateDownload(tidalTrack.id, {
                        status: 'downloading',
                        progress,
                        error: undefined,
                    });
                },
            });

            report.onStage({ stage: 'tagging' });
            const enrichedTrack = await enrichSoulseekDownloadedTrack(downloadedTrack);
            persistDownloadedTrack(enrichedTrack);
            report.done();
        } catch (error) {
            const message = error instanceof Error ? error.message : 'Download failed';
            const cancelled = message.toLowerCase().includes('cancel');

            updateDownload(tidalTrack.id, {
                status: cancelled ? 'idle' : 'error',
                progress: 0,
                error: cancelled ? undefined : message,
            });
            throw error;
        } finally {
            activeSoulseekTasksRef.current.delete(tidalTrack.id);
        }
    }, [enrichSoulseekDownloadedTrack, persistDownloadedTrack, stageReporter, tracks, tidalDownloadQuality, updateDownload]);

    const cancelDownload = useCallback(async (tidalId: number) => {
        const soulseekTask = activeSoulseekTasksRef.current.get(tidalId);
        if (soulseekTask) {
            soulseekTask.abort();
            activeSoulseekTasksRef.current.delete(tidalId);
            updateDownload(tidalId, { status: 'idle', progress: 0, error: undefined });
            return;
        }

        const task = activeTasksRef.current.get(tidalId);
        if (!task) return;

        try {
            await task.cancelAsync();
        } catch {
            // no-op
        }

        activeTasksRef.current.delete(tidalId);
        updateDownload(tidalId, { status: 'idle', progress: 0, error: undefined });
    }, [updateDownload]);

    const forgetDownloadedTrack = useCallback(async (tidalId: number) => {
        const store = useLibraryStore.getState();
        const key = `tidal_${tidalId}`;
        const existing = store.tracks.get(key);

        if (existing?.uri) {
            try {
                await FileSystem.deleteAsync(existing.uri, { idempotent: true });
            } catch {
                // no-op
            }
        }

        if (!store.tracks.has(key)) return;

        const nextTracks = new Map(store.tracks);
        nextTracks.delete(key);
        const allTracks = Array.from(nextTracks.values());
        const albums = organizeIntoAlbums(allTracks);
        const artists = organizeIntoArtists(allTracks, store.artists);

        useLibraryStore.setState({
            tracks: nextTracks,
            albums,
            artists,
        });
    }, []);

    const downloadsSnapshot = useMemo(() => downloads, [downloads]);

    return {
        downloads: downloadsSnapshot,
        download,
        downloadFromSoulseek,
        downloadFromSoulseekMatch,
        cancelDownload,
        isDownloaded,
        getDownloadedTrack,
        forgetDownloadedTrack,
    };
}
