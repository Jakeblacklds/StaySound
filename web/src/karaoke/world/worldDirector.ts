/**
 * The director of the karaoke's video.
 *
 * It listens to the song and to the singer and turns both into a few slow,
 * continuous values that every world films with: how fast the camera travels,
 * how open the room is, when the chorus is about to land. Nothing here jumps,
 * so a world can use any of these directly.
 *
 * Pure on purpose: time comes in as `dt`, so it can be tested and rendered
 * frame by frame without a song playing.
 */
import type { KaraokeSpectrumFrame } from '../karaokeSpectrum';
import type { SongShape } from '../songShape';

export const BURST_SLOTS = 4;

/** Positions are fractions of the screen, from its bottom-left corner. */
export interface StagePoint {
  x: number;
  y: number;
}

export interface DirectorInput {
  spectrum: KaraokeSpectrumFrame;
  /** Section intensity, or null while the song has not been read. */
  lift: number | null;
  positionMs: number;
  playing: boolean;
  /** Nobody sings: the world has the screen to itself. */
  solo: boolean;
  pointer: StagePoint | null;
  /** Where the syllable being sung is, and how much voice there is. */
  voice: (StagePoint & { level: number }) | null;
}

export interface Burst extends StagePoint {
  age: number;
  strength: number;
}

export interface DirectorState {
  time: number;
  /** Distance covered: it speeds up with the song and never jumps. */
  travel: number;
  lift: number;
  kick: number;
  hit: number;
  spark: number;
  vocal: number;
  /** Beats heard so far, for patterns that change on the beat. */
  beat: number;
  beatAge: number;
  solo: number;
  /** 0 → 1 over the two seconds before a chorus lands. */
  tension: number;
  /** 1 the moment it lands, then a slow release. */
  drop: number;
  camera: StagePoint;
  pointer: StagePoint & { presence: number };
  voice: StagePoint & { level: number };
  bursts: Burst[];
}

const DROP_WINDOW_MS = 2_000;
const DROP_MIN_RISE = 0.26;
const DROP_MIN_LEVEL = 0.5;
const DROP_SPACING_MS = 12_000;
const TENSION_MS = 2_200;
/** Kicks closer than this are the same beat. */
const BEAT_GAP_S = 0.2;
const BURST_LIFE_S = 6;

function clamp01(value: number): number {
  return Math.max(0, Math.min(1, value));
}

/** Moves towards a target at a speed that does not depend on the frame rate. */
function ease(current: number, target: number, dt: number, seconds: number): number {
  return current + (target - current) * (1 - Math.exp(-dt / seconds));
}

/** The moments the song opens up: a verse giving way to a chorus. */
export function findDrops(shape: SongShape): number[] {
  const { lift, binMs } = shape;
  const reach = Math.max(1, Math.round(DROP_WINDOW_MS / binMs));
  const rise = (bin: number) => (
    lift[Math.min(lift.length - 1, bin + reach)] - lift[Math.max(0, bin - reach)]
  );
  const drops: number[] = [];
  for (let bin = reach; bin < lift.length - reach; bin += 1) {
    const here = rise(bin);
    if (here < DROP_MIN_RISE || lift[bin + reach] < DROP_MIN_LEVEL) continue;
    let peak = true;
    for (let offset = 1; offset <= reach && peak; offset += 1) {
      peak = here >= rise(bin - offset) && here > rise(bin + offset);
    }
    const time = (bin + 0.5) * binMs;
    if (peak && time - (drops.at(-1) ?? -Infinity) >= DROP_SPACING_MS) drops.push(time);
  }
  return drops;
}

export class WorldDirector {
  readonly state: DirectorState = {
    time: 0,
    travel: 0,
    lift: 0.35,
    kick: 0,
    hit: 0,
    spark: 0,
    vocal: 0,
    beat: 0,
    beatAge: 8,
    solo: 0,
    tension: 0,
    drop: 0,
    camera: { x: 0, y: 0 },
    pointer: { x: 0.5, y: 0.5, presence: 0 },
    voice: { x: 0.5, y: 0.5, level: 0 },
    bursts: Array.from({ length: BURST_SLOTS }, () => ({ x: 0.5, y: 0.5, age: BURST_LIFE_S, strength: 0 })),
  };

  private drops: number[] = [];

  private lastPosition = -1;

  private lastKick = 0;

  private pace = 1;

  /** Slow loudness, standing in for the section until the song is read. */
  private loudness = 0.35;

  constructor(private readonly calm = false) {}

  setShape(shape: SongShape | null): void {
    this.drops = shape ? findDrops(shape) : [];
  }

  /** The singer touched the world. */
  burst(point: StagePoint, strength = 1): void {
    const oldest = this.state.bursts.reduce((a, b) => (b.age > a.age ? b : a));
    Object.assign(oldest, point, { age: 0, strength: this.calm ? strength * 0.3 : strength });
  }

  step(dt: number, input: DirectorInput): DirectorState {
    const { state } = this;
    const { spectrum, positionMs, playing } = input;
    const motion = this.calm ? 0.3 : 1;
    state.time += dt * motion;

    this.loudness = ease(this.loudness, playing ? clamp01(spectrum.level * 1.4) : 0.2, dt, 4);
    state.lift = ease(state.lift, input.lift ?? this.loudness, dt, 0.5);

    // Paused, the world drifts instead of freezing.
    this.pace = ease(this.pace, playing ? 1 : 0.12, dt, 0.7);
    state.travel += dt * motion * this.pace * (0.35 + state.lift * 1.05 + state.drop * 0.9);

    const kick = playing ? spectrum.kick : 0;
    state.beatAge += dt;
    if (kick > 0.3 && kick > this.lastKick + 0.04 && state.beatAge > BEAT_GAP_S) {
      state.beat += 1;
      state.beatAge = 0;
    }
    this.lastKick = kick;
    // Fast enough to feel the hit, slow enough to never flicker.
    state.kick = ease(state.kick, kick, dt, kick > state.kick ? 0.035 : 0.26);
    state.hit = ease(state.hit, playing ? spectrum.midHit : 0, dt, 0.12);
    state.spark = ease(state.spark, playing ? spectrum.sparkle : 0, dt, 0.1);
    state.vocal = ease(state.vocal, playing ? spectrum.vocalEnergy : 0, dt, 0.14);

    state.solo = ease(state.solo, input.solo ? 1 : 0, dt, input.solo ? 1.1 : 0.55);

    // Only a song that plays across the moment gets the drop; a seek does not.
    const moved = positionMs - this.lastPosition;
    let tension = 0;
    if (playing) {
      for (const drop of this.drops) {
        const wait = drop - positionMs;
        if (wait > 0 && wait < TENSION_MS) tension = 1 - wait / TENSION_MS;
        if (this.lastPosition >= 0 && moved > 0 && moved < 500
          && this.lastPosition < drop && positionMs >= drop) {
          state.drop = this.calm ? 0.35 : 1;
          state.beatAge = 0;
        }
      }
    }
    this.lastPosition = positionMs;
    state.tension = ease(state.tension, tension, dt, tension > state.tension ? 0.15 : 0.08);
    state.drop = ease(state.drop, 0, dt, 1.1);

    const { pointer } = input;
    state.pointer.presence = ease(state.pointer.presence, pointer ? 1 : 0, dt, pointer ? 0.25 : 1.2);
    if (pointer) {
      state.pointer.x = ease(state.pointer.x, pointer.x, dt, 0.09);
      state.pointer.y = ease(state.pointer.y, pointer.y, dt, 0.09);
    }
    // The camera leans towards the pointer and otherwise floats on its own.
    const lean = state.pointer.presence * motion;
    const float = 1 - lean * 0.6;
    state.camera.x = ease(state.camera.x,
      (state.pointer.x * 2 - 1) * lean + Math.sin(state.time * 0.13) * 0.45 * float, dt, 0.7);
    state.camera.y = ease(state.camera.y,
      (state.pointer.y * 2 - 1) * lean * 0.7 + Math.sin(state.time * 0.17 + 1.3) * 0.3 * float, dt, 0.7);

    const { voice } = input;
    if (voice) {
      state.voice.x = ease(state.voice.x, voice.x, dt, 0.05);
      state.voice.y = ease(state.voice.y, voice.y, dt, 0.05);
    }
    state.voice.level = ease(state.voice.level, voice && playing ? voice.level : 0, dt, voice ? 0.09 : 0.35);

    for (const burst of state.bursts) burst.age = Math.min(BURST_LIFE_S, burst.age + dt);
    return state;
  }
}
