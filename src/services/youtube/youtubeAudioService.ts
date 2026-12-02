/**
 * YouTube as StaySound's last-resort source: streaming after every catalog mirror failed,
 * downloads when Soulseek and the mirrors missed, and the direct source for LOW-quality downloads.
 */
import {
    isYouTubeAudioAvailable,
    resolveYouTubeAudio,
    searchYouTube,
    type YouTubeResolvedAudio,
} from 'youtube-audio';
import type { TidalQuality } from '../../types/audio';
import { buildYouTubeQuery, pickYouTubeMatch, type YouTubeMatchTarget } from './youtubeMatch';

export type YouTubeStream = YouTubeResolvedAudio & {
    videoUrl: string;
    /** e.g. "YouTube · AAC 128 kbps". */
    label: string;
};

const LOG = '[YouTubeAudio]';
const matchCache = new Map<string, { expiresAt: number; videoUrl: string | null }>();
const MATCH_TTL_MS = 30 * 60_000;

export function isYouTubeFallbackAvailable(): boolean {
    try {
        return isYouTubeAudioAvailable();
    } catch {
        return false;
    }
}

/** NewPipe reports bitrate in kbit/s. */
export function youTubeLabel(bitrateKbps: number): string {
    const kbps = Math.round(bitrateKbps);
    return kbps > 0 ? `YouTube · AAC ${kbps} kbps` : 'YouTube · AAC';
}

function cacheKey(target: YouTubeMatchTarget): string {
    return `${target.artist}\u0000${target.title}\u0000${Math.round((target.durationMs ?? 0) / 1000)}`.toLowerCase();
}

/** The YouTube Music album track (or "Artist - Topic" upload) for this recording, or null. */
export async function findYouTubeRecording(target: YouTubeMatchTarget): Promise<string | null> {
    const key = cacheKey(target);
    const cached = matchCache.get(key);
    if (cached && cached.expiresAt > Date.now()) return cached.videoUrl;

    const query = buildYouTubeQuery(target);
    let videoUrl: string | null = null;
    try {
        const songs = await searchYouTube(query, 'songs', 10);
        videoUrl = pickYouTubeMatch(target, songs)?.url ?? null;
    } catch (error) {
        console.warn(`${LOG} YouTube Music search failed`, error);
    }
    if (!videoUrl) {
        try {
            const videos = await searchYouTube(query, 'videos', 15);
            videoUrl = pickYouTubeMatch(target, videos, { requireTopicChannel: true })?.url ?? null;
        } catch (error) {
            console.warn(`${LOG} YouTube search failed`, error);
        }
    }

    console.log(`${LOG} match`, { query, videoUrl });
    matchCache.set(key, { expiresAt: Date.now() + MATCH_TTL_MS, videoUrl });
    return videoUrl;
}

export async function resolveYouTubeStream(
    target: YouTubeMatchTarget,
    preferredQuality: TidalQuality,
): Promise<YouTubeStream | null> {
    if (!isYouTubeFallbackAvailable()) return null;
    const videoUrl = await findYouTubeRecording(target);
    if (!videoUrl) return null;
    const audio = await resolveYouTubeAudio(videoUrl, preferredQuality === 'LOW' ? 'low' : 'normal');
    return { ...audio, videoUrl, label: youTubeLabel(audio.bitrate) };
}
