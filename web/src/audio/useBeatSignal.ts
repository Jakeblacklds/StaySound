import { type RefObject, useEffect, useRef } from 'react';
import { dotMatrixReactor, type DotMatrixHandle, type DotMatrixSignal } from './dotMatrixReactor';

/**
 * Subscribes a visual to the shared beat reactor and returns its live signal.
 * The object is stable for the lifetime of the page and mutated in place: read
 * it every frame, never copy it.
 */
export function useBeatSignal(isPlaying: boolean, motionKey?: string | null): DotMatrixSignal {
  const handleRef = useRef<DotMatrixHandle | null>(null);
  const playingRef = useRef(isPlaying);
  playingRef.current = isPlaying;

  useEffect(() => {
    const handle = dotMatrixReactor.acquire();
    handleRef.current = handle;
    handle.setPlaying(playingRef.current);
    return () => {
      handle.release();
      handleRef.current = null;
    };
  }, []);

  useEffect(() => {
    handleRef.current?.setPlaying(isPlaying);
  }, [isPlaying]);

  // A new track must not inherit the previous one's envelope, or its opening
  // bar lands on whatever the last song's outro left behind.
  useEffect(() => {
    handleRef.current?.reset();
  }, [motionKey]);

  return dotMatrixReactor.current;
}

/**
 * Mirrors the beat onto `--atmo-*` custom properties of `target`, for the CSS
 * that breathes with the music (the full player's edge glow). Values are only
 * written when their two-decimal form changes.
 */
export function useBeatCssVars(target: RefObject<HTMLElement | null> | undefined, paused = false): void {
  useEffect(() => {
    const element = target?.current;
    if (!element || paused) return;
    const signal = dotMatrixReactor.current;

    let rafId = 0;
    const written = new Map<string, string>();
    const frame = () => {
      rafId = requestAnimationFrame(frame);
      if (document.hidden) return;
      const values: Array<[string, number]> = [
        ['--atmo-bass', signal.bass],
        ['--atmo-mid', signal.mid],
        ['--atmo-treble', signal.treble],
        ['--atmo-bass-smooth', signal.bass],
        ['--atmo-mid-smooth', signal.mid],
        ['--atmo-treble-smooth', signal.treble],
        ['--atmo-swell', signal.swell],
        ['--atmo-beat', signal.pulse * 0.14],
      ];
      for (const [name, value] of values) {
        const serialized = value.toFixed(2);
        if (written.get(name) === serialized) continue;
        written.set(name, serialized);
        element.style.setProperty(name, serialized);
      }
    };
    rafId = requestAnimationFrame(frame);
    return () => cancelAnimationFrame(rafId);
  }, [target, paused]);
}
