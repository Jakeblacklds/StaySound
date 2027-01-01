import { spectrumEngine } from '../audio/spectrumEngine';

export const SPECTRUM_BANDS = 24;
const BANDS_FROM_HZ = 45;
const BANDS_TO_HZ = 11_000;

export interface KaraokeSpectrumFrame {
  bass: number;
  mid: number;
  treble: number;
  level: number;
  vocalPitch: number;
  vocalEnergy: number;
  kick: number;
  midHit: number;
  sparkle: number;
  /** The spectrum in `SPECTRUM_BANDS` steps, low to high. Reused every frame. */
  bands: Float32Array;
}

/** Whatever the stage is listening to: the separated tracks or the song itself. */
export interface KaraokeSpectrumSource {
  sampleSpectrum(): KaraokeSpectrumFrame;
}

/** What a silent room sounds like. */
export const SILENT_FRAME: KaraokeSpectrumFrame = {
  bass: 0,
  mid: 0,
  treble: 0,
  level: 0,
  vocalPitch: 0.5,
  vocalEnergy: 0,
  kick: 0,
  midHit: 0,
  sparkle: 0,
  bands: new Float32Array(SPECTRUM_BANDS),
};

/** Turns raw spectra into the smoothed envelopes the stage moves with. */
export class SpectrumFollower {
  private smoothedFrame = { ...SILENT_FRAME, bands: new Float32Array(SPECTRUM_BANDS) };
  private previousBands = { bass: 0, mid: 0, treble: 0 };
  private bandFloor = { bass: 0.08, mid: 0.08, treble: 0.045 };
  private lastSampleAt = 0;

  get frame(): KaraokeSpectrumFrame {
    return this.smoothedFrame;
  }

  /**
   * The envelopes advance once per call with fixed rates, so more than one
   * visual layer sampling the same frame would smooth twice as fast.
   * Everything painted inside a single animation frame shares one reading.
   */
  isFresh(): boolean {
    const now = performance.now();
    if (now - this.lastSampleAt < 8) return true;
    this.lastSampleAt = now;
    return false;
  }

  follow(mixData: Uint8Array, vocalData: Uint8Array, sampleRate: number): KaraokeSpectrumFrame {
    const binHz = sampleRate / 2 / mixData.length;
    const energy = (data: Uint8Array, from: number, to: number, gain = 1) => {
      const start = Math.max(0, Math.floor(from / binHz));
      const end = Math.min(data.length - 1, Math.ceil(to / binHz));
      let sum = 0;
      for (let index = start; index <= end; index += 1) sum += data[index];
      return Math.min(1, (sum / Math.max(1, end - start + 1) / 255) * gain);
    };
    const bass = energy(mixData, 35, 170, 1.25);
    const mid = energy(mixData, 180, 2_400, 1.5);
    const treble = energy(mixData, 2_600, 12_000, 2.2);
    const vocalEnergy = energy(vocalData, 80, 2_000, 1.6);
    const pitchStart = Math.floor(80 / binHz);
    const pitchEnd = Math.min(vocalData.length - 1, Math.ceil(1_200 / binHz));
    let peakIndex = pitchStart;
    let peakValue = 0;
    for (let index = pitchStart; index <= pitchEnd; index += 1) {
      if (vocalData[index] > peakValue) {
        peakValue = vocalData[index];
        peakIndex = index;
      }
    }
    const peakHz = peakIndex * binHz;
    const vocalPitch = vocalEnergy < 0.08
      ? this.smoothedFrame.vocalPitch
      : Math.max(0, Math.min(1, (Math.log2(Math.max(80, peakHz)) - Math.log2(80)) / Math.log2(1_200 / 80)));
    const raw = {
      bass,
      mid,
      treble,
      level: Math.min(1, bass * 0.45 + mid * 0.38 + treble * 0.17),
      vocalPitch,
      vocalEnergy,
    };
    const transient = (
      value: number,
      previous: number,
      floor: number,
      riseGain: number,
      floorGain: number,
    ) => Math.min(
      1,
      Math.max(0, value - previous) * riseGain
        + Math.max(0, value - floor * 1.08) * floorGain,
    );
    const kickTarget = transient(bass, this.previousBands.bass, this.bandFloor.bass, 8.5, 2.2);
    const midHitTarget = transient(mid, this.previousBands.mid, this.bandFloor.mid, 6.2, 1.55);
    const sparkleTarget = transient(treble, this.previousBands.treble, this.bandFloor.treble, 7.4, 1.9);
    this.previousBands = { bass, mid, treble };
    this.bandFloor = {
      bass: this.bandFloor.bass + (bass - this.bandFloor.bass) * 0.018,
      mid: this.bandFloor.mid + (mid - this.bandFloor.mid) * 0.021,
      treble: this.bandFloor.treble + (treble - this.bandFloor.treble) * 0.024,
    };
    const { bands } = this.smoothedFrame;
    const step = (BANDS_TO_HZ / BANDS_FROM_HZ) ** (1 / SPECTRUM_BANDS);
    for (let index = 0; index < SPECTRUM_BANDS; index += 1) {
      const from = BANDS_FROM_HZ * step ** index;
      // Highs carry less energy; without the tilt they would never move.
      const value = energy(mixData, from, from * step, 0.95 + index * 0.045) ** 1.5;
      bands[index] += (value - bands[index]) * (value > bands[index] ? 0.5 : 0.13);
    }
    const follow = (current: number, target: number, speed: number) => current + (target - current) * speed;
    this.smoothedFrame = {
      bass: follow(this.smoothedFrame.bass, raw.bass, 0.22),
      mid: follow(this.smoothedFrame.mid, raw.mid, 0.18),
      treble: follow(this.smoothedFrame.treble, raw.treble, 0.2),
      level: follow(this.smoothedFrame.level, raw.level, 0.2),
      vocalPitch: follow(this.smoothedFrame.vocalPitch, raw.vocalPitch, 0.14),
      vocalEnergy: follow(this.smoothedFrame.vocalEnergy, raw.vocalEnergy, 0.2),
      kick: Math.max(this.smoothedFrame.kick * 0.72, kickTarget),
      midHit: Math.max(this.smoothedFrame.midHit * 0.78, midHitTarget),
      sparkle: Math.max(this.smoothedFrame.sparkle * 0.7, sparkleTarget),
      bands,
    };
    return this.smoothedFrame;
  }
}

/** The song as it plays in the app, voice included. */
export class OriginalSpectrum implements KaraokeSpectrumSource {
  private follower = new SpectrumFollower();

  sampleSpectrum(): KaraokeSpectrumFrame {
    if (this.follower.isFresh()) return this.follower.frame;
    const spectrum = spectrumEngine.readSpectrum();
    if (!spectrum) return this.follower.frame;
    // Without separated tracks the voice is read from the full mix.
    return this.follower.follow(spectrum.data, spectrum.data, spectrum.sampleRate);
  }
}
