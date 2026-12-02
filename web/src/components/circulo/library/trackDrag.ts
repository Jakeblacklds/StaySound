import type { Track } from '@staysound/types/audio';
import type { PointerEvent as ReactPointerEvent } from 'react';
import { MOTION, reduceMotion } from '../../../motion/motionSystem';
import { addTrackWithNotice } from './trackMenuStore';

const DRAG_THRESHOLD = 6;

/**
 * Dragging a song onto a playlist in the column. Built on pointer events rather than HTML5
 * drag and drop, which Tauri's own file-drop handling can swallow inside the webview.
 * Any element with `data-drop-playlist` is a target.
 */
export function beginTrackDrag(event: ReactPointerEvent<HTMLElement>, track: Track): void {
  if (event.button !== 0 || (event.target as HTMLElement).closest('button')) return;
  const source = event.currentTarget;
  const startX = event.clientX;
  const startY = event.clientY;
  let ghost: HTMLElement | null = null;
  let target: HTMLElement | null = null;

  const setTarget = (next: HTMLElement | null) => {
    if (next === target) return;
    target?.classList.remove('over');
    next?.classList.add('over');
    target = next;
  };

  const move = (moveEvent: PointerEvent) => {
    if (!ghost) {
      if (Math.hypot(moveEvent.clientX - startX, moveEvent.clientY - startY) < DRAG_THRESHOLD) return;
      ghost = document.createElement('div');
      ghost.className = 'lib-drag-ghost';
      const art = source.querySelector('.circ-art-disc')?.cloneNode(true);
      if (art) ghost.appendChild(art);
      ghost.appendChild(document.createTextNode(track.title));
      document.body.appendChild(ghost);
      document.body.classList.add('lib-dragging');
      window.getSelection()?.removeAllRanges();
    }
    ghost.style.transform = `translate(${moveEvent.clientX - 24}px, ${moveEvent.clientY - 24}px)`;
    setTarget(document.elementFromPoint(moveEvent.clientX, moveEvent.clientY)
      ?.closest<HTMLElement>('[data-drop-playlist]') ?? null);
  };

  const finish = (drop: boolean) => {
    window.removeEventListener('pointermove', move);
    window.removeEventListener('pointerup', up);
    window.removeEventListener('pointercancel', cancel);
    window.removeEventListener('keydown', key, true);
    if (!ghost) return;
    const playlistId = target?.dataset.dropPlaylist;
    setTarget(null);
    document.body.classList.remove('lib-dragging');
    const released = ghost;
    // The release would otherwise read as a click and start the song.
    const swallow = (click: MouseEvent) => { click.stopPropagation(); click.preventDefault(); };
    window.addEventListener('click', swallow, { capture: true, once: true });
    window.setTimeout(() => window.removeEventListener('click', swallow, true), 50);
    if (drop && playlistId) {
      // The disc carries on from the pointer into the playlist.
      addTrackWithNotice(playlistId, track, released.querySelector('.circ-art-disc'));
      released.remove();
      return;
    }
    // Let go elsewhere: the song goes back to the row it came from.
    const home = source.getBoundingClientRect();
    if (reduceMotion()) { released.remove(); return; }
    released.animate(
      [{ transform: released.style.transform, opacity: 1 }, { transform: `translate(${home.left + 16}px, ${home.top + 10}px)`, opacity: 0 }],
      { duration: MOTION.exit, easing: MOTION.easeEnter, fill: 'forwards' },
    ).finished.catch(() => undefined).finally(() => released.remove());
  };
  const up = () => finish(true);
  const cancel = () => finish(false);
  const key = (keyEvent: KeyboardEvent) => { if (keyEvent.key === 'Escape') finish(false); };

  window.addEventListener('pointermove', move);
  window.addEventListener('pointerup', up);
  window.addEventListener('pointercancel', cancel);
  window.addEventListener('keydown', key, true);
}
