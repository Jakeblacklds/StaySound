import type { Track } from '@staysound/types/audio';

export interface QueueState {
  queue: Track[];
  queueIndex: number;
}

/**
 * Puts `track` right after the one playing ("next") or at the end ("last"). A track already
 * queued moves instead of appearing twice, so the queue never holds two rows with one id.
 * Asking to queue the song that is playing changes nothing.
 */
export function queueInsert({ queue, queueIndex }: QueueState, track: Track, where: 'next' | 'last'): QueueState {
  const current = queue[queueIndex];
  if (current?.id === track.id) return { queue, queueIndex };
  const rest = queue.filter(item => item.id !== track.id);
  const index = current ? rest.findIndex(item => item.id === current.id) : -1;
  rest.splice(where === 'next' ? index + 1 : rest.length, 0, track);
  return { queue: rest, queueIndex: index };
}
