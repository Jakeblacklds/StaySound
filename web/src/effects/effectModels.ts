/**
 * Turns the music and the layout into the uniforms each player effect draws
 * with. Pure and framework-free on purpose: the same code runs in the app and
 * in the off-browser preview that renders the shaders to PNG.
 */
import type { BeatPosition } from '../audio/rhythmAnalysis';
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
  /**
   * Where playback sits in the track's analysed beat grid. When present it
   * replaces the live onset detector, which lags and fires on bass notes.
   */
  beat?: BeatPosition | null;
  isPlaying: boolean;
  tint: Rgb;
  /** The track's second colour; fills, the top of the ring, the caustics. */
  tint2: Rgb;
}

/**
 * Keep the motion in phase with the reactor without restarting a sweep on
 * every kick. The four taps follow the same hit progressively later, so the
 * previous hit can still reach the outer glass while the next one begins.
 */
/**
 * Rewrites the frame's onset fields from the beat grid, so every model that
 * already follows `pulseAge` and `pulse` moves on the song's real beats, at
 * the moment they are heard. Passages without a pulse report no onsets.
 */
class GridSignal {
  private readonly signal: EffectSignal = {
    bass: 0, mid: 0, treble: 0, level: 0, pulse: 0, swell: 0, pulseAge: 8,
  };
  private readonly frame = {} as EffectFrame;

  apply(input: EffectFrame): EffectFrame {
    const beat = input.beat;
    if (!beat || beat.index < 0 || !input.isPlaying) return input;
    const signal = Object.assign(this.signal, input.signal);
    // Ambient, not a light show: the eye follows the bar. One soft cue on each
    // downbeat, a gentle swell rather than a hit.
    const age = (beat.bar + beat.phase) * beat.period;
    const pulsed = beat.steady > .3;
    signal.pulseAge = pulsed ? age : 8;
    signal.pulse = pulsed ? (.18 + .22 * beat.strength) * Math.exp(-age / .45) : 0;
    Object.assign(this.frame, input);
    this.frame.signal = signal;
    return this.frame;
  }
}

/** Seconds in one bar of the analysed grid, or 0 when there is no grid. */
function barSeconds(input: EffectFrame): number {
  const beat = input.beat;
  return beat && beat.index >= 0 && input.isPlaying ? 4 * beat.period : 0;
}

class MusicalMotion {
  phase = 0;
  bass = 0;
  energy = 0;
  readonly taps = [0, 0, 0, 0];
  /** Scales how far the phase travels; the stage slows right down in a break. */
  pace = 1;

  advance({ signal, dt, isPlaying }: EffectFrame): void {
    const bass = isPlaying ? signal.bass : 0;
    const energy = isPlaying ? .5 * signal.swell + .3 * signal.mid + .2 * signal.level : 0;
    this.bass = approach(this.bass, bass, dt, .12);
    this.energy = approach(this.energy, energy, dt, .28);

    // Give the attack its own short window. Sustained bass moves the scene
    // but doesn't keep the highlights pinned at full brightness.
    const age = signal.pulseAge;
    const hit = isPlaying ? signal.pulse * Math.exp(-Math.max(0, age - .085) / .105) : 0;
    // Substep slower displays so the delay through the chain stays consistent.
    const steps = Math.max(1, Math.ceil(dt * 120 - 1e-6));
    const step = dt / steps;
    const taps = this.taps;
    for (let i = 0; i < steps; i++) {
      for (let k = taps.length - 1; k > 0; k--) {
        taps[k] = approach(taps[k], taps[k - 1], step, .085);
      }
      taps[0] = approach(taps[0], hit, step, hit > taps[0] ? .061 : .145);
      // Integrate speed. Multiplying total elapsed time by energy would jump
      // the beams and facets as soon as the volume changed.
      if (isPlaying) this.phase += this.pace * step * (.06 + 1.15 * this.energy + .36 * this.bass + .88 * taps[0]);
    }
  }
}

// ---------------------------------------------------------------------------------
// Escenario
// ---------------------------------------------------------------------------------

/**
 * Follow spectral changes even when the overall level stays constant.
 * Compare each log bin with its own recent floor before pooling it with
 * neighbours. A note replacing another inside one octave still registers.
 */
class StageSpectrum {
  private readonly baseline = new Float32Array(SPECTRUM_BANDS);
  // Track the typical activity per register. Busy mixes can otherwise
  // keep the response near its maximum even between strong attacks.
  private readonly activity = new Float32Array(4);
  private primed = false;
  readonly accents = [0, 0, 0, 0];
  readonly flow = [0, 0];

  resetHistory(): void {
    this.primed = false;
    this.accents.fill(0);
  }

  advance({ bands, isPlaying, dt }: EffectFrame): void {
    const n = Math.min(this.baseline.length, bands.length);
    for (let zone = 0; zone < 4; zone++) {
      // With 64 bins these boundaries are about 45, 195, 850, 3700 and 16000 Hz.
      const start = Math.floor(n * zone / 4);
      const end = Math.floor(n * (zone + 1) / 4);
      let rise = 0;
      for (let i = start; i < end && isPlaying; i++) {
        const level = clamp01(bands[i]);
        const floor = this.primed ? this.baseline[i] : level;
        const above = Math.max(0, level - floor - .012);
        rise += above * above;
        this.baseline[i] = approach(floor, level, dt, level > floor ? .49 : .23);
      }
      const rms = Math.sqrt(rise / Math.max(1, end - start));
      const strength = 1 - Math.exp(-7 * rms);
      const typical = this.primed ? this.activity[zone] : 0;
      this.activity[zone] = approach(typical, strength, dt, .72);
      const lift = Math.max(0, strength - .92 * typical);
      const target = clamp01(.13 * strength + 1.48 * lift);
      const last = this.accents[zone];
      // Bound the rate in both directions even on a full-scale drum hit.
      const eased = approach(last, target, dt, target > last ? .115 : .204);
      this.accents[zone] = last + Math.max(-2.55 * dt, Math.min(3.5 * dt, eased - last));
    }
    this.primed = isPlaying && n > 0;
    if (!isPlaying) return;
    // Integrate velocity so each phrase leaves the light in a new position.
    const [low, body, voice, air] = this.accents;
    this.flow[0] += dt * (.58 * low + .39 * voice - .32 * air);
    this.flow[1] += dt * (.47 * body + .58 * air - .29 * low);
  }
}

/**
 * Where the song is: calm passages close the stage down to the key light,
 * driving ones open it. Compares the recent level with the song's own average
 * and counts how often the drums land, so a quiet master still gets a drop.
 * Also keeps a tempo estimate the phrasing can count bars with.
 */
class StageSection {
  /** 0 a pad or a break, 1 the fullest part of the song. */
  open = .3;
  /** Seconds per beat, 0 until a steady pulse has been heard. */
  period = 0;
  /** True on the frame an onset lands. */
  onset = false;
  private confidence = 0;
  private rate = 0;
  private short = 0;
  private long = 0;
  private heard = 0;
  private lastAge = 8;
  private sinceOnset = 8;

  reset(): void {
    this.heard = 0;
    this.confidence = 0;
    this.period = 0;
  }

  advance(input: EffectFrame): void {
    const { signal, dt, isPlaying } = input;
    this.onset = false;
    if (!isPlaying) return;
    // The reactor restarts pulseAge on every onset it reports.
    if (signal.pulseAge < this.lastAge - 1e-4 && signal.pulseAge < .1) this.onset = true;
    this.lastAge = signal.pulseAge;
    this.sinceOnset += dt;
    if (this.onset) {
      this.tempo(this.sinceOnset);
      this.sinceOnset = 0;
      this.rate += 1;
    }
    if (this.sinceOnset > 3) this.confidence = approach(this.confidence, 0, dt, 2);
    this.rate *= Math.exp(-dt / 2);

    const level = .6 * signal.level + .4 * signal.swell;
    this.short = approach(this.short, level, dt, 1.2);
    // The first seconds of a track set its reference rather than lag behind it.
    this.heard += dt;
    this.long = this.heard < 2 ? this.short : approach(this.long, level, dt, 16);
    const relative = this.short / Math.max(.05, this.long);
    // Leaves headroom above a steady verse groove (~100 bpm) for a denser drop.
    const density = clamp01((this.rate - .8) / 4);
    const beat = input.beat;
    // A grid knows the song's sections outright; the live estimate is the fallback.
    const target = beat && beat.index >= 0
      ? clamp01(.04 + 1.05 * beat.lift)
      : clamp01(.1 + .62 * density + 1.1 * (relative - .9));
    this.open = approach(this.open, target, dt, target > this.open ? .9 : 1.6);
  }

  get beat(): number {
    return this.confidence > .5 ? this.period : 0;
  }

  private tempo(gap: number): void {
    if (gap < .2 || gap > 2.4) return;
    // Fold to 75..150 bpm so a half-time bar or a double hat still agrees.
    let beat = gap;
    while (beat < .4) beat *= 2;
    while (beat > .8) beat /= 2;
    if (this.period > 0 && Math.abs(beat - this.period) < .12 * this.period) {
      this.period += .25 * (beat - this.period);
      this.confidence = Math.min(1, this.confidence + .2);
    } else {
      this.confidence -= .25;
      if (this.confidence <= 0) {
        this.period = beat;
        this.confidence = 0;
      }
    }
  }
}

// Collect peaks across a short passage. The renderer sees one sustained
// gesture even when the drummer plays a run of closely spaced notes.
// Each gesture lands on a beat; the register that led the last passage
// decides where the light goes next.
class StagePhrasing {
  readonly light = [0, 0, 0, 0];
  readonly position = [0, 0];
  readonly optics = [0, 0]; // tilt in radians, dispersion
  private readonly peaks = [0, 0, 0, 0];
  private readonly chord = [0, 0, 0, 0];
  /** What each register contributed while the light travelled. */
  private readonly lead = [0, 0, 0, 0];
  private seed: number;
  private age = 2;
  private duration = 1;
  private collect = 0;
  private travel = 1;
  private seconds = 1;
  private hold = 0;
  private angle: number;
  private arc = 0;
  private depth = 0;
  private tilt = 0;
  private turn = 0;
  private lastPath = -1;
  private centroid = 1.5;

  constructor(offset: number) {
    this.seed = Math.floor(offset * 1000003) >>> 0;
    this.angle = offset - 1.15;
    this.position[0] = Math.cos(this.angle);
    this.position[1] = Math.sin(this.angle);
  }

  // Only breaks ties between registers. Never sample randomness per frame.
  private draw(): number {
    this.seed = (Math.imul(this.seed, 1664525) + 1013904223) >>> 0;
    return this.seed / 4294967296;
  }

  reset(): void {
    this.peaks.fill(0);
    this.lead.fill(0);
    this.collect = 0;
    this.age = this.duration;
  }

  advance(input: EffectFrame, accents: number[], motion: MusicalMotion, section: StageSection): void {
    const { dt, isPlaying } = input;
    this.age += dt;
    if (!isPlaying && this.collect > 0) this.reset();
    const beat = section.beat;
    if (isPlaying && this.age >= this.duration * .68) {
      for (let i = 0; i < 4; i++) this.peaks[i] = Math.max(this.peaks[i], accents[i]);
      this.peaks[0] = Math.max(this.peaks[0], motion.taps[0]);
      if (Math.max(...this.peaks) > .16) this.collect += dt;
      // Swell on a hit. A pad with no drums still breathes, a little later.
      const cue = section.onset || this.age >= this.duration * 1.25;
      if (this.collect >= .14 && this.age >= this.duration * .87 && cue) {
        for (let i = 0; i < 4; i++) this.chord[i] = clamp01(1.32 * this.peaks[i]);
        this.collect = 0;
        this.peaks.fill(0);
        this.age = 0;
        this.duration = beat > 0
          ? Math.min(4.6, Math.max(1.4, (section.open > .5 ? 4 : 8) * beat))
          : 1.45 + .86 * this.draw() - .25 * motion.energy;
      }
    }
    const life = this.age / this.duration;
    for (let i = 0; i < 4; i++) {
      // Low light blooms first, the upper registers catch up along the rim.
      const p = clamp01((life - .035 * i) / .88);
      const wave = Math.sin(Math.PI * Math.pow(p, .76));
      const target = isPlaying ? this.chord[i] * wave * wave : 0;
      this.light[i] = approach(this.light[i], target, dt, .10);
    }
    if (!isPlaying) return;
    for (let i = 0; i < 4; i++) this.lead[i] += dt * (accents[i] + this.light[i] + (i === 0 ? motion.taps[0] : 0));
    if (this.travel >= 1) {
      // Rest at the end of a gesture until the music gives the next cue.
      this.hold += dt;
      if (!section.onset && this.hold < (beat > 0 ? 1.05 * beat : .5)) {
        this.settle();
        return;
      }
      this.choose(section, beat);
    }
    this.travel = Math.min(1, this.travel + dt / this.seconds);
    this.settle();
  }

  private settle(): void {
    const u = this.travel;
    const f = u*u*(3 - 2*u);
    const bow = Math.sin(Math.PI * u) ** 2;
    const radius = 1 + this.depth * bow;
    const angle = this.angle + this.arc * f;
    this.position[0] = Math.cos(angle) * radius;
    this.position[1] = Math.sin(angle) * radius;
    this.optics[0] = this.tilt + this.turn * f;
    this.optics[1] = this.depth > 0 ? bow : 0;
  }

  /**
   * Bass pulls the light down toward the floor, the mids cut across the
   * sleeve, the voice climbs over the crest and the air throws it outward.
   * A brightening passage turns it clockwise, a darkening one back.
   */
  private choose(section: StageSection, beat: number): void {
    this.angle += this.arc;
    this.tilt += this.turn;
    this.travel = 0;
    this.hold = 0;
    const lead = this.lead;
    const total = lead[0] + lead[1] + lead[2] + lead[3];
    const centroid = total > 1e-3 ? (lead[1] + 2 * lead[2] + 3 * lead[3]) / total : this.centroid;
    const rising = centroid - this.centroid;
    this.centroid = centroid;
    const order = [0, 1, 2, 3]
      .map(i => ({ i, weight: lead[i] / Math.max(total, 1e-3) + .04 * this.draw() }))
      .sort((a, b) => b.weight - a.weight);
    const pathOf = (register: number) => register === 1 ? 1 : register === 3 ? 2 : 0;
    // Never the same gesture twice in a row.
    let register = order[0].i;
    if (pathOf(register) === this.lastPath) register = order.find(o => pathOf(o.i) !== this.lastPath)!.i;
    const path = pathOf(register);
    this.lastPath = path;
    lead.fill(0);

    const open = section.open;
    const home = register === 0 ? Math.PI / 2 : register === 2 ? -Math.PI / 2 : register === 3 ? -Math.PI / 4 : 0;
    let delta = home - this.angle;
    delta = Math.atan2(Math.sin(delta), Math.cos(delta));
    let direction = Math.sign(delta) || 1;
    if (Math.abs(delta) < .6 || path === 1) direction = rising >= 0 ? 1 : -1;
    const reach = path === 1
      ? 2.25 + .84 * open
      : Math.min(2.6, Math.max(.8, Math.abs(delta) + .35 * open));
    this.arc = direction * reach;
    this.depth = path === 1 ? -.63 - .29 * open : path === 2 ? .35 + .48 * open : 0;
    this.turn = (path === 2 ? .45 : -.35) * direction * (.6 + .6 * open) - .5 * this.tilt;
    // Two bars in a drive, four in a calm passage; without a pulse, unhurried.
    this.seconds = beat > 0
      ? (open > .6 ? 8 : 16) * beat
      : (3.6 + 2.9 * this.draw()) * (1.35 - .5 * open);
  }
}

/**
 * A single optical path for both glass surfaces. The background advances
 * it and the sleeve samples it, even when WebKit skips a frame on one canvas.
 */
export class GlassLight {
  // Radial impulse, delayed outer rim, steering and spectral spread.
  readonly gesture = [0, 0, 0, 0];
  private elapsed = 8;
  private period = .5;
  private aim = 0;
  private impulse = 0;
  private armed = true;
  private readonly spectrum = new StageSpectrum();
  private readonly section = new StageSection();
  private readonly phrase: StagePhrasing;
  readonly wave = [0, 0, 0, 0];
  readonly optics = [0, 0, 0, 0];
  /**
   * The crystal's rotation in radians, and how many facets the cuts have
   * travelled outward. Both step on the beat and stay where they land, so
   * the pulse reads as the glass turning rather than as a flash.
   */
  readonly turn = [0, 0];
  private turnTarget = 0;
  private stepTarget = 0;
  private turnSide = 1;
  private cues = 0;
  private turnFrom = 0;
  private stepFrom = 0;
  private tween = 1;
  private glide = 1;
  private idle = 0;

  constructor(offset = 0) {
    this.phrase = new StagePhrasing(offset);
  }

  reset(): void {
    // Keep the crystal's orientation across tracks; only the history restarts.
    this.cues = 0;
    this.spectrum.resetHistory();
    this.section.reset();
    this.phrase.reset();
    this.elapsed = 8;
    this.aim = this.impulse = 0;
    this.armed = true;
    this.gesture.fill(0);
  }

  private steer(input: EffectFrame): void {
    const { dt, signal, isPlaying } = input;
    const bar = barSeconds(input);
    const [low, body, vocal, air] = this.spectrum.accents;
    const lift = Math.max(low, body, vocal, air);
    if (lift < .25) this.armed = true;
    this.elapsed += dt;
    const beat = this.section.beat || .48;
    // Prefer real onsets. A swell can also move the lens during a drum break.
    const swell = this.armed && lift > .52 && this.elapsed > 1.3 * beat;
    // A turn per bar, or every two in a light passage; the live fallback counts beats.
    const interval = bar > 0 ? bar * (this.section.open < .45 ? 2 : 1) : 4 * beat;
    if (isPlaying && (this.section.onset || swell) && this.elapsed >= .76 * interval) {
      this.armed = false;
      this.elapsed = 0;
      this.period = Math.max(.36, Math.min(.78, beat));
      this.glide = .92 * interval;
      // The facets breathe a little on the downbeat; they never jump.
      this.impulse = .4 * clamp01(.32 + .37 * signal.pulse + .32 * signal.bass + .35 * low + .18 * lift);
      // Follow the leading register. Balanced hits swing across the slow optical path.
      const balance = vocal + air - low - body;
      const side = Math.abs(balance) > .3 ? Math.sign(balance)
        : this.aim > 0 ? -1 : 1;
      this.aim = side * (.2 + .2 * this.section.open + .12 * lift);
      this.ratchet(beat, lift, balance);
    }
    // The lean holds until the next beat moves it; it only rests when paused.
    if (!isPlaying) this.aim = 0;
    this.idle += dt;
    if (isPlaying && this.idle > 2.4) {
      // No pulse: the crystal keeps turning, slowly and evenly.
      this.turnTarget += dt * .05 * this.turnSide;
      this.bounce();
      this.stepTarget += dt * .3;
    }
    if (this.idle > 2.4) {
      this.turn[0] = approach(this.turn[0], this.turnTarget, dt, .6);
      this.turn[1] = approach(this.turn[1], this.stepTarget, dt, .6);
    } else {
      // Glide from where the last downbeat left the lens to the new notch.
      this.tween = Math.min(1, this.tween + dt / Math.max(.3, this.glide));
      const e = this.tween * this.tween * (3 - 2 * this.tween);
      this.turn[0] = this.turnFrom + (this.turnTarget - this.turnFrom) * e;
      this.turn[1] = this.stepFrom + (this.stepTarget - this.stepFrom) * e;
    }
    const g = this.gesture;
    const age = this.elapsed / this.period;
    const kick = isPlaying ? this.impulse * Math.exp(-3.8 * age) : 0;
    g[0] = approach(g[0], kick, dt, .066);
    g[1] = approach(g[1], g[0], dt, .105);
    g[2] = approach(g[2], this.aim, dt, this.aim ? .35 * this.glide : .45);
    g[3] = approach(g[3], isPlaying ? .65 * air + .35 * vocal : 0, dt, .13);
  }

  /**
   * One notch per beat: the cuts move a facet outward and the lens turns.
   * A driving passage turns further; the bar's first beat takes a larger
   * notch, and the direction follows whichever half of the spectrum leads.
   */
  private ratchet(beat: number, lift: number, balance: number): void {
    const open = this.section.open;
    this.idle = 0;
    this.cues++;
    this.turnFrom = this.turn[0];
    this.stepFrom = this.turn[1];
    this.tween = 0;
    if (Math.abs(balance) > .35 && Math.sign(balance) !== this.turnSide) this.turnSide = Math.sign(balance);
    // Every fourth bar opens a phrase and turns a little further.
    const phrase = this.cues % 4 === 1;
    this.turnTarget += this.turnSide * (.08 + .1 * open + .05 * lift) * (phrase ? 1.4 : 1);
    this.bounce();
    this.stepTarget += 1;
    void beat;
  }

  /** The bands swing around the path they were designed on and never sweep the lyrics. */
  private bounce(): void {
    const limit = .4;
    if (Math.abs(this.turnTarget) <= limit) return;
    this.turnTarget = Math.sign(this.turnTarget) * (2 * limit - Math.abs(this.turnTarget));
    this.turnSide = -Math.sign(this.turnTarget) || 1;
  }

  advance(input: EffectFrame, motion: MusicalMotion): void {
    this.spectrum.advance(input);
    this.section.advance(input);
    this.phrase.advance(input, this.spectrum.accents, motion, this.section);
    this.steer(input);
    const [bass, mids, voice, treble] = this.phrase.light;
    // A floor keeps the cuts lit between gestures; the music moves them, not blinks them.
    const peak = Math.max(bass, .88*mids, .92*voice, treble);
    const intensity = input.isPlaying ? Math.min(1, .22 + .2 * this.section.open + .7 * peak) : 0;
    // A sustained crest travels out through the cuts, followed by the spill.
    const steps = Math.max(1, Math.ceil(input.dt*120 - 1e-6));
    for (let i = 0; i < steps; i++) {
      for (let k = 3; k >= 0; k--) {
        const target = k ? this.wave[k-1] : intensity;
        this.wave[k] = approach(this.wave[k], target, input.dt/steps, k ? .145 : .085);
      }
    }
    this.optics[0] = this.phrase.optics[0];
    this.optics[1] = this.phrase.optics[1];
    this.optics[2] = this.section.open;
    this.optics[3] = treble;
  }

  get position(): number[] { return this.phrase.position; }
}

/** Where the four moving heads hang, as viewport fractions above the top edge. */
export const STAGE_BEAM_SOURCES = [.07, .31, .69, .93];

type BeamPattern = 'unison' | 'canon' | 'fan';

/**
 * Moving heads that carry the rhythm. Every move starts on a beat and lands
 * before the next, so the pulse reads as motion across the room instead of
 * light switching on and off. The register leading each bar picks the
 * figure: bass swings the rig together, the voice and mids pass a move from
 * head to head, the air opens and closes a fan around the record.
 * Without a pulse the heads drift slowly and stay lit.
 */
class StageChoreography {
  /** Per head: aim x, aim y (viewport fractions), cone width, intensity. */
  readonly beams = [0, 1, 2, 3].map(() => [0, 0, .06, 0]);
  private readonly from = [0, 1, 2, 3].map(() => [0, 0]);
  private readonly to = [0, 1, 2, 3].map(() => [0, 0]);
  private readonly progress = [1, 1, 1, 1];
  private readonly span = [1, 1, 1, 1];
  private readonly lead = [0, 0, 0, 0];
  private pattern: BeamPattern = 'unison';
  private seed: number;
  private count = 0;
  private sinceMove = 0;
  private swing = 1;
  private fanOpen = false;
  private drifting = false;

  constructor(offset: number) {
    this.seed = (Math.floor(offset * 7919) + 17) >>> 0;
    for (let i = 0; i < 4; i++) {
      const x = STAGE_BEAM_SOURCES[i] + (i < 2 ? .12 : -.12);
      this.from[i] = [x, .78];
      this.to[i] = [x, .78];
      this.beams[i][0] = x;
      this.beams[i][1] = .78;
    }
  }

  private draw(): number {
    this.seed = (Math.imul(this.seed, 1664525) + 1013904223) >>> 0;
    return this.seed / 4294967296;
  }

  advance(input: EffectFrame, accents: number[], section: StageSection, motion: MusicalMotion): void {
    const { dt, isPlaying } = input;
    const open = section.open;
    for (let i = 0; i < 4; i++) {
      // Heads never black out: a break holds them dim, a drop brings them up.
      const target = isPlaying ? .32 + .5 * open + .04 * motion.taps[1] : .22;
      this.beams[i][3] = approach(this.beams[i][3], target, dt, target > this.beams[i][3] ? .25 : .9);
      this.beams[i][2] = approach(this.beams[i][2], this.pattern === 'fan' && !this.fanOpen ? .035 : .05 + .025 * (1 - open), dt, .4);
    }
    if (!isPlaying) return;
    for (let i = 0; i < 4; i++) this.lead[i] += dt * accents[i];
    this.lead[0] += dt * motion.taps[0];
    this.sinceMove += dt;

    const beat = section.beat;
    const bar = barSeconds(input);
    // One move per bar in a full passage, one every two in a light one. Each
    // move fills its interval, so the rig flows and only turns on the downbeat.
    const every = bar > 0 ? (open > .55 ? 1 : 2) * bar : beat > 0 ? (open > .55 ? 4 : 8) * beat : 2.4;
    const cue = section.onset && this.sinceMove >= .8 * every;
    if (cue) {
      this.drifting = false;
      this.step(input, .95 * every, open);
    } else if (this.sinceMove > Math.max(4, 2.2 * every)) {
      // No pulse to follow: a slow sweep keeps the room alive.
      this.drifting = true;
      this.wander(beat);
    }

    for (let i = 0; i < 4; i++) {
      this.progress[i] = Math.min(1, this.progress[i] + dt / this.span[i]);
      const u = this.progress[i];
      // Ease in and out: no snaps, the turn at the downbeat is the accent.
      const e = u * u * (3 - 2 * u);
      this.beams[i][0] = this.from[i][0] + (this.to[i][0] - this.from[i][0]) * e;
      this.beams[i][1] = this.from[i][1] + (this.to[i][1] - this.from[i][1]) * e;
    }
  }

  private retarget(i: number, x: number, y: number, seconds: number): void {
    this.from[i] = [this.beams[i][0], this.beams[i][1]];
    const aimX = Math.max(-.15, Math.min(1.15, x));
    // The lyrics own the right column: a head aimed there lands on the floor below them.
    const overLyrics = aimX > .46 && aimX < .94;
    const aimY = Math.max(overLyrics ? .84 : .3, Math.min(1.08, y));
    this.to[i] = [aimX, aimY];
    this.progress[i] = 0;
    this.span[i] = seconds;
  }

  private step(input: EffectFrame, seconds: number, open: number): void {
    this.sinceMove = 0;
    // Each bar, the register that led the last one chooses the figure.
    if (this.count % 2 === 0) {
      const lead = this.lead;
      const total = lead[0] + lead[1] + lead[2] + lead[3];
      const order = [0, 1, 2, 3]
        .map(i => ({ i, weight: lead[i] / Math.max(total, 1e-3) + .05 * this.draw() }))
        .sort((a, b) => b.weight - a.weight);
      const next: BeamPattern = order[0].i === 0 ? 'unison' : order[0].i === 3 ? 'fan' : 'canon';
      // A figure rarely survives more than a few bars; the rig keeps reinventing itself.
      this.pattern = next !== this.pattern || this.draw() < .6 ? next
        : (['unison', 'canon', 'fan'] as const).filter(p => p !== next)[Math.floor(2 * this.draw())];
      lead.fill(0);
    }
    this.count++;
    const height = .55 + .4 * this.draw();
    const { disc, width } = input;
    const discX = disc.x / Math.max(1, width);
    const discY = disc.y / Math.max(1, input.height);
    if (this.pattern === 'unison') {
      // The whole rig swings like a pendulum; the spread breathes with the level.
      this.swing *= -1;
      const centre = .5 + this.swing * (.1 + .14 * this.draw());
      const spread = .1 + .12 * open + .05 * this.draw();
      for (let i = 0; i < 4; i++) this.retarget(i, centre + (i - 1.5) * spread, height + .05 * Math.abs(i - 1.5), seconds);
    } else if (this.pattern === 'canon') {
      // A pair moves each bar while the other holds: a phrase passed along the rig.
      for (const i of this.count % 2 ? [1, 2] : [0, 3]) {
        const side = i < 2 ? -1 : 1;
        const x = STAGE_BEAM_SOURCES[i] - side * (.05 + .35 * this.draw());
        this.retarget(i, x, .5 + .5 * this.draw(), seconds);
      }
    } else {
      // Open wide, then close onto the record.
      this.fanOpen = !this.fanOpen;
      for (let i = 0; i < 4; i++) {
        const x = this.fanOpen ? STAGE_BEAM_SOURCES[i] + (i - 1.5) * .12 : discX + (i - 1.5) * .025;
        const y = this.fanOpen ? .9 + .12 * this.draw() : discY + .02;
        this.retarget(i, x, y, seconds);
      }
    }
  }

  private wander(beat: number): void {
    this.sinceMove = 0;
    const seconds = 3.2 + 1.6 * this.draw() + 2 * beat;
    for (let i = 0; i < 4; i++) {
      const x = STAGE_BEAM_SOURCES[i] + (this.draw() - .5) * .55;
      this.retarget(i, x, .55 + .45 * this.draw(), seconds * (.85 + .3 * this.draw()));
    }
  }
}

/**
 * The rig keeps its shape around the disc. `full` is Android's composition (key
 * straight above, fills from the upper corners, a reflective floor);
 * `compact` pushes the fixtures above a 150px bar and drops the reflection,
 * which would cross the track's title.
 */
export class StageLightsModel {
  private readonly motion = new MusicalMotion();
  private readonly spectrum = new StageSpectrum();
  private readonly section = new StageSection();
  private readonly rays = new Float32Array(6);

  constructor(
    private readonly compact: boolean,
    private readonly effect: 'escenario' | 'waveform' | 'refraccion' = 'escenario',
    startOffset = 0,
    readonly glassLight = effect === 'refraccion' ? new GlassLight(startOffset) : undefined,
  ) {
    this.spectrum.flow[0] = startOffset;
    this.phrase = new StagePhrasing(startOffset);
    this.choreo = new StageChoreography(startOffset);
  }

  readonly phrase: StagePhrasing;
  private readonly choreo: StageChoreography;

  resetSpectrum(): void {
    // Keep the current illumination angle across track changes.
    this.spectrum.resetHistory();
    this.phrase.reset();
    this.section.reset();
    this.glassLight?.reset();
  }

  private readonly grid = new GridSignal();

  frame(frameInput: EffectFrame): UniformMap {
    const input = this.grid.apply(frameInput);
    const { disc, bands, dt } = input;
    this.section.advance(input);
    this.motion.pace = !this.compact && this.effect === 'escenario' ? .45 + 1.0 * this.section.open : 1;
    this.motion.advance(input);
    this.glassLight?.advance(input, this.motion);
    if (!this.compact && this.effect === 'escenario') {
      this.spectrum.advance(input);
      this.phrase.advance(input, this.spectrum.accents, this.motion, this.section);
      this.choreo.advance(input, this.spectrum.accents, this.section, this.motion);
    }
    // Each fixture lobe follows its own slice of the mids, so a chord fans the light open.
    const lo = bands.length * 0.2;
    const span = bands.length * 0.52;
    for (let i = 0; i < 6; i += 1) {
      const raw = bandAverage(bands, lo + (span * i) / 6, lo + (span * (i + 1)) / 6);
      // The analyser reports decibels, which sit high and move little; open them up.
      const target = input.isPlaying ? Math.pow(clamp01((raw - 0.34) / 0.5), 1.4) : 0;
      this.rays[i] = approach(this.rays[i], target, dt, target > this.rays[i] ? 0.11 : 0.48);
    }

    const r = disc.r;
    const fixtures = this.compact
      ? { key: [0, -2.9], left: [-2.6, -2.7], right: [2.6, -2.7] }
      : { key: [0, -2.5], left: [-2.35, -2.85], right: [2.1, -2.55] };
    const at = (offset: number[]) => [disc.x + offset[0] * r, disc.y + offset[1] * r];

    return {
      uRes: [input.width, input.height],
      uTime: this.motion.phase,
      ...(this.glassLight && {
        uGlassPoint: this.glassLight.position,
        uGlassOptics: this.glassLight.optics,
        uGlassWave: this.glassLight.wave,
        uGlassGesture: this.glassLight.gesture,
        uGlassTurn: this.glassLight.turn,
      }),
      uScene: this.effect === 'waveform' ? 1 : this.effect === 'refraccion' ? 2 : 0,
      uDisc: [disc.x, disc.y],
      uDiscR: r,
      uUnit: input.unit,
      uBass: this.motion.bass,
      uLevel: this.motion.energy,
      uPulse: this.motion.taps[0],
      uReflection: this.motion.taps[2],
      uAccents: this.spectrum.accents,
      uFlow: this.spectrum.flow,
      uSweep: this.phrase.position,
      uOptics: this.phrase.optics,
      uPhrase: this.phrase.light,
      uOpen: this.section.open,
      uBeamSources: STAGE_BEAM_SOURCES,
      uBeam0: this.choreo.beams[0],
      uBeam1: this.choreo.beams[1],
      uBeam2: this.choreo.beams[2],
      uBeam3: this.choreo.beams[3],
      uRaysLow: [this.rays[0], this.rays[1], this.rays[2]],
      uRaysHigh: [this.rays[3], this.rays[4], this.rays[5]],
      uKey: at(fixtures.key),
      uFillLeft: at(fixtures.left),
      uFillRight: at(fixtures.right),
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

const CONTOUR_KERNEL = [0.1, 0.24, 0.32, 0.24, 0.1];

/** How far past the disc each mode draws, as CSS pixels and as a share of its diameter. */
export function discFxMargin(mode: DiscFxMode, compact: boolean): { px: number; ratio: number } {
  if (mode === 'ring') return { px: compact ? 24 : 48, ratio: 0 };
  if (mode === 'glass') return { px: 0, ratio: compact ? 0.42 : 0.35 };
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
  private readonly motion = new MusicalMotion();
  private ringLight = 0.62;

  private readonly glassLight?: GlassLight;
  constructor(private readonly mode: DiscFxMode, private readonly compact: boolean,
              private readonly sharedLight?: GlassLight) {
    if (mode === 'glass') this.glassLight = sharedLight ?? new GlassLight();
    // A small disc carries fewer, shorter bars so the ring stays a ring of filaments.
    this.half = compact ? 32 : DISC_FX_MAX_BARS;
    this.levels = new Float32Array(this.half);
    this.raw = new Float32Array(this.half);
  }

  private readonly grid = new GridSignal();

  frame(frameInput: EffectFrame): UniformMap {
    const input = this.grid.apply(frameInput);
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
      this.levels[i] = approach(this.levels[i], target, dt, target > this.levels[i] ? 0.045 : 0.24);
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
    this.ringLight = approach(this.ringLight, input.isPlaying ? 1 : 0.62, dt, 0.2);
    uniforms.uBreath = this.ringLight;
  }

  private glass(input: EffectFrame, uniforms: UniformMap): void {
    this.motion.advance(input);
    uniforms.uTime = this.motion.phase;
    uniforms.uBass = this.motion.bass;
    const glass = this.glassLight!;
    if (!this.sharedLight) glass.advance(input, this.motion);
    uniforms.uGlassPoint = glass.position;
    uniforms.uGlassOptics = glass.optics;
    uniforms.uGlassWave = glass.wave;
    uniforms.uGlassGesture = glass.gesture;
    uniforms.uGlassTurn = glass.turn;
    uniforms.uRipple = this.motion.taps;
    if (!input.isPlaying) uniforms.uBeat = [0, 0, 8];
  }
}
