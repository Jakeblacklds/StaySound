/**
 * Turns the music and the layout into the uniforms each player effect draws
 * with. Pure and framework-free on purpose: the same code runs in the app and
 * in the off-browser preview that renders the shaders to PNG.
 */
import { DISC_FX_GLASS, DISC_FX_MATRIX, DISC_FX_MAX_BARS, DISC_FX_RING } from './discFxShader';

export interface EffectSignal {
  bass: number;
  mid: number;
  treble: number;
  level: number;
  /** Percussive onset envelope, 0..1. */
  pulse: number;
  /** Slow loudness envelope, 0..1. */
  swell: number;
  /** Seconds since the last onset. */
  pulseAge: number;
}

/** Number of log-spaced analysis bands the models read (45 Hz to 16 kHz). */
export const SPECTRUM_BANDS = 64;

export type Rgb = [number, number, number];
export type UniformMap = Record<string, number | number[] | Float32Array>;

/** Disc centre and radius in canvas pixels, measured from the top-left. */
export interface DiscGeometry {
  x: number;
  y: number;
  r: number;
}

const AMBER: Rgb = [1, 0.64, 0.1];

/** `#rgb`, `#rrggbb` or `rgb()/rgba()`; anything else falls back to amber. */
export function parseColor(input: string | null | undefined): Rgb {
  if (!input) return AMBER;
  const value = input.trim();
  const hex = /^#([0-9a-f]{6}|[0-9a-f]{3})(?:[0-9a-f]{2})?$/i.exec(value)?.[1];
  if (hex) {
    const full = hex.length === 3 ? hex.split('').map(c => c + c).join('') : hex;
    return [
      parseInt(full.slice(0, 2), 16) / 255,
      parseInt(full.slice(2, 4), 16) / 255,
      parseInt(full.slice(4, 6), 16) / 255,
    ];
  }
  const rgb = /rgba?\(\s*([\d.]+)[\s,]+([\d.]+)[\s,]+([\d.]+)/i.exec(value);
  if (rgb) return [Number(rgb[1]) / 255, Number(rgb[2]) / 255, Number(rgb[3]) / 255];
  return AMBER;
}

/**
 * A lighter, more saturated tint of the same hue: what a colour looks like as
 * emitted light. `lift` is how far lightness travels toward white.
 */
export function luminousTint(color: Rgb, lift: number, satBoost: number): Rgb {
  const [r, g, b] = color;
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  let h = 0;
  let s = 0;
  let l = (max + min) / 2;
  const d = max - min;
  if (d > 1e-5) {
    s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
    if (max === r) h = (g - b) / d + (g < b ? 6 : 0);
    else if (max === g) h = (b - r) / d + 2;
    else h = (r - g) / d + 4;
    h /= 6;
  }
  s = clamp01(s + satBoost);
  l = clamp01(l + (1 - l) * clamp01(lift));
  if (s <= 1e-5) return [l, l, l];
  const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
  const p = 2 * l - q;
  return [hueToChannel(p, q, h + 1 / 3), hueToChannel(p, q, h), hueToChannel(p, q, h - 1 / 3)];
}

function hueToChannel(p: number, q: number, t: number): number {
  let x = t;
  if (x < 0) x += 1;
  if (x > 1) x -= 1;
  if (x < 1 / 6) return p + (q - p) * 6 * x;
  if (x < 1 / 2) return q;
  if (x < 2 / 3) return p + (q - p) * (2 / 3 - x) * 6;
  return p;
}

/**
 * A dark cover gives a primary too dim to read as light; lift it to a usable
 * brightness without changing its hue.
 */
export function effectTint(color: string | null | undefined): Rgb {
  const rgb = parseColor(color);
  const peak = Math.max(rgb[0], rgb[1], rgb[2]);
  if (peak >= 0.55) return rgb;
  if (peak < 0.02) return AMBER;
  const gain = 0.55 / peak;
  return [rgb[0] * gain, rgb[1] * gain, rgb[2] * gain];
}

function clamp01(value: number): number {
  return Math.max(0, Math.min(1, value));
}

/** Time-constant follower (seconds): frame-rate independent. */
function approach(current: number, target: number, dt: number, tau: number): number {
  if (tau <= 0) return target;
  return current + (target - current) * (1 - Math.exp(-dt / tau));
}

function bandAverage(bands: ArrayLike<number>, from: number, to: number): number {
  const lo = Math.max(0, Math.min(bands.length - 1, Math.floor(from)));
  const hi = Math.max(lo + 1, Math.min(bands.length, Math.ceil(to)));
  let sum = 0;
  for (let i = lo; i < hi; i += 1) sum += bands[i];
  return sum / (hi - lo);
}

/** Catmull-Rom sample of the bands at a fractional index. */
function sampleBands(bands: ArrayLike<number>, index: number): number {
  const last = bands.length - 1;
  const i1 = Math.max(0, Math.min(last, Math.floor(index)));
  const f = Math.max(0, Math.min(1, index - i1));
  const p0 = bands[Math.max(0, i1 - 1)];
  const p1 = bands[i1];
  const p2 = bands[Math.min(last, i1 + 1)];
  const p3 = bands[Math.min(last, i1 + 2)];
  const value = 0.5 * (2 * p1 + (p2 - p0) * f +
    (2 * p0 - 5 * p1 + 4 * p2 - p3) * f * f +
    (3 * p1 - p0 - 3 * p2 + p3) * f * f * f);
  return Math.max(0, value);
}

export interface EffectFrame {
  /** Canvas size in device pixels. */
  width: number;
  height: number;
  /** One CSS pixel in canvas pixels. */
  unit: number;
  /** Seconds since the effect started. */
  time: number;
  /** Seconds since the previous frame. */
  dt: number;
  disc: DiscGeometry;
  signal: EffectSignal;
  /** {@link SPECTRUM_BANDS} log-spaced band levels, 0..1; all zero in silence. */
  bands: ArrayLike<number>;
  isPlaying: boolean;
  tint: Rgb;
  /** The track's second colour; fills, the top of the ring, the caustics. */
  tint2: Rgb;
}

// ---------------------------------------------------------------------------------
// Escenario
// ---------------------------------------------------------------------------------

/**
 * The rig keeps its shape around the disc. `full` is Android's composition (key
 * straight above, fills from the upper corners, two up-lights from the floor);
 * `compact` pushes the fixtures above a 150px bar and drops the floor lights,
 * which would cross the track's title.
 */
export class StageLightsModel {
  private readonly rays = new Float32Array(6);

  constructor(private readonly compact: boolean) {}

  frame(input: EffectFrame): UniformMap {
    const { disc, signal, bands, dt } = input;
    // Each fixture lobe follows its own slice of the mids, so a chord fans the light open.
    const lo = bands.length * 0.2;
    const span = bands.length * 0.52;
    for (let i = 0; i < 6; i += 1) {
      const raw = bandAverage(bands, lo + (span * i) / 6, lo + (span * (i + 1)) / 6);
      // The analyser reports decibels, which sit high and move little; open them up.
      const target = input.isPlaying ? Math.pow(clamp01((raw - 0.34) / 0.5), 1.4) : 0;
      this.rays[i] = approach(this.rays[i], target, dt, target > this.rays[i] ? 0.06 : 0.34);
    }

    const r = disc.r;
    const fixtures = this.compact
      ? { key: [0, -2.9], left: [-2.6, -2.7], right: [2.6, -2.7], floorLeft: [0, 0], floorRight: [0, 0] }
      : { key: [0, -2.5], left: [-1.65, -1.7], right: [1.65, -1.7], floorLeft: [-1.5, 3.9], floorRight: [1.5, 3.9] };
    const at = (offset: number[]) => [disc.x + offset[0] * r, disc.y + offset[1] * r];

    return {
      uRes: [input.width, input.height],
      uTime: input.time,
      uDisc: [disc.x, disc.y],
      uDiscR: r,
      uUnit: input.unit,
      uBass: signal.bass,
      uLevel: signal.level,
      uTreble: clamp01(signal.treble * 0.9),
      uPulse: signal.pulse,
      uRaysLow: [this.rays[0], this.rays[1], this.rays[2]],
      uRaysHigh: [this.rays[3], this.rays[4], this.rays[5]],
      uKey: at(fixtures.key),
      uFillLeft: at(fixtures.left),
      uFillRight: at(fixtures.right),
      uFloorLeft: at(fixtures.floorLeft),
      uFloorRight: at(fixtures.floorRight),
      uFloorGain: this.compact ? 0 : 1,
      // The bar is chrome people read all day; the rig is held well back there.
      uMaster: this.compact ? 0.62 : 0.9,
      uTint: input.tint,
      uTint2: input.tint2,
      uHot: luminousTint(input.tint, 0.52, 0.12),
      uFloorPool: this.compact ? 0 : 1,
    };
  }
}

// ---------------------------------------------------------------------------------
// Waveform, Refracción and the bar's Psicodelia
// ---------------------------------------------------------------------------------

export type DiscFxMode = 'ring' | 'glass' | 'matrix';

/** Seconds a ripple takes to cross the glass, and how long its wake lasts outside. */
export const LENS_RIPPLE_SECONDS = 0.55;
const LENS_WAKE_SECONDS = 0.9;
const CONTOUR_KERNEL = [0.1, 0.24, 0.32, 0.24, 0.1];

/** How far past the disc each mode draws, as CSS pixels and as a share of its diameter. */
export function discFxMargin(mode: DiscFxMode, compact: boolean): { px: number; ratio: number } {
  if (mode === 'ring') return { px: compact ? 24 : 48, ratio: 0 };
  if (mode === 'glass') return { px: 0, ratio: compact ? 0.45 : 0.3 };
  return { px: 0, ratio: 0.85 };
}

export class DiscFxModel {
  private readonly half: number;
  private readonly levels: Float32Array;
  private readonly raw: Float32Array;
  private readonly drawn = new Float32Array(DISC_FX_MAX_BARS);
  private readonly peaks = new Float32Array(DISC_FX_MAX_BARS);
  private readonly peakFall = new Float32Array(DISC_FX_MAX_BARS);
  private gain = 0.3;
  private lastAge = 8;
  private rippleStrength = 0;

  constructor(private readonly mode: DiscFxMode, private readonly compact: boolean) {
    // A small disc carries fewer, shorter bars so the ring stays a ring of filaments.
    this.half = compact ? 32 : DISC_FX_MAX_BARS;
    this.levels = new Float32Array(this.half);
    this.raw = new Float32Array(this.half);
  }

  frame(input: EffectFrame, hasCover: boolean, coverScale: [number, number]): UniformMap {
    const { disc, signal } = input;
    const uniforms: UniformMap = {
      uRes: [input.width, input.height],
      uCenter: [disc.x, disc.y],
      uRadius: disc.r,
      uUnit: input.unit,
      uTime: input.time,
      uMode: this.mode === 'ring' ? DISC_FX_RING : this.mode === 'glass' ? DISC_FX_GLASS : DISC_FX_MATRIX,
      uMaster: 1,
      uTint: input.tint,
      uTint2: input.tint2,
      uHot: luminousTint(input.tint, this.mode === 'glass' ? 0.78 : 0.52, this.mode === 'glass' ? 0.04 : 0.12),
      uBeat: [signal.pulse, signal.swell, signal.pulseAge],
      uBass: signal.bass,
      uLevels: this.drawn,
      uPeaks: this.peaks,
      uBars: this.half,
      uRing: [0, 0, 0],
      uRoot: input.tint,
      uTip: input.tint,
      uTip2: input.tint2,
      uBreath: 1,
      uMargin: Math.max(1, Math.min(disc.x, disc.y) - disc.r),
      uHasCover: hasCover ? 1 : 0,
      uCoverScale: coverScale,
      uRipple: [LENS_RIPPLE_SECONDS, 0, LENS_WAKE_SECONDS],
      uWake: [0, 0],
    };

    if (this.mode === 'ring') this.ring(input, uniforms);
    else if (this.mode === 'glass') this.glass(input, uniforms);
    else uniforms.uMaster = 0.62;
    return uniforms;
  }

  private ring(input: EffectFrame, uniforms: UniformMap): void {
    const { bands, dt, unit } = input;
    const half = this.half;
    const lo = bands.length * 0.04;
    const span = bands.length * 0.9;

    // The ring keeps its own gain: the tallest bar of the last few seconds reaches the
    // top, whatever the master level, and everything else keeps its distance from it.
    let loudest = 0;
    for (let i = 0; i < half; i += 1) {
      const position = (i + 0.5) / half;
      // Recorded music tilts toward the lows; lift the top so the whole ring speaks.
      const value = input.isPlaying ? sampleBands(bands, lo + position * span) * (0.8 + 0.7 * position) : 0;
      this.raw[i] = value;
      if (value > loudest) loudest = value;
    }
    this.gain = Math.max(0.3, approach(this.gain, loudest, dt, loudest > this.gain ? 0.12 : 5));
    for (let i = 0; i < half; i += 1) {
      // Decibel bands idle around half scale: take that floor out, then expand, so
      // quiet bins stay near the dotted ring and the peaks have somewhere to go.
      const normalized = clamp01((this.raw[i] / this.gain - 0.42) / 0.58);
      const target = Math.pow(normalized, 1.7);
      this.levels[i] = approach(this.levels[i], target, dt, target > this.levels[i] ? 0.03 : 0.2);
    }
    // Blur across neighbours so the bars trace one contour instead of jittering alone.
    const bars = half * 2;
    const mirrored = (bar: number) => (bar < half ? bar : bars - 1 - bar);
    for (let k = 0; k < half; k += 1) {
      let level = 0;
      for (let tap = -2; tap <= 2; tap += 1) {
        level += this.levels[mirrored((k + tap + bars) % bars)] * CONTOUR_KERNEL[tap + 2];
      }
      this.drawn[k] = level;
      // Each cap holds for a moment at the bar's last high, then falls with weight.
      if (level >= this.peaks[k]) {
        this.peaks[k] = level;
        this.peakFall[k] = -0.35;
      } else {
        this.peakFall[k] += dt * 2.4;
        this.peaks[k] = Math.max(level, this.peaks[k] - Math.max(0, this.peakFall[k]) * dt);
      }
    }

    uniforms.uRing = this.compact ? [5 * unit, 10 * unit, 1.25 * unit] : [8 * unit, 23 * unit, 2 * unit];
    uniforms.uRoot = luminousTint(input.tint, 0.12, 0.16);
    uniforms.uTip = luminousTint(input.tint, 0.55, 0.12);
    uniforms.uTip2 = luminousTint(input.tint2, 0.55, 0.12);
    uniforms.uBreath = input.isPlaying ? 1 : 0.62 + 0.18 * Math.sin(input.time * 1.1);
  }

  private glass(input: EffectFrame, uniforms: UniformMap): void {
    const { signal } = input;
    // An onset resets pulseAge; its strength is the height the pulse reaches just after.
    if (signal.pulseAge < this.lastAge) this.rippleStrength = 0.3;
    if (signal.pulseAge < 0.16) this.rippleStrength = Math.max(this.rippleStrength, clamp01(signal.pulse * 1.3));
    this.lastAge = signal.pulseAge;
    uniforms.uRipple = [LENS_RIPPLE_SECONDS, input.isPlaying ? this.rippleStrength : 0, LENS_WAKE_SECONDS];
    // Around the small disc the ring travels further, as a finer line.
    uniforms.uWake = this.compact ? [0.7, 0.5] : [0.42, 1];
    if (!input.isPlaying) uniforms.uBeat = [0, 0, 8];
  }
}
