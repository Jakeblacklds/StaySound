/**
 * Pure rules for accepting a YouTube result as "the same recording".
 *
 * Word-synced lyrics are timed to the album master, so only YouTube Music album tracks (or
 * auto-generated "Artist - Topic" uploads) within ±3 s of the catalog duration are accepted.
 * Videos with intros, live takes, remixes, covers and edits are rejected unless the catalog title
 * itself asks for that variant.
 */

export type YouTubeMatchTarget = {
    title: string;
    artist: string;
    durationMs?: number;
};

export type YouTubeMatchCandidate = {
    url: string;
    title: string;
    uploader: string;
    durationMs: number;
};

export const DURATION_TOLERANCE_MS = 3_000;
const MIN_SCORE = 60;

const VARIANT_WORDS = [
    'live', 'en vivo', 'ao vivo', 'remix', 'cover', 'karaoke', 'instrumental', 'sped up', 'speed up',
    'slowed', 'reverb', '8d', 'nightcore', 'acoustic', 'acustico', 'acustica', 'demo', 'edit', 'mix',
    'version', 'versión', 'reggaeton version', 'bachata version', 'cumbia version', 'tribute', 'tributo',
];

/** Decorations that don't change the recording. */
const NOISE = /\b(official|oficial|audio|video|videoclip|lyrics?|letra|visualizer|hd|hq|4k|explicit|clean)\b/g;

export function normalizeForMatch(value: string): string {
    return value
        .normalize('NFD')
        .replace(/[̀-ͯ]/g, '')
        .toLowerCase()
        .replace(/&/g, ' and ')
        .replace(/[^a-z0-9]+/g, ' ')
        .trim();
}

function words(value: string): string[] {
    return normalizeForMatch(value).replace(NOISE, ' ').split(/\s+/).filter(Boolean);
}

/** "Bad Bunny, Jhay Cortez & Feid" → ["bad bunny", "jhay cortez", "feid"]. */
export function splitArtists(artist: string): string[] {
    return artist
        .split(/\s*(?:,|&|\bx\b|\by\b|\band\b|\bfeat\.?|\bft\.?|\bwith\b|•|·|\/)\s*/i)
        .map(normalizeForMatch)
        .filter(Boolean);
}

function containsPhrase(haystack: string, phrase: string): boolean {
    return ` ${haystack} `.includes(` ${phrase} `);
}

function variantsIn(text: string): Set<string> {
    const normalized = normalizeForMatch(text);
    return new Set(VARIANT_WORDS.map(normalizeForMatch).filter(word => containsPhrase(normalized, word)));
}

export function isTopicChannel(uploader: string): boolean {
    return /\s-\s*topic$/i.test(uploader.trim());
}

/** Search text for YouTube: primary artist + title, without "(feat. …)" noise. */
export function buildYouTubeQuery(target: YouTubeMatchTarget): string {
    const primary = target.artist.split(/\s*(?:,|&|\bfeat\.?|\bft\.?)\s*/i)[0]?.trim() ?? target.artist;
    const title = target.title.replace(/\s*[([](?:feat|ft|with)\.?[^)\]]*[)\]]/gi, '').trim();
    return `${primary} ${title}`.trim();
}

/** 0 when the candidate must not be used; higher is better. */
export function scoreYouTubeCandidate(target: YouTubeMatchTarget, candidate: YouTubeMatchCandidate): number {
    const targetDuration = target.durationMs ?? 0;
    if (targetDuration > 0) {
        if (!(candidate.durationMs > 0)) return 0;
        if (Math.abs(candidate.durationMs - targetDuration) > DURATION_TOLERANCE_MS) return 0;
    }

    const wanted = variantsIn(target.title);
    for (const variant of variantsIn(candidate.title)) {
        if (!wanted.has(variant)) return 0;
    }

    const titleWords = words(target.title.replace(/\s*[([](?:feat|ft|with)\.?[^)\]]*[)\]]/gi, ''));
    if (titleWords.length === 0) return 0;
    const candidateTitle = words(candidate.title);
    const candidateSet = new Set(candidateTitle);
    const covered = titleWords.filter(word => candidateSet.has(word)).length / titleWords.length;
    if (covered < 0.8) return 0;
    const extra = candidateTitle.filter(word => !titleWords.includes(word)).length;

    const uploader = normalizeForMatch(candidate.uploader.replace(/\s-\s*topic$/i, ''));
    const titleText = normalizeForMatch(candidate.title);
    const artists = splitArtists(target.artist);
    const artistHit = artists.some(name => containsPhrase(uploader, name) || containsPhrase(titleText, name));
    if (!artistHit) return 0;

    let score = 40 + Math.round(covered * 40) - Math.min(extra, 6) * 3;
    if (artists[0] && containsPhrase(uploader, artists[0])) score += 10;
    if (targetDuration > 0) {
        const delta = Math.abs(candidate.durationMs - targetDuration);
        score += delta <= 1_000 ? 15 : 8;
    }
    return Math.max(score, 0);
}

export function pickYouTubeMatch(
    target: YouTubeMatchTarget,
    candidates: YouTubeMatchCandidate[],
    options: { requireTopicChannel?: boolean } = {},
): YouTubeMatchCandidate | null {
    let best: { candidate: YouTubeMatchCandidate; score: number } | null = null;
    for (const candidate of candidates) {
        if (options.requireTopicChannel && !isTopicChannel(candidate.uploader)) continue;
        const score = scoreYouTubeCandidate(target, candidate);
        if (score >= MIN_SCORE && (!best || score > best.score)) best = { candidate, score };
    }
    return best?.candidate ?? null;
}
