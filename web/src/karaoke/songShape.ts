/**
 * The shape of a song as the karaoke stage needs it: how loud each stretch is
 * compared with the rest of the same song, and a handful of numbers that say
 * what kind of song it is.
 *
 * Read once from the Demucs instrumental stem, which is already on disk when
 * the stage opens. The voice is left out on purpose: a chorus is "bigger"
 * because the band opens up, and a loud singer over a quiet guitar should not
 * set the room on fire.
 *
 * `lift` is the stage's slow intensity (verse low, chorus high). It is smoothed
 * with a centred window, so it starts rising a moment before a chorus lands
 * instead of catching up after it.
 */
import { decodeAudio } from '../audio/trackWaveform';

export interface SongProfile {
  /** Overall loudness, 0 (quiet ballad) .. 1 (wall of sound). */
  energy: number;
  /** How far the loud parts sit above the quiet ones, 0..1. */
  dynamics: number;
  /** Share of the band above ~2.5 kHz, 0..1 across typical songs. */
  brightness: number;
  /** Share of the band below ~150 Hz, 0..1 across typical songs. */
  bass: number;
  /** Most likely tempo, in beats per minute (60..180). */
  tempo: number;
  /** How steady and strong the beat is, 0 (rubato) .. 1 (four on the floor). */
  pulse: number;
}

export interface SongShape {
  /** Width of one `lift` bin, in milliseconds. */
  binMs: number;
  /** Section intensity per bin, 0..1, relative to this song. */
  lift: Float32Array;
  profile: SongProfile;
}

const SAMPLE_RATE = 11_025;
const HOP_MS = 20;
const LIFT_BIN_MS = 250;
/** Centred smoothing window for `lift`: long enough to ignore single bars. */
const LIFT_WINDOW_MS = 4_000;
const MAX_SOURCE_BYTES = 200 * 1024 * 1024;
const SLICE_BUDGET_MS = 6;

const cache = new Map<string, Promise<SongShape | null>>();

function clamp(value: number, min = 0, max = 1): number {
  return Math.max(min, Math.min(max, value));
}

function yieldToBrowser(): Promise<void> {
  return new Promise(resolve => window.setTimeout(resolve, 0));
}

function percentile(sorted: ArrayLike<number>, fraction: number): number {
  if (!sorted.length) return 0;
  const index = Math.round((sorted.length - 1) * clamp(fraction));
  return sorted[index];
}

function smoothstep(value: number): number {
  const t = clamp(value);
  return t * t * (3 - 2 * t);
}

async function fetchBytes(url: string): Promise<ArrayBuffer | null> {
  try {
    const response = await fetch(url);
    if (!response.ok) return null;
    const bytes = await response.arrayBuffer();
    return bytes.byteLength > 0 && bytes.byteLength <= MAX_SOURCE_BYTES ? bytes : null;
  } catch {
    return null;
  }
}

/** Tempo and beat strength from the autocorrelation of the onset curve. */
function estimatePulse(onsets: Float32Array): { tempo: number; pulse: number } {
  const hopsPerSecond = 1_000 / HOP_MS;
  const minLag = Math.round(hopsPerSecond * 60 / 180);
  const maxLag = Math.round(hopsPerSecond * 60 / 60);
  let mean = 0;
  for (const value of onsets) mean += value;
  mean /= Math.max(1, onsets.length);
  let zeroLag = 0;
  for (const value of onsets) zeroLag += (value - mean) ** 2;
  if (zeroLag <= 0) return { tempo: 100, pulse: 0 };

  let bestLag = minLag;
  let bestScore = -Infinity;
  let bestCorrelation = 0;
  for (let lag = minLag; lag <= maxLag; lag += 1) {
    let sum = 0;
    for (let index = lag; index < onsets.length; index += 1) {
      sum += (onsets[index] - mean) * (onsets[index - lag] - mean);
    }
    const correlation = sum / zeroLag;
    // Octave errors are the usual failure; a mild preference for ~115 BPM
    // picks the tempo people would clap along to.
    const bpm = hopsPerSecond * 60 / lag;
    const preference = Math.exp(-0.5 * (Math.log2(bpm / 115) / 0.9) ** 2);
    const score = correlation * (0.6 + 0.4 * preference);
    if (score > bestScore) {
      bestScore = score;
      bestLag = lag;
      bestCorrelation = correlation;
    }
  }
  return {
    tempo: Math.round(hopsPerSecond * 60 / bestLag),
    pulse: clamp(bestCorrelation / 0.45),
  };
}

export async function shapeFromBuffer(buffer: AudioBuffer): Promise<SongShape> {
  const channels = Array.from({ length: buffer.numberOfChannels }, (_, index) => buffer.getChannelData(index));
  const rate = buffer.sampleRate;
  const framesPerHop = Math.max(1, Math.round(rate * HOP_MS / 1_000));
  const hops = Math.max(1, Math.floor(buffer.length / framesPerHop));
  const lowCoefficient = 1 - Math.exp((-2 * Math.PI * 150) / rate);
  const highCoefficient = 1 - Math.exp((-2 * Math.PI * 2_500) / rate);

  const decibels = new Float32Array(hops);
  const onsets = new Float32Array(hops);
  let low = 0;
  let belowHigh = 0;
  let totalPower = 0;
  let lowPower = 0;
  let highPower = 0;
  let previousLogLow = -12;
  let previousLogFull = -12;
  let budgetStart = performance.now();

  for (let hop = 0; hop < hops; hop += 1) {
    if (performance.now() - budgetStart > SLICE_BUDGET_MS) {
      await yieldToBrowser();
      budgetStart = performance.now();
    }
    const start = hop * framesPerHop;
    const end = Math.min(buffer.length, start + framesPerHop);
    let full = 0;
    let lowSum = 0;
    let highSum = 0;
    for (let frame = start; frame < end; frame += 1) {
      let sample = 0;
      for (const channel of channels) sample += channel[frame];
      sample /= channels.length;
      low += (sample - low) * lowCoefficient;
      belowHigh += (sample - belowHigh) * highCoefficient;
      const high = sample - belowHigh;
      full += sample * sample;
      lowSum += low * low;
      highSum += high * high;
    }
    const count = Math.max(1, end - start);
    full /= count;
    lowSum /= count;
    highSum /= count;
    totalPower += full;
    lowPower += lowSum;
    highPower += highSum;
    decibels[hop] = 10 * Math.log10(full + 1e-12);
    // Spectral flux on two bands: kicks show up in the low band, snares and
    // hats in the full one. Only rises count.
    const logLow = Math.log10(lowSum + 1e-9);
    const logFull = Math.log10(full + 1e-9);
    onsets[hop] = Math.max(0, logLow - previousLogLow) + Math.max(0, logFull - previousLogFull) * 0.6;
    previousLogLow = logLow;
    previousLogFull = logFull;
  }

  const sorted = Float32Array.from(decibels).sort();
  // Silence at the edges would drag every statistic down.
  const audible = sorted.filter(value => value > -70);
  const reference = audible.length > 8 ? audible : sorted;
  const quiet = percentile(reference, 0.12);
  const loud = percentile(reference, 0.95);
  const median = percentile(reference, 0.5);
  const range = Math.max(4, loud - quiet);

  // Section intensity: per-song loudness, averaged into bins, then a centred
  // moving average so a chorus is one plateau and not a row of beats.
  const hopsPerBin = Math.max(1, Math.round(LIFT_BIN_MS / HOP_MS));
  const bins = Math.max(1, Math.ceil(hops / hopsPerBin));
  const raw = new Float32Array(bins);
  for (let bin = 0; bin < bins; bin += 1) {
    let sum = 0;
    let count = 0;
    for (let hop = bin * hopsPerBin; hop < Math.min(hops, (bin + 1) * hopsPerBin); hop += 1) {
      sum += clamp((decibels[hop] - quiet) / range);
      count += 1;
    }
    raw[bin] = count ? sum / count : 0;
  }
  const radius = Math.max(1, Math.round(LIFT_WINDOW_MS / LIFT_BIN_MS / 2));
  const lift = new Float32Array(bins);
  for (let bin = 0; bin < bins; bin += 1) {
    let sum = 0;
    let weight = 0;
    for (let offset = -radius; offset <= radius; offset += 1) {
      const index = bin + offset;
      if (index < 0 || index >= bins) continue;
      // Triangular window: neighbours count, but less than the bin itself.
      const w = 1 - Math.abs(offset) / (radius + 1);
      sum += raw[index] * w;
      weight += w;
    }
    lift[bin] = smoothstep(weight ? sum / weight : 0);
  }

  const { tempo, pulse } = estimatePulse(onsets);
  const lowShare = lowPower / Math.max(1e-12, totalPower);
  const highShare = highPower / Math.max(1e-12, totalPower);
  return {
    binMs: LIFT_BIN_MS,
    lift,
    profile: {
      energy: clamp((median + 26) / 16),
      dynamics: clamp((loud - quiet - 6) / 18),
      // Measured on real stems: a near-empty a cappella residue sits at
      // ~0.1 % above 2.5 kHz, dense rock at ~2.5 %. Log scale between them.
      brightness: clamp(Math.log10(Math.max(1e-6, highShare) / 0.004) / Math.log10(0.03 / 0.004)),
      bass: clamp((lowShare - 0.15) / 0.5),
      tempo,
      pulse,
    },
  };
}

async function analyse(url: string): Promise<SongShape | null> {
  const OfflineCtor = window.OfflineAudioContext
    ?? (window as Window & { webkitOfflineAudioContext?: typeof OfflineAudioContext }).webkitOfflineAudioContext;
  if (!OfflineCtor) return null;
  const bytes = await fetchBytes(url);
  if (!bytes) return null;
  const context = new OfflineCtor(1, 1, SAMPLE_RATE);
  const buffer = await decodeAudio(context, bytes);
  return shapeFromBuffer(buffer);
}

export function loadSongShape(stemUrl: string): Promise<SongShape | null> {
  const pending = cache.get(stemUrl);
  if (pending) return pending;
  const request = analyse(stemUrl).catch(() => null);
  cache.set(stemUrl, request);
  for (const key of cache.keys()) {
    if (cache.size <= 3) break;
    cache.delete(key);
  }
  return request;
}

/** Section intensity at a playback position, interpolated between bins. */
export function liftAt(shape: SongShape, positionMs: number): number {
  const { lift, binMs } = shape;
  if (!lift.length) return 0.5;
  const exact = clamp(positionMs / binMs - 0.5, 0, lift.length - 1);
  const index = Math.floor(exact);
  const next = Math.min(lift.length - 1, index + 1);
  return lift[index] + (lift[next] - lift[index]) * (exact - index);
}
