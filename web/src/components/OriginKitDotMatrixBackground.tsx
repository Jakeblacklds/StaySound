import DottedBackground, {
  type DottedAudioSignal,
} from '@staysound/components/originkit/ui/dotmatrix';
import { type RefObject, useMemo, useRef, useSyncExternalStore } from 'react';
import { useBeatCssVars, useBeatSignal } from '../audio/useBeatSignal';
import { perfProbe } from '../debug/perfProbe';
import type { WebDynamicPalette } from '../library/dynamicColors';

/** How much of the eased beat reaches the field. */
const AMBIENT_PULSE = 0.8;

const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');
function subscribeMotion(update: () => void) {
  reducedMotion.addEventListener('change', update);
  return () => reducedMotion.removeEventListener('change', update);
}

export type DotMatrixVariant = 'player' | 'ambient';

interface OriginKitDotMatrixBackgroundProps {
  palette: WebDynamicPalette;
  isPlaying: boolean;
  motionKey?: string | null;
  reactiveTarget?: RefObject<HTMLElement | null>;
  /**
   * `player` is the full-screen deck; `ambient` is the same field running
   * behind the whole app — coarser, slower, and half as reactive so it stays
   * scenery while you are reading a track list.
   */
  variant?: DotMatrixVariant;
  /**
   * Freezes the field on its last frame. The ambient instance runs behind the
   * whole app, so it keeps drawing two full-screen passes per frame even when
   * the full player is covering it — on WKWebView that budget comes straight
   * out of the lyrics and of the player's own field.
   */
  paused?: boolean;
}

interface VariantTuning {
  frequency: number;
  speed: number;
  cellSize: number;
  gamma: number;
  paletteBias: number;
  reactivity: number;
  fps: number;
  maxDpr: number;
  alpha: [string, string];
  /** Player sits on its own opaque base; ambient lets the app gradient through. */
  opaqueBase: boolean;
}

const TUNING: Record<DotMatrixVariant, VariantTuning> = {
  player: {
    frequency: 1.55,
    speed: 1.65,
    cellSize: 14,
    gamma: 4,
    paletteBias: 7,
    reactivity: 0.68,
    fps: 60,
    maxDpr: 2,
    alpha: ['E8', 'B8'],
    opaqueBase: true,
  },
  ambient: {
    frequency: 1,
    speed: 1.5,
    cellSize: 30,
    gamma: 5,
    paletteBias: 8,
    reactivity: 0.55,
    fps: 30,
    maxDpr: 1.5,
    alpha: ['C4', '8E'],
    opaqueBase: false,
  },
};

/** Stable across renders so the field's frame loop never sees a new callback. */
const reportSlowSubmit = {
  player: (ms: number) => perfProbe.note(`dotmatrix player: GPU tardó ${Math.round(ms)}ms en aceptar un frame`),
  ambient: (ms: number) => perfProbe.note(`dotmatrix ambient: GPU tardó ${Math.round(ms)}ms en aceptar un frame`),
} satisfies Record<DotMatrixVariant, (ms: number) => void>;

function withAlpha(color: string, alpha: string): string {
  const normalized = color.trim();
  return /^#[0-9a-f]{6}$/i.test(normalized) ? `${normalized}${alpha}` : normalized;
}

/**
 * The OriginKit WebGL field, themed with the current album palette and driven
 * by the shared beat reactor. Audio never moves the field directly: it bends
 * the noise velocity, tightens the surface tension so dots fuse into blobs on
 * a transient, and sends one soft wavefront out from the centre per onset.
 */
export function OriginKitDotMatrixBackground({
  palette,
  isPlaying,
  motionKey,
  reactiveTarget,
  variant = 'player',
  paused = false,
}: OriginKitDotMatrixBackgroundProps) {
  const tuning = TUNING[variant];
  const still = useSyncExternalStore(subscribeMotion, () => reducedMotion.matches);
  // The reactor's signal object outlives any single mount, so the shader can
  // keep this reference even across a StrictMode remount.
  const signal = useBeatSignal(isPlaying, motionKey);
  // The field is scenery. Handed the percussive pulse, every kick snapped its
  // surface tension in one frame and the whole pattern jumped; it gets the
  // eased pulse instead, so the beat swells the blobs rather than hitting them.
  const audioSignalRef = useRef<DottedAudioSignal>({
    get accent() { return variant === 'player' ? signal.pulse : 0; },
    get bass() { return signal.bass; },
    get mid() { return signal.mid; },
    get treble() { return signal.treble; },
    get level() { return signal.level; },
    get pulse() { return signal.ambientPulse * AMBIENT_PULSE; },
    get swell() { return signal.swell; },
    get pulseAge() { return signal.pulseAge; },
  });

  const colors = useMemo(() => [
    withAlpha(palette.secondary, tuning.alpha[0]),
    withAlpha(palette.primary, tuning.alpha[1]),
    withAlpha(palette.background, '00'),
  ], [palette.background, palette.primary, palette.secondary, tuning.alpha]);

  useBeatCssVars(reactiveTarget, paused);

  return (
    <div className={`origin-kit-dot-matrix ${variant}`} aria-hidden="true">
      <DottedBackground
        frequency={tuning.frequency}
        speed={tuning.speed}
        bgColor={tuning.opaqueBase ? palette.background : 'transparent'}
        colors={colors}
        cellSize={tuning.cellSize}
        gamma={tuning.gamma}
        paletteBias={tuning.paletteBias}
        useGlyphAtlas={false}
        audioSignalRef={audioSignalRef}
        reactivity={tuning.reactivity}
        fps={tuning.fps}
        maxDpr={tuning.maxDpr}
        paused={paused || still || !isPlaying}
        onSlowFrame={reportSlowSubmit[variant]}
      />
    </div>
  );
}
