/**
 * The one camera of the karaoke. It outlives each song, so the next one starts
 * with everything already compiled, and is let go a few seconds after the last
 * screen that used it.
 */
import { WorldDirector } from './worldDirector';
import { lightColor } from './worldPalette';
import { WorldRenderer, type WorldColors } from './worldRenderer';

const KEEP_MS = 8_000;

export interface WorldSession {
  renderer: WorldRenderer;
  director: WorldDirector;
  /** Colours on screen right now; they drift towards the song's. */
  colors: WorldColors;
  seed: number;
}

let session: WorldSession | null = null;
let releaseTimer = 0;

/** Null when this machine cannot film a world. */
export function openWorld(calm: boolean): WorldSession | null {
  window.clearTimeout(releaseTimer);
  if (session && !session.renderer.lost) return session;
  try {
    session = {
      renderer: new WorldRenderer(document.createElement('canvas')),
      director: new WorldDirector(calm),
      colors: { primary: lightColor('#8ce8ff'), secondary: lightColor('#d6a8ff'), accent: lightColor('#ffe48f') },
      seed: 0,
    };
  } catch {
    session = null;
  }
  return session;
}

export function closeWorld(): void {
  window.clearTimeout(releaseTimer);
  releaseTimer = window.setTimeout(() => {
    session?.renderer.dispose();
    session = null;
  }, KEEP_MS);
}
