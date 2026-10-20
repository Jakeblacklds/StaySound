import { type CSSProperties, memo, type RefObject, useEffect, useRef } from 'react';
import { spectrumEngine } from '../audio/spectrumEngine';
import type { DotMatrixSignal } from '../audio/dotMatrixReactor';
import { useBeatCssVars, useBeatSignal } from '../audio/useBeatSignal';
import { extractionCandidates } from '../library/dynamicColors';
import { DISC_FX_FRAGMENT } from './discFxShader';
import {
  DiscFxModel,
  type DiscFxMode,
  type DiscGeometry,
  discFxMargin,
  type EffectSignal,
  effectTint,
  SPECTRUM_BANDS,
  StageLightsModel,
} from './effectModels';
import { EffectSurface } from './effectSurface';
import { STAGE_LIGHTS_FRAGMENT } from './stageLightsShader';
import '../styles/player-effects.css';

/** The track colours Círculo already publishes on the root, for the bar's light. */
function rootColor(name: '--dyn-accent' | '--dyn-secondary'): string {
  return getComputedStyle(document.documentElement).getPropertyValue(name);
}

/**
 * The beat as ambient effects should feel it: the eased pulse, so a kick swells
 * the light instead of flashing it. Onset timing (pulseAge) is unchanged.
 */
function ambientView(signal: DotMatrixSignal): EffectSignal {
  return {
    get bass() { return signal.bass; },
    get mid() { return signal.mid; },
    get treble() { return signal.treble; },
    get level() { return signal.level; },
    get pulse() { return signal.ambientPulse; },
    get swell() { return signal.swell; },
    get pulseAge() { return signal.pulseAge; },
  };
}

interface FrameClock {
  /** Seconds since the loop started. */
  time: number;
  /** Seconds since the previous drawn frame. */
  dt: number;
  /** Counts drawn frames, for work that only needs doing now and then. */
  index: number;
}

/**
 * One rAF loop capped to a frame rate. A paused player still gets a slow frame
 * so the picture settles and resting motion (sheen, breath) keeps going.
 */
function runFrames(isPlaying: () => boolean, idleFps: number, draw: (clock: FrameClock) => void): () => void {
  const started = performance.now();
  let rafId = 0;
  let last = 0;
  let index = 0;
  const tick = (now: number) => {
    rafId = requestAnimationFrame(tick);
    if (document.hidden) return;
    const interval = 1000 / (isPlaying() ? 60 : idleFps);
    const elapsed = last === 0 ? interval : now - last;
    if (elapsed < interval - 1) return;
    last = now;
    draw({ time: (now - started) / 1000, dt: Math.min(0.1, Math.max(1 / 240, elapsed / 1000)), index });
    index += 1;
  };
  rafId = requestAnimationFrame(tick);
  return () => cancelAnimationFrame(rafId);
}

interface StageLightsProps {
  /** The disc the rig aims at. */
  anchorRef: RefObject<HTMLElement | null>;
  isPlaying: boolean;
  motionKey?: string | null;
  /** Light colours; the bar omits them and follows the track's. */
  tint?: string;
  tint2?: string;
  /** The bar's rig: fixtures above the bar, no floor lights, held back. */
  compact?: boolean;
  className?: string;
}

/** "Escenario": concert fixtures aimed at the disc, filling whatever box the canvas is given. */
export const StageLights = memo(function StageLights({
  anchorRef,
  isPlaying,
  motionKey,
  tint,
  tint2,
  compact = false,
  className,
}: StageLightsProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const signal = useBeatSignal(isPlaying, motionKey);
  const live = useRef({ isPlaying, tint, tint2 });
  live.current = { isPlaying, tint, tint2 };

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const surface = new EffectSurface(canvas, STAGE_LIGHTS_FRAGMENT);
    const model = new StageLightsModel(compact);
    const bands = new Float32Array(SPECTRUM_BANDS);
    // Soft light survives a coarse canvas; the full stage is drawn below CSS
    // resolution and scaled up, which is most of what keeps it cheap.
    const scale = compact ? Math.min(window.devicePixelRatio || 1, 2) : 0.75;
    const disc: DiscGeometry = { x: 0, y: 0, r: 0 };
    const calm = ambientView(signal);
    let tintColor = effectTint(live.current.tint ?? rootColor('--dyn-accent'));
    let tint2Color = effectTint(live.current.tint2 ?? rootColor('--dyn-secondary'));

    const measure = () => {
      const box = canvas.getBoundingClientRect();
      const anchor = anchorRef.current?.getBoundingClientRect();
      surface.resize(box.width * scale, box.height * scale);
      if (!anchor || anchor.width === 0) {
        disc.r = 0;
        return;
      }
      disc.x = (anchor.left + anchor.width / 2 - box.left) * scale;
      disc.y = (anchor.top + anchor.height / 2 - box.top) * scale;
      disc.r = (Math.min(anchor.width, anchor.height) / 2) * scale;
      tintColor = effectTint(live.current.tint ?? rootColor('--dyn-accent'));
      tint2Color = effectTint(live.current.tint2 ?? rootColor('--dyn-secondary'));
    };

    const stop = runFrames(() => live.current.isPlaying, 20, clock => {
      if (!surface.ready) return;
      // The disc moves when a track swaps in or the window resizes; a few
      // checks a second follow it without measuring layout every frame.
      if (clock.index % 12 === 0) measure();
      if (disc.r <= 0) return;
      spectrumEngine.readBands(bands);
      surface.draw(model.frame({
        width: canvas.width,
        height: canvas.height,
        unit: scale,
        time: clock.time,
        dt: clock.dt,
        disc,
        signal: calm,
        bands,
        isPlaying: live.current.isPlaying,
        tint: tintColor,
        tint2: tint2Color,
      }));
    });
    return () => {
      stop();
      surface.dispose();
    };
  }, [anchorRef, compact, signal]);

  return <canvas ref={canvasRef} className={`player-fx-stage ${compact ? 'compact' : ''} ${className ?? ''}`} aria-hidden="true" />;
});

interface DiscFxProps {
  mode: DiscFxMode;
  isPlaying: boolean;
  motionKey?: string | null;
  tint?: string;
  tint2?: string;
  /** The 64px disc in the bar: fewer, shorter bars and a finer wake. */
  compact?: boolean;
  /**
   * The cover the glass refracts. Leave empty while a live cover is playing or
   * the picture failed: the glass then lays only its highlights over the disc.
   */
  artworkSrc?: string | null;
}

/**
 * What a theme draws on and around the disc. Place it inside the disc's own
 * (square, positioned) box: it centres itself and reaches past the edge by as
 * much as its mode needs.
 */
export const DiscFx = memo(function DiscFx({
  mode,
  isPlaying,
  motionKey,
  tint,
  tint2,
  compact = false,
  artworkSrc,
}: DiscFxProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const signal = useBeatSignal(isPlaying, motionKey);
  const live = useRef({ isPlaying, tint, tint2 });
  live.current = { isPlaying, tint, tint2 };
  const cover = useRef<{ image: HTMLImageElement | null; scale: [number, number]; uploaded: boolean }>({
    image: null,
    scale: [1, 1],
    uploaded: false,
  });
  const margin = discFxMargin(mode, compact);

  // The glass replaces the cover it sits on, so it only goes opaque once it has
  // the same picture, and only after the artwork's own swap animation is done.
  useEffect(() => {
    const canvas = canvasRef.current;
    cover.current = { image: null, scale: [1, 1], uploaded: false };
    if (mode !== 'glass' || !canvas) return;
    canvas.classList.remove('is-settled');
    let cancelled = false;
    const settle = window.setTimeout(() => {
      if (!cancelled) canvas.classList.add('is-settled');
    }, 700);
    if (!artworkSrc) return () => { cancelled = true; window.clearTimeout(settle); };

    const candidates = extractionCandidates(artworkSrc);
    const tryNext = (index: number) => {
      if (cancelled || index >= candidates.length) return;
      const image = new Image();
      image.crossOrigin = 'anonymous';
      image.onload = () => {
        if (cancelled) return;
        const { naturalWidth: w, naturalHeight: h } = image;
        if (!w || !h) return;
        cover.current = { image, scale: w > h ? [h / w, 1] : [1, w / h], uploaded: false };
      };
      image.onerror = () => tryNext(index + 1);
      image.src = candidates[index];
    };
    tryNext(0);
    return () => {
      cancelled = true;
      window.clearTimeout(settle);
    };
  }, [artworkSrc, mode]);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const surface = new EffectSurface(canvas, DISC_FX_FRAGMENT);
    const model = new DiscFxModel(mode, compact);
    const bands = new Float32Array(SPECTRUM_BANDS);
    const disc: DiscGeometry = { x: 0, y: 0, r: 0 };
    const spec = discFxMargin(mode, compact);
    let scale = 1;
    // The glass needs the real onset to size its ripple; everything else breathes.
    const heard: EffectSignal = mode === 'glass' ? signal : ambientView(signal);
    let tintColor = effectTint(live.current.tint ?? rootColor('--dyn-accent'));
    let tint2Color = effectTint(live.current.tint2 ?? rootColor('--dyn-secondary'));
    let hasCover = false;
    surface.onRestored = () => { cover.current.uploaded = false; };

    const measure = () => {
      const size = canvas.clientWidth;
      if (size <= 0) {
        disc.r = 0;
        return;
      }
      // Sharp enough for a cover the glass redraws, never more than ~4M pixels.
      scale = Math.min(window.devicePixelRatio || 1, 2, 2048 / size);
      surface.resize(size * scale, size * scale);
      const diameter = (size - 2 * spec.px) / (1 + 2 * spec.ratio);
      disc.x = (size * scale) / 2;
      disc.y = (size * scale) / 2;
      disc.r = (diameter * scale) / 2;
      tintColor = effectTint(live.current.tint ?? rootColor('--dyn-accent'));
      tint2Color = effectTint(live.current.tint2 ?? rootColor('--dyn-secondary'));
    };

    const stop = runFrames(() => live.current.isPlaying, mode === 'glass' ? 12 : 20, clock => {
      if (!surface.ready) return;
      if (clock.index % 12 === 0) measure();
      if (disc.r <= 0) return;
      const pending = cover.current;
      if (mode === 'glass' && !pending.uploaded) {
        pending.uploaded = true;
        // A tainted image throws here; the glass falls back to highlights only.
        hasCover = pending.image ? surface.setCover(pending.image) : false;
      }
      if (mode === 'ring') spectrumEngine.readBands(bands);
      surface.draw(model.frame({
        width: canvas.width,
        height: canvas.height,
        unit: scale,
        time: clock.time,
        dt: clock.dt,
        disc,
        signal: heard,
        bands,
        isPlaying: live.current.isPlaying,
        tint: tintColor,
        tint2: tint2Color,
      }, hasCover, pending.scale));
    });
    return () => {
      stop();
      surface.dispose();
    };
  }, [compact, mode, signal]);

  return (
    <canvas
      ref={canvasRef}
      className={`player-fx-disc is-${mode} ${compact ? 'compact' : ''}`}
      style={{ '--fx-margin': `calc(${margin.px}px + ${margin.ratio * 100}%)` } as CSSProperties}
      aria-hidden="true"
    />
  );
});

interface BeatVarsProps {
  target: RefObject<HTMLElement | null>;
  isPlaying: boolean;
  motionKey?: string | null;
}

/**
 * Keeps the beat's CSS variables flowing when no canvas background is mounted
 * to write them — the full player's edge glow breathes with them in every theme.
 */
export function BeatVars({ target, isPlaying, motionKey }: BeatVarsProps) {
  useBeatSignal(isPlaying, motionKey);
  useBeatCssVars(target);
  return null;
}
