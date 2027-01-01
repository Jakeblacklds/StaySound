/**
 * The beat of a whole track, read once from the decoded file.
 *
 * Effects used to react to the live analyser: a muted mirror of the playing
 * element, re-synced every 200 ms, whose bass rises stood in for drum hits.
 * On real mixes that fired on bass notes, missed kicks under a busy low end
 * and ran up to a sixth of a second off what was heard, so the motion never
 * locked to the song. Here the beat is a grid instead: tempo, every beat's
 * time, where each bar starts, how strong each beat is, whether the passage
 * has a pulse at all, and how big each stretch of the song is. Effects read it
 * against the playback clock, so a move can land exactly on a beat.
 *
 * Pure and DOM-free: the same code runs in the app and in the offline tools.
 */

export interface TrackRhythm {
  /** Most likely tempo, in beats per minute. */
  tempo: number;
  /** Beat times in seconds, ascending. */
  beats: Float32Array;
  /** Position of each beat in its bar, 0 = downbeat (4/4 assumed). */
  bar: Uint8Array;
  /** How hard each beat lands, 0..1 within this song. */
  strength: Float32Array;
  /** Whether the music around each beat has a pulse, 0 (pad, rubato) .. 1 (drums). */
  steady: Float32Array;
  /** Section size around each beat, 0 (quietest stretch) .. 1 (fullest), smoothed over two bars. */
  lift: Float32Array;
  /** Low, mid and high share of each beat's attack, three per beat, summing to 1. */
  register: Float32Array;
}

const FRAME = 1024;
const BANDS = 36;
const MIN_BPM = 62;
const MAX_BPM = 196;

function clamp(value: number, min = 0, max = 1): number {
  return Math.max(min, Math.min(max, value));
}

/** In-place radix-2 FFT. `re` and `im` share one length, a power of two. */
function fft(re: Float32Array, im: Float32Array): void {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) {
      [re[i], re[j]] = [re[j], re[i]];
      [im[i], im[j]] = [im[j], im[i]];
    }
  }
  for (let size = 2; size <= n; size <<= 1) {
    const step = -2 * Math.PI / size;
    const half = size >> 1;
    for (let start = 0; start < n; start += size) {
      for (let k = 0; k < half; k++) {
        const c = Math.cos(step * k);
        const s = Math.sin(step * k);
        const a = start + k;
        const b = a + half;
        const tr = re[b] * c - im[b] * s;
        const ti = re[b] * s + im[b] * c;
        re[b] = re[a] - tr;
        im[b] = im[a] - ti;
        re[a] += tr;
        im[a] += ti;
      }
    }
  }
}

function percentile(values: ArrayLike<number>, fraction: number): number {
  const sorted = Float32Array.from(values).sort();
  if (!sorted.length) return 0;
  return sorted[Math.round((sorted.length - 1) * clamp(fraction))];
}

/** Removes the slow trend (a moving average) and keeps what rises above it. */
function detrend(values: Float32Array, radius: number): Float32Array {
  const out = new Float32Array(values.length);
  let sum = 0;
  let lo = 0;
  let hi = -1;
  for (let i = 0; i < values.length; i++) {
    while (hi < Math.min(values.length - 1, i + radius)) sum += values[++hi];
    while (lo < i - radius) sum -= values[lo++];
    out[i] = Math.max(0, values[i] - sum / (hi - lo + 1));
  }
  return out;
}

interface Onsets {
  fps: number;
  /** Spectral flux across the band, detrended. */
  full: Float32Array;
  low: Float32Array;
  mid: Float32Array;
  high: Float32Array;
  /** Loudness per frame, dB. */
  loud: Float32Array;
}

/**
 * Log-band spectral flux. `yieldEvery` lets a caller hand control back to the
 * page between slices of a long song.
 */
async function onsetCurves(samples: Float32Array, rate: number, yieldEvery?: () => Promise<void>): Promise<Onsets> {
  const hop = Math.max(64, Math.round(rate / 62.5));
  const frames = Math.max(1, Math.floor((samples.length - FRAME) / hop) + 1);
  const window = new Float32Array(FRAME);
  for (let i = 0; i < FRAME; i++) window[i] = .5 - .5 * Math.cos(2 * Math.PI * i / (FRAME - 1));
  // Log-spaced bands from 40 Hz to 7 kHz (or Nyquist).
  const top = Math.min(7000, rate / 2 - 1);
  const edges: number[] = [];
  for (let b = 0; b <= BANDS; b++) {
    edges.push(Math.max(1, Math.round(40 * Math.pow(top / 40, b / BANDS) * FRAME / rate)));
  }
  const centreHz = (b: number) => 40 * Math.pow(top / 40, (b + .5) / BANDS);
  const re = new Float32Array(FRAME);
  const im = new Float32Array(FRAME);
  const previous = new Float32Array(BANDS);
  const full = new Float32Array(frames);
  const low = new Float32Array(frames);
  const mid = new Float32Array(frames);
  const high = new Float32Array(frames);
  const loud = new Float32Array(frames);
  for (let f = 0; f < frames; f++) {
    if (yieldEvery && f % 400 === 0) await yieldEvery();
    const offset = f * hop;
    let power = 0;
    for (let i = 0; i < FRAME; i++) {
      const v = samples[offset + i] ?? 0;
      power += v * v;
      re[i] = v * window[i];
      im[i] = 0;
    }
    loud[f] = 10 * Math.log10(power / FRAME + 1e-10);
    fft(re, im);
    let fl = 0, lo = 0, mi = 0, hi = 0;
    for (let b = 0; b < BANDS; b++) {
      let energy = 0;
      const end = Math.max(edges[b] + 1, edges[b + 1]);
      for (let k = edges[b]; k < end; k++) energy += re[k] * re[k] + im[k] * im[k];
      const level = Math.log1p(1000 * Math.sqrt(energy / (end - edges[b])));
      const rise = f ? Math.max(0, level - previous[b]) : 0;
      previous[b] = level;
      fl += rise;
      const hz = centreHz(b);
      if (hz < 160) lo += rise;
      else if (hz < 2200) mi += rise;
      else hi += rise;
    }
    full[f] = fl;
    low[f] = lo;
    mid[f] = mi;
    high[f] = hi;
  }
  const fps = rate / hop;
  const radius = Math.round(fps * .25);
  return {
    fps,
    full: detrend(full, radius),
    low: detrend(low, radius),
    mid: detrend(mid, radius),
    high: detrend(high, radius),
    loud,
  };
}

/** Beat period in frames: autocorrelation weighted toward the tempo people clap to. */
function estimatePeriod(onset: Float32Array, fps: number): number {
  const minLag = Math.floor(fps * 60 / MAX_BPM);
  const maxLag = Math.ceil(fps * 60 / MIN_BPM);
  let mean = 0;
  for (const v of onset) mean += v;
  mean /= Math.max(1, onset.length);
  const score = new Float32Array(maxLag + 2);
  for (let lag = minLag; lag <= maxLag + 1; lag++) {
    let sum = 0;
    for (let i = lag; i < onset.length; i++) sum += (onset[i] - mean) * (onset[i - lag] - mean);
    score[lag] = sum / onset.length;
  }
  let best = minLag;
  let bestScore = -Infinity;
  for (let lag = minLag; lag <= maxLag; lag++) {
    const bpm = fps * 60 / lag;
    const prior = Math.exp(-.5 * (Math.log2(bpm / 120) / .9) ** 2);
    // A real beat period also correlates at twice its length.
    const double = 2 * lag <= maxLag + 1 ? score[2 * lag] : 0;
    const value = (score[lag] + .5 * Math.max(0, double)) * prior;
    if (value > bestScore) {
      bestScore = value;
      best = lag;
    }
  }
  // Parabolic refinement between neighbouring lags.
  const a = score[best - 1] ?? 0, b = score[best], c = score[best + 1] ?? 0;
  const denominator = a - 2 * b + c;
  const shift = denominator < 0 ? clamp(.5 * (a - c) / denominator, -.5, .5) : 0;
  return best + shift;
}

/** Ellis's dynamic-programming tracker: beats on strong onsets, spaced near the period. */
function trackBeats(onset: Float32Array, period: number): number[] {
  const n = onset.length;
  const score = new Float32Array(n);
  const back = new Int32Array(n).fill(-1);
  const tightness = 120;
  const lo = Math.round(period * .5);
  const hi = Math.round(period * 2);
  for (let t = 0; t < n; t++) {
    let best = 0;
    let from = -1;
    for (let prev = t - hi; prev <= t - lo; prev++) {
      if (prev < 0) continue;
      const penalty = -tightness * Math.log((t - prev) / period) ** 2;
      const value = score[prev] + penalty;
      if (from < 0 || value > best) {
        best = value;
        from = prev;
      }
    }
    score[t] = onset[t] + (from >= 0 ? Math.max(0, best) : 0);
    back[t] = from >= 0 && best > 0 ? from : -1;
  }
  // Start from the best-scoring frame in the last period.
  let end = n - 1;
  for (let t = Math.max(0, n - Math.ceil(period)); t < n; t++) if (score[t] > score[end]) end = t;
  const beats: number[] = [];
  for (let t = end; t >= 0; t = back[t]) {
    beats.push(t);
    if (back[t] < 0) break;
  }
  return beats.reverse();
}

function peakNear(curve: Float32Array, at: number, radius: number): number {
  let best = 0;
  for (let i = Math.max(0, at - radius); i <= Math.min(curve.length - 1, at + radius); i++) best = Math.max(best, curve[i]);
  return best;
}

/** Reads the beat grid of a mono signal. */
export async function analyseRhythm(samples: Float32Array, rate: number,
  yieldEvery?: () => Promise<void>): Promise<TrackRhythm | null> {
  if (samples.length < rate * 8) return null;
  const curves = await onsetCurves(samples, rate, yieldEvery);
  const { fps, full, low, mid, high, loud } = curves;
  // Normalise so the tracker's weights mean the same thing for every song.
  const scale = percentile(full, .95) || 1;
  const onset = new Float32Array(full.length);
  for (let i = 0; i < full.length; i++) onset[i] = full[i] / scale;
  if (yieldEvery) await yieldEvery();
  const period = estimatePeriod(onset, fps);
  if (yieldEvery) await yieldEvery();
  const frames = trackBeats(onset, period);
  if (frames.length < 8) return null;

  const n = frames.length;
  const radius = 2;
  const strengthRaw = new Float32Array(n);
  const lowAt = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    strengthRaw[i] = peakNear(onset, frames[i], radius);
    lowAt[i] = peakNear(low, frames[i], radius);
  }
  // Downbeat: the bar position where the kick lands hardest, on average.
  const phaseScore = [0, 0, 0, 0];
  for (let i = 0; i < n; i++) phaseScore[i % 4] += lowAt[i] + .35 * strengthRaw[i];
  const downbeat = phaseScore.indexOf(Math.max(...phaseScore));

  const strongest = percentile(strengthRaw, .9) || 1;
  const strength = new Float32Array(n);
  for (let i = 0; i < n; i++) strength[i] = clamp(strengthRaw[i] / strongest);

  // A pulse is there when the onsets repeat at the beat period. Measured as
  // the local autocorrelation at that lag, which noise and pads never reach;
  // comparing the chosen beats with their surroundings would not do, because
  // the tracker picks peaks even out of noise.
  const steadyRaw = new Float32Array(n);
  const lag = Math.round(period);
  for (let i = 0; i < n; i++) {
    const from = Math.max(0, frames[Math.max(0, i - 4)]);
    const to = Math.min(onset.length - lag, frames[Math.min(n - 1, i + 4)] + lag);
    if (to - from < 3 * lag) continue;
    let mean = 0;
    for (let f = from; f < to + lag; f++) mean += onset[f];
    mean /= to + lag - from;
    let variance = 0, product = 0;
    for (let f = from; f < to; f++) {
      const a = onset[f] - mean;
      variance += a * a;
      product += a * (onset[f + lag] - mean);
    }
    steadyRaw[i] = variance > 0 ? clamp((product / variance - .1) / .3) : 0;
  }
  const steady = smoothAcross(steadyRaw, 2);

  // Section size: loudness around each beat against this song's own range.
  const audible = Array.from(loud).filter(v => v > -60);
  const quiet = percentile(audible.length ? audible : loud, .1);
  const loudest = percentile(audible.length ? audible : loud, .96);
  const range = Math.max(5, loudest - quiet);
  const liftRaw = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    const from = frames[i];
    const to = i + 1 < n ? frames[i + 1] : Math.min(loud.length, from + Math.round(period));
    let sum = 0;
    for (let f = from; f < to; f++) sum += loud[f];
    const db = sum / Math.max(1, to - from);
    liftRaw[i] = clamp((db - quiet) / range) * (.55 + .45 * steadyRaw[i]);
  }
  const lift = smoothAcross(liftRaw, 4);

  const register = new Float32Array(n * 3);
  for (let i = 0; i < n; i++) {
    const from = Math.max(0, frames[i] - radius);
    const to = i + 1 < n ? frames[i + 1] : Math.min(full.length, frames[i] + Math.round(period));
    let a = 0, b = 0, c = 0;
    for (let f = from; f < to; f++) {
      a += low[f];
      b += mid[f];
      c += high[f] * 1.4;
    }
    const total = a + b + c || 1;
    register[3 * i] = a / total;
    register[3 * i + 1] = b / total;
    register[3 * i + 2] = c / total;
  }

  const beats = new Float32Array(n);
  const bar = new Uint8Array(n);
  for (let i = 0; i < n; i++) {
    // Frames are labelled by their window's start; the attack sits near its middle.
    beats[i] = (frames[i] + .5 * FRAME / (rate / fps)) / fps;
    bar[i] = ((i - downbeat) % 4 + 4) % 4;
  }
  return { tempo: Math.round(600 * fps / period) / 10, beats, bar, strength, steady, lift, register };
}

function smoothAcross(values: Float32Array, radius: number): Float32Array {
  const out = new Float32Array(values.length);
  for (let i = 0; i < values.length; i++) {
    let sum = 0, weight = 0;
    for (let k = -radius; k <= radius; k++) {
      const j = i + k;
      if (j < 0 || j >= values.length) continue;
      const w = 1 - Math.abs(k) / (radius + 1);
      sum += values[j] * w;
      weight += w;
    }
    out[i] = weight ? sum / weight : 0;
  }
  return out;
}

/** Where a playback position falls in the grid. */
export interface BeatPosition {
  /** Index of the last beat at or before the position, -1 before the first. */
  index: number;
  /** 0..1 through the current beat. */
  phase: number;
  /** Seconds in the current beat. */
  period: number;
  /** 0 = downbeat. */
  bar: number;
  strength: number;
  steady: number;
  lift: number;
  /** Low, mid, high share of the current beat. */
  low: number;
  mid: number;
  high: number;
}

export function beatAt(rhythm: TrackRhythm, seconds: number, out?: BeatPosition): BeatPosition {
  const { beats } = rhythm;
  const result = out ?? {
    index: -1, phase: 0, period: .5, bar: 0, strength: 0, steady: 0, lift: 0, low: 0, mid: 0, high: 0,
  };
  // Binary search for the last beat at or before `seconds`.
  let lo = 0, hi = beats.length - 1, index = -1;
  while (lo <= hi) {
    const m = (lo + hi) >> 1;
    if (beats[m] <= seconds) {
      index = m;
      lo = m + 1;
    } else hi = m - 1;
  }
  const fallback = 60 / Math.max(1, rhythm.tempo);
  const i = Math.max(0, index);
  const start = index < 0 ? beats[0] - fallback : beats[i];
  const end = index + 1 < beats.length ? beats[index + 1] : start + fallback;
  result.index = index;
  result.period = Math.max(.2, end - start);
  result.phase = clamp((seconds - start) / result.period);
  result.bar = index < 0 ? 3 : rhythm.bar[i];
  // Past the last beat the song is ending: no pulse to follow.
  const inside = index >= 0 && index + 1 < beats.length;
  result.strength = inside ? rhythm.strength[i] : 0;
  result.steady = inside ? rhythm.steady[i] : 0;
  result.lift = index < 0 ? rhythm.lift[0] : rhythm.lift[i];
  result.low = rhythm.register[3 * i];
  result.mid = rhythm.register[3 * i + 1];
  result.high = rhythm.register[3 * i + 2];
  return result;
}
