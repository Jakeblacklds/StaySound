import type { Track } from '../types/audio';

export function normalizeAutoText(value?: string | null): string {
    return (value ?? '').normalize('NFD').replace(/\p{M}+/gu, '')
        .toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
}

export function scoreAutoQuery(query: string | undefined, ...fields: string[]): number {
    const target = normalizeAutoText(query);
    if (!target) return 0;
    const normalized = fields.map(normalizeAutoText);
    if (normalized.includes(target)) return 100;
    const words = new Set(normalized.flatMap(value => value.split(' ')));
    const requested = target.split(' ');
    return requested.every(word => words.has(word)) ? 50 + Math.min(requested.length, 20) : 0;
}

export function autoQuickAccess(tracks: Track[], recentIds: string[], currentId?: string) {
    const playable = new Set(tracks.map(track => track.id));
    return {
        favorites: tracks.filter(track => track.favorite).map(track => track.id),
        recent: [...new Set(recentIds)].filter(id => playable.has(id)).slice(0, 50),
        added: [...tracks].sort((a, b) => b.dateAdded - a.dateAdded || a.id.localeCompare(b.id))
            .slice(0, 50).map(track => track.id),
        currentTrackId: currentId && playable.has(currentId) ? currentId : undefined,
    };
}

/** Use native shuffle traversal while retaining the original queue for shuffle-off. */
export function orderAutoQueue(queue: Track[], orderedIds: string[]): Track[] {
    if (orderedIds.length !== queue.length || new Set(orderedIds).size !== queue.length) return queue;
    const byId = new Map(queue.map(track => [track.id, track]));
    const ordered = orderedIds.map(id => byId.get(id));
    return ordered.every((track): track is Track => !!track) ? ordered : queue;
}
