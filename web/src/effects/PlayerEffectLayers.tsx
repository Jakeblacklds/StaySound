import { type CSSProperties, memo, type RefObject, useEffect, useRef } from 'react';
import { spectrumEngine } from '../audio/spectrumEngine';
import { rhythmClock } from '../audio/trackRhythm';
import type { DotMatrixSignal } from '../audio/dotMatrixReactor';
import { useBeatCssVars, useBeatSignal } from '../audio/useBeatSignal';
import { DISC_FX_FRAGMENT } from './discFxShader';
import {
  DiscFxModel,
  type DiscFxMode,
  type DiscGeometry,
  discFxMargin,
  type EffectSignal,
  type GlassLight,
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

const quiet: EffectSignal = {
  bass: 0, mid: 0, treble: 0, level: 0, pulse: 0, swell: 0, pulseAge: 8,
};

interface FrameClock {
  still: boolean;
  /** Seconds since the loop started. */
  time: number;
  /** Seconds since the previous drawn frame. */
  dt: number;
  /** Counts drawn frames, for work that only needs doing now and then. */
  index: number;
}

/**
 * One rAF loop capped to a frame rate. A paused player still gets a slow frame
 * so the spectrum can settle and layout and cover updates still reach the canvas.
 */
function runFrames(isPlaying: () => boolean, idleFps: number, draw: (clock: FrameClock) => void): () => void {
  const preference = window.matchMedia('(prefers-reduced-motion: reduce)');
  let time = 0;
  let rafId = 0;
  let last = 0;
  let index = 0;
  const tick = (now: number) => {
    rafId = requestAnimationFrame(tick);
    if (document.hidden) return;
    const still = preference.matches;
    const interval = 1000 / (isPlaying() && !still ? 60 : idleFps);
    const elapsed = last === 0 ? interval : now - last;
    if (elapsed < interval - 1) return;
    last = now;
    // Integrate visible time only. Returning from sleep must not jump the lights.
    const dt = Math.min(0.1, Math.max(1 / 240, elapsed / 1000));
    if (!still && isPlaying()) time += dt;
    draw({ time, dt, index, still });
    index += 1;
  };
  rafId = requestAnimationFrame(tick);
  return () => cancelAnimationFrame(rafId);
}

interface StageLightsProps {
  glassLight?: GlassLight;
  effect?: 'escenario' | 'waveform' | 'refraccion';
  reactiveTarget?: RefObject<HTMLElement | null>;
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

/** Full-window illumination, with the record as the light source. */
export const StageLights = memo(function StageLights({
  glassLight,
  effect = 'escenario',
  reactiveTarget,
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
  useBeatCssVars(reactiveTarget);
  const live = useRef({ isPlaying, tint, tint2, motionKey });
  live.current = { isPlaying, tint, tint2, motionKey };

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const surface = new EffectSurface(canvas, STAGE_LIGHTS_FRAGMENT);
    // Vary the initial lighting once per opening. Only music steers it after that.
    const startOffset = !compact && effect === 'escenario' ? Math.random() * 12 : 0;
    const model = new StageLightsModel(compact, effect, startOffset, glassLight);
    let track = live.current.motionKey;
    const sheen = anchorRef.current?.querySelector<HTMLElement>('.stage-sheen');
    const bands = new Float32Array(SPECTRUM_BANDS);
    // Soft light survives a coarse canvas; the full stage is drawn below CSS
    // resolution and scaled up, which is most of what keeps it cheap.
    const scale = compact ? Math.min(window.devicePixelRatio || 1, 2) : 0.75;
    const disc: DiscGeometry = { x: 0, y: 0, r: 0 };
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
      if (track !== live.current.motionKey) {
        model.resetSpectrum();
        track = live.current.motionKey;
      }
      if (!clock.still) spectrumEngine.readBands(bands);
      surface.draw(model.frame({
        width: canvas.width,
        height: canvas.height,
        unit: scale,
        time: clock.time,
        dt: clock.dt,
        disc,
        signal: clock.still ? quiet : signal,
        beat: clock.still ? null : rhythmClock.position(),
        bands,
        isPlaying: live.current.isPlaying && !clock.still,
        tint: tintColor,
        tint2: tint2Color,
      }));
      if (sheen) {
        const opacity = clock.still || !live.current.isPlaying ? '0' : '1';
        if (sheen.style.opacity !== opacity) sheen.style.opacity = opacity;
        const { position, optics } = model.phrase;
        const transform = 'translate(' + (50 * position[0]).toFixed(3) + '%, ' +
          (50 * position[1]).toFixed(3) + '%) rotate(' + optics[0].toFixed(4) + 'rad)';
        sheen.style.setProperty('--reflection', transform);
      }
    });
    return () => {
      stop();
      surface.dispose();
    };
  }, [anchorRef, compact, effect, signal, glassLight]);

  return <canvas ref={canvasRef} className={`player-fx-stage ${compact ? 'compact' : ''} ${className ?? ''}`} aria-hidden="true" />;
});

interface DiscFxProps {
  glassLight?: GlassLight;
  mode: DiscFxMode;
  isPlaying: boolean;
  motionKey?: string | null;
  tint?: string;
  tint2?: string;
  /** The 64px disc in the bar: fewer, shorter bars and fewer glass facets. */
  compact?: boolean;
}

/**
 * What a theme draws on and around the disc. Place it inside the disc's own
 * (square, positioned) box: it centres itself and reaches past the edge by as
 * much as its mode needs.
 */
export const DiscFx = memo(function DiscFx({
  glassLight,
  mode,
  isPlaying,
  motionKey,
  tint,
  tint2,
  compact = false,
}: DiscFxProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const signal = useBeatSignal(isPlaying, motionKey);
  const live = useRef({ isPlaying, tint, tint2 });
  live.current = { isPlaying, tint, tint2 };
  const margin = discFxMargin(mode, compact);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (mode !== 'glass' || !canvas) return;
    canvas.classList.remove('is-settled');
    const settle = window.setTimeout(() => canvas.classList.add('is-settled'), 700);
    return () => window.clearTimeout(settle);
  }, [motionKey, mode]);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const surface = new EffectSurface(canvas, DISC_FX_FRAGMENT);
    const model = new DiscFxModel(mode, compact, glassLight);
    const bands = new Float32Array(SPECTRUM_BANDS);
    const disc: DiscGeometry = { x: 0, y: 0, r: 0 };
    const spec = discFxMargin(mode, compact);
    let scale = 1;
    // The glass needs the real onset to size its ripple; everything else breathes.
    const heard: EffectSignal = mode === 'glass' ? signal : ambientView(signal);
    let tintColor = effectTint(live.current.tint ?? rootColor('--dyn-accent'));
    let tint2Color = effectTint(live.current.tint2 ?? rootColor('--dyn-secondary'));

    const measure = () => {
      const size = canvas.clientWidth;
      if (size <= 0) {
        disc.r = 0;
        return;
      }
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
      if (!clock.still && (mode === 'ring' || (mode === 'glass' && !glassLight))) spectrumEngine.readBands(bands);
      surface.draw(model.frame({
        width: canvas.width,
        height: canvas.height,
        unit: scale,
        time: clock.time,
        dt: clock.dt,
        disc,
        signal: clock.still ? quiet : heard,
        beat: clock.still ? null : rhythmClock.position(),
        bands,
        isPlaying: live.current.isPlaying && !clock.still,
        tint: tintColor,
        tint2: tint2Color,
      }));
    });
    return () => {
      stop();
      surface.dispose();
    };
  }, [compact, mode, signal, glassLight]);

  return (
    <canvas
      ref={canvasRef}
      className={`player-fx-disc is-${mode} ${compact ? 'compact' : ''}`}
      style={{ '--fx-margin': `calc(${margin.px}px + ${margin.ratio * 100}%)` } as CSSProperties}
      aria-hidden="true"
    />
  );
});
