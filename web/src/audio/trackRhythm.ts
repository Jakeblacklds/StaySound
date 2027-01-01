/**
 * The beat grid of whatever is playing, and where playback sits in it.
 *
 * Each track is decoded and analysed once (about a second for a four-minute
 * song, sliced so the page stays responsive), then remembered in memory and
 * in localStorage. Visuals ask `rhythmClock.position()` every frame and get
 * the current beat, its phase and the section's size, read against the
 * audible element's own clock, so they stay locked to what is heard.
 */
import type { Track } from '@staysound/types/audio';
import { webAudioEngine } from './webAudioEngine';
import { decodeTrack } from './trackWaveform';
import { analyseRhythm, beatAt, type BeatPosition, type TrackRhythm } from './rhythmAnalysis';

const SAMPLE_RATE = 16000;
// Bumped whenever the analysis changes, so a stored grid from an older one is ignored.
const STORAGE_KEY = 'staysound_track_rhythm_v1';
const MAX_STORED = 40;

const memory = new Map<string, TrackRhythm | null>();
const inFlight = new Map<string, Promise<TrackRhythm | null>>();

interface StoredRhythm {
  tempo: number;
  /** Base64 of each array's bytes. */
  b: string; r: string; s: string; y: string; l: string; g: string;
  at: number;
}

function toBase64(view: ArrayBufferView): string {
  const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
  let binary = '';
  for (let i = 0; i < bytes.length; i += 1) binary += String.fromCharCode(bytes[i]);
  return btoa(binary);
}

function fromBase64(text: string): Uint8Array {
  const binary = atob(text);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

/** 0..1 arrays are stored as bytes; beat times keep full precision. */
function quantise(values: Float32Array): Uint8Array {
  return Uint8Array.from(values, v => Math.round(Math.max(0, Math.min(1, v)) * 255));
}

function expand(bytes: Uint8Array): Float32Array {
  return Float32Array.from(bytes, v => v / 255);
}

function readStore(): Record<string, StoredRhythm> {
  try {
    return JSON.parse(window.localStorage.getItem(STORAGE_KEY) ?? '{}') as Record<string, StoredRhythm>;
  } catch {
    return {};
  }
}

function restore(id: string): TrackRhythm | undefined {
  const entry = readStore()[id];
  if (!entry) return undefined;
  try {
    const beatBytes = fromBase64(entry.b);
    return {
      tempo: entry.tempo,
      beats: new Float32Array(beatBytes.buffer.slice(0), 0, beatBytes.byteLength / 4),
      bar: fromBase64(entry.r),
      strength: expand(fromBase64(entry.s)),
      steady: expand(fromBase64(entry.y)),
      lift: expand(fromBase64(entry.l)),
      register: expand(fromBase64(entry.g)),
    };
  } catch {
    return undefined;
  }
}

function persist(id: string, rhythm: TrackRhythm): void {
  try {
    const store = readStore();
    store[id] = {
      tempo: rhythm.tempo,
      b: toBase64(rhythm.beats),
      r: toBase64(rhythm.bar),
      s: toBase64(quantise(rhythm.strength)),
      y: toBase64(quantise(rhythm.steady)),
      l: toBase64(quantise(rhythm.lift)),
      g: toBase64(quantise(rhythm.register)),
      at: Date.now(),
    };
    const ids = Object.keys(store);
    if (ids.length > MAX_STORED) {
      ids.sort((a, b) => store[a].at - store[b].at)
        .slice(0, ids.length - MAX_STORED)
        .forEach(key => delete store[key]);
    }
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(store));
  } catch {
    // Quota or private mode: memory still covers this session.
  }
}

function pause(): Promise<void> {
  return new Promise(resolve => window.setTimeout(resolve, 0));
}

async function analyse(track: Track): Promise<TrackRhythm | null> {
  // Let the track start and the waveform get its decode in first.
  await new Promise(resolve => window.setTimeout(resolve, 700));
  const buffer = await decodeTrack(track, SAMPLE_RATE);
  if (!buffer) return null;
  const channels = Array.from({ length: buffer.numberOfChannels }, (_, i) => buffer.getChannelData(i));
  const mono = new Float32Array(buffer.length);
  for (const channel of channels) for (let i = 0; i < mono.length; i += 1) mono[i] += channel[i] / channels.length;
  return analyseRhythm(mono, buffer.sampleRate, pause);
}

/** The grid for a track, analysing it on first use. Null when it cannot be read. */
export function getTrackRhythm(track: Track): Promise<TrackRhythm | null> {
  if (memory.has(track.id)) return Promise.resolve(memory.get(track.id) ?? null);
  const stored = restore(track.id);
  if (stored) {
    memory.set(track.id, stored);
    return Promise.resolve(stored);
  }
  const pending = inFlight.get(track.id);
  if (pending) return pending;
  const run = analyse(track)
    .catch(error => {
      console.warn('Rhythm analysis failed:', error);
      return null;
    })
    .then(rhythm => {
      memory.set(track.id, rhythm);
      inFlight.delete(track.id);
      if (rhythm) void pause().then(() => persist(track.id, rhythm));
      return rhythm;
    });
  inFlight.set(track.id, run);
  return run;
}

/**
 * Follows the playing track and reports where playback sits in its grid.
 * `currentTime` on a media element can advance in coarse steps; between steps
 * the clock extrapolates, so motion stays smooth and still re-anchors to the
 * element every time it reports.
 */
class RhythmClock {
  private trackId: string | null = null;
  private rhythm: TrackRhythm | null = null;
  private subscribed = false;
  private reported = -1;
  private anchor = 0;
  private anchorAt = 0;
  private readonly out: BeatPosition = {
    index: -1, phase: 0, period: .5, bar: 0, strength: 0, steady: 0, lift: 0, low: 0, mid: 0, high: 0,
  };

  private follow(track: Track | null): void {
    const id = track?.id ?? null;
    if (id === this.trackId) return;
    this.trackId = id;
    this.rhythm = null;
    if (!track) return;
    void getTrackRhythm(track).then(rhythm => {
      if (this.trackId === id) this.rhythm = rhythm;
    });
  }

  private subscribe(): void {
    if (this.subscribed) return;
    this.subscribed = true;
    this.follow(webAudioEngine.getState().currentTrack);
    webAudioEngine.subscribe(state => this.follow(state.currentTrack));
  }

  /** Tempo of the playing track, or 0 while it has no grid. */
  get tempo(): number {
    this.subscribe();
    return this.rhythm?.tempo ?? 0;
  }

  /** The current beat, or null while the playing track has no grid. */
  position(): BeatPosition | null {
    this.subscribe();
    const rhythm = this.rhythm;
    if (!rhythm) return null;
    const audio = webAudioEngine.getAudioElement();
    const now = performance.now();
    const time = audio.currentTime;
    if (time !== this.reported || audio.paused) {
      this.reported = time;
      this.anchor = time;
      this.anchorAt = now;
    }
    const seconds = audio.paused
      ? time
      : this.anchor + Math.min(.25, (now - this.anchorAt) / 1000) * (audio.playbackRate || 1);
    return beatAt(rhythm, seconds, this.out);
  }
}

export const rhythmClock = new RhythmClock();
