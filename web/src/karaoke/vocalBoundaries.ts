/**
 * Where sung words can begin and end, read from the isolated voice.
 *
 * Loudness alone hides word boundaries: legato singing barely dips between
 * words. What does change is timbre — a consonant is a burst of high
 * frequencies, a new vowel moves the spectrum — so onsets come from positive
 * spectral flux on a log-mel spectrogram, with the upper bands (where
 * consonants live) counted twice. Voice-offs are where the voice falls well
 * below its own level and stays there, the end of a held note.
 *
 * Measured against Apple's human word timings on the separated vocal stem,
 * ~95 % of word starts have an onset within 100 ms and ~67 % within 50 ms,
 * at about five onsets per second of singing. Too many to place words
 * blindly, which is why the editor shows them and snaps to them rather than
 * moving words on its own.
 *
 * Pure: no DOM, no audio APIs, so the evaluation can run it in Node.
 */

export interface VocalBoundaries {
  /** Likely word or syllable starts, in ms, ascending. */
  onsets: Float64Array;
  /** Where a stretch of voice dies away, in ms, ascending. */
  offsets: Float64Array;
}

export const BOUNDARY_SAMPLE_RATE = 16000;
const FRAME = 512; // 32 ms window
const HOP = 160; // 10 ms
const MEL_BANDS = 40;
const MEL_LOW_HZ = 60;
const MEL_HIGH_HZ = 7600;
const FRAME_MS = (HOP / BOUNDARY_SAMPLE_RATE) * 1000;

/* Peak picking, in frames (librosa.util.peak_pick semantics). */
const PEAK_MAX_FRAMES = 3;
const PEAK_AVG_FRAMES = 10;
const PEAK_DELTA = 0.3;
const PEAK_WAIT_FRAMES = 5;

/* Voice activity on the loudness envelope, in dB below the song's ceiling. */
const RANGE_DB = 48;
const SILENT_BELOW = 0.3; // of RANGE_DB above the floor: an onset here is bleed
const OFFSET_DROP_DB = 18;
const OFFSET_HOLD_FRAMES = 15; // 150 ms of quiet confirms the voice stopped

type Yield = () => Promise<void>;

function melFilterbank(): Float32Array[] {
  const toMel = (hz: number) => 2595 * Math.log10(1 + hz / 700);
  const toHz = (mel: number) => 700 * (10 ** (mel / 2595) - 1);
  const bins = FRAME / 2 + 1;
  const low = toMel(MEL_LOW_HZ);
  const high = toMel(MEL_HIGH_HZ);
  const points = Array.from({ length: MEL_BANDS + 2 }, (_, index) => (
    toHz(low + ((high - low) * index) / (MEL_BANDS + 1)) * FRAME / BOUNDARY_SAMPLE_RATE
  ));
  return Array.from({ length: MEL_BANDS }, (_, band) => {
    const weights = new Float32Array(bins);
    const [left, centre, right] = [points[band], points[band + 1], points[band + 2]];
    for (let bin = Math.floor(left); bin <= Math.ceil(right) && bin < bins; bin += 1) {
      if (bin < left || bin > right) continue;
      weights[bin] = bin <= centre ? (bin - left) / Math.max(1e-9, centre - left) : (right - bin) / Math.max(1e-9, right - centre);
    }
    return weights;
  });
}

/** In-place radix-2 FFT of FRAME points. */
function fft(real: Float64Array, imag: Float64Array): void {
  const n = real.length;
  for (let i = 1, j = 0; i < n; i += 1) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) {
      [real[i], real[j]] = [real[j], real[i]];
      [imag[i], imag[j]] = [imag[j], imag[i]];
    }
  }
  for (let size = 2; size <= n; size <<= 1) {
    const step = (-2 * Math.PI) / size;
    for (let start = 0; start < n; start += size) {
      for (let k = 0; k < size / 2; k += 1) {
        const cos = Math.cos(step * k);
        const sin = Math.sin(step * k);
        const a = start + k;
        const b = a + size / 2;
        const tr = real[b] * cos - imag[b] * sin;
        const ti = real[b] * sin + imag[b] * cos;
        real[b] = real[a] - tr;
        imag[b] = imag[a] - ti;
        real[a] += tr;
        imag[a] += ti;
      }
    }
  }
}

function zscore(values: Float64Array): Float64Array {
  let mean = 0;
  for (const value of values) mean += value;
  mean /= Math.max(1, values.length);
  let variance = 0;
  for (const value of values) variance += (value - mean) ** 2;
  const deviation = Math.sqrt(variance / Math.max(1, values.length)) || 1;
  return values.map(value => (value - mean) / deviation);
}

function pickPeaks(curve: Float64Array): number[] {
  const peaks: number[] = [];
  let last = -Infinity;
  for (let i = 0; i < curve.length; i += 1) {
    let isMax = true;
    for (let k = Math.max(0, i - PEAK_MAX_FRAMES); k <= Math.min(curve.length - 1, i + PEAK_MAX_FRAMES); k += 1) {
      if (curve[k] > curve[i]) { isMax = false; break; }
    }
    if (!isMax) continue;
    let average = 0;
    let count = 0;
    for (let k = Math.max(0, i - PEAK_AVG_FRAMES); k <= Math.min(curve.length - 1, i + PEAK_AVG_FRAMES); k += 1) {
      average += curve[k];
      count += 1;
    }
    if (curve[i] < average / count + PEAK_DELTA || i - last <= PEAK_WAIT_FRAMES) continue;
    peaks.push(i);
    last = i;
  }
  return peaks;
}

export async function detectVocalBoundaries(
  samples: Float32Array,
  yieldNow: Yield = async () => {},
): Promise<VocalBoundaries> {
  const frames = Math.max(0, Math.floor((samples.length - FRAME) / HOP) + 1);
  const filters = melFilterbank();
  const window = Float64Array.from({ length: FRAME }, (_, i) => 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / FRAME));
  const real = new Float64Array(FRAME);
  const imag = new Float64Array(FRAME);
  const power = new Float64Array(FRAME / 2 + 1);
  const previous = new Float64Array(MEL_BANDS);
  const flux = new Float64Array(frames);
  const highFlux = new Float64Array(frames);
  const loudness = new Float64Array(frames);
  const highFrom = Math.floor((MEL_BANDS * 2) / 3);
  let lastYield = Date.now();

  for (let frame = 0; frame < frames; frame += 1) {
    if (Date.now() - lastYield > 6) {
      await yieldNow();
      lastYield = Date.now();
    }
    const offset = frame * HOP;
    let energy = 0;
    for (let i = 0; i < FRAME; i += 1) {
      const sample = samples[offset + i];
      energy += sample * sample;
      real[i] = sample * window[i];
      imag[i] = 0;
    }
    loudness[frame] = 10 * Math.log10(energy / FRAME + 1e-12);
    fft(real, imag);
    for (let bin = 0; bin < power.length; bin += 1) power[bin] = real[bin] ** 2 + imag[bin] ** 2;
    let rise = 0;
    let highRise = 0;
    for (let band = 0; band < MEL_BANDS; band += 1) {
      const weights = filters[band];
      let total = 0;
      for (let bin = 0; bin < weights.length; bin += 1) total += weights[bin] * power[bin];
      const decibels = 10 * Math.log10(total + 1e-10);
      const delta = frame ? Math.max(0, decibels - previous[band]) : 0;
      rise += delta;
      if (band >= highFrom) highRise += delta;
      previous[band] = decibels;
    }
    flux[frame] = rise / MEL_BANDS;
    highFlux[frame] = highRise / (MEL_BANDS - highFrom);
  }

  // Ceiling from the loud end of the distribution, as the envelope does.
  const sorted = Float64Array.from(loudness).sort();
  const ceiling = sorted[Math.floor(sorted.length * 0.995)] ?? 0;
  const level = (frame: number) => Math.min(1, Math.max(0, (loudness[frame] - (ceiling - RANGE_DB)) / RANGE_DB));

  const fluxZ = zscore(flux);
  const highZ = zscore(highFlux);
  const combined = new Float64Array(frames);
  for (let i = 0; i < frames; i += 1) {
    // Light smoothing (3 frames) so one noisy frame is not a peak.
    let sum = 0;
    let count = 0;
    for (let k = Math.max(0, i - 1); k <= Math.min(frames - 1, i + 1); k += 1) {
      sum += fluxZ[k] + highZ[k];
      count += 1;
    }
    combined[i] = sum / count;
  }
  // The window is centred on frame * HOP + FRAME / 2.
  const toMs = (frame: number) => (frame * HOP + FRAME / 2) / BOUNDARY_SAMPLE_RATE * 1000;
  const onsets = pickPeaks(zscore(combined))
    // An onset in near silence is bleed or breath, not a sung word.
    .filter(frame => level(Math.min(frames - 1, frame + 3)) >= SILENT_BELOW)
    .map(toMs);

  const offsets: number[] = [];
  let peakDb = -Infinity;
  let quiet = 0;
  let lastVoiced = -1;
  for (let frame = 0; frame < frames; frame += 1) {
    const voiced = level(frame) >= SILENT_BELOW && loudness[frame] > peakDb - OFFSET_DROP_DB;
    if (voiced) {
      peakDb = lastVoiced < 0 ? loudness[frame] : Math.max(peakDb, loudness[frame]);
      lastVoiced = frame;
      quiet = 0;
    } else if (lastVoiced >= 0) {
      quiet += 1;
      if (quiet >= OFFSET_HOLD_FRAMES) {
        offsets.push(toMs(lastVoiced) + FRAME_MS / 2);
        lastVoiced = -1;
        peakDb = -Infinity;
      }
    }
  }
  return { onsets: Float64Array.from(onsets), offsets: Float64Array.from(offsets) };
}

/** The boundary nearest `timeMs` within `radiusMs`, or null. */
export function nearestBoundary(times: Float64Array, timeMs: number, radiusMs: number): number | null {
  let low = 0;
  let high = times.length;
  while (low < high) {
    const middle = (low + high) >> 1;
    if (times[middle] < timeMs) low = middle + 1;
    else high = middle;
  }
  let best: number | null = null;
  for (const index of [low - 1, low]) {
    const candidate = times[index];
    if (candidate === undefined) continue;
    const distance = Math.abs(candidate - timeMs);
    if (distance <= radiusMs && (best === null || distance < Math.abs(best - timeMs))) best = candidate;
  }
  return best;
}
