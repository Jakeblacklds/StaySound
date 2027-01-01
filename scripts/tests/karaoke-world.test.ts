import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { KaraokeSpectrumFrame } from '../../web/src/karaoke/karaokeSpectrum';
import type { SongShape } from '../../web/src/karaoke/songShape';
import { DetailGovernor } from '../../web/src/karaoke/world/detailGovernor';
import { findDrops, WorldDirector, type DirectorInput } from '../../web/src/karaoke/world/worldDirector';

const SILENT_FRAME: KaraokeSpectrumFrame = {
  bass: 0, mid: 0, treble: 0, level: 0, vocalPitch: 0.5, vocalEnergy: 0, kick: 0, midHit: 0, sparkle: 0,
  bands: new Float32Array(24),
};
const BIN = 250;
const section = (bin: number) => (Math.floor(bin * BIN / 30_000) % 2 ? 0.85 : 0.25);
/** Verse, chorus at 30 s, verse at 60 s, chorus at 90 s; smoothed over 4 s like the real analysis. */
const shape = {
  binMs: BIN,
  lift: Float32Array.from({ length: 480 }, (_, bin) => (
    Array.from({ length: 16 }, (__, near) => section(Math.max(0, bin + near - 8))).reduce((sum, value) => sum + value) / 16
  )),
} as unknown as SongShape;
const input = (extra: Partial<DirectorInput> = {}): DirectorInput => ({
  spectrum: SILENT_FRAME, lift: 0.5, positionMs: 0, playing: true, solo: false, pointer: null, voice: null, ...extra,
});
const DT = 1 / 60;

test('finds where the choruses land', () => {
  const drops = findDrops(shape);
  assert.equal(drops.length, 2);
  assert.ok(Math.abs(drops[0] - 30_000) < 500 && Math.abs(drops[1] - 90_000) < 500);
  assert.equal(findDrops({ ...shape, lift: new Float32Array(480).fill(0.6) } as SongShape).length, 0);
});

test('the drop fires when the song plays into it, not when the singer jumps over it', () => {
  const [drop] = findDrops(shape);
  const played = new WorldDirector();
  played.setShape(shape);
  let peak = 0, tension = 0;
  for (let time = drop - 3_000; time < drop + 200; time += DT * 1_000) {
    const state = played.step(DT, input({ positionMs: time }));
    peak = Math.max(peak, state.drop);
    if (time < drop) tension = state.tension;
  }
  assert.ok(peak > 0.9 && tension > 0.6);
  const jumped = new WorldDirector();
  jumped.setShape(shape);
  jumped.step(DT, input({ positionMs: drop - 10_000 }));
  assert.equal(jumped.step(DT, input({ positionMs: drop + 5_000 })).drop, 0);
});

test('nothing the camera follows ever jumps', () => {
  const director = new WorldDirector();
  director.setShape(shape);
  let before = { ...director.state, camera: { ...director.state.camera } };
  for (let frame = 0; frame < 3_600; frame += 1) {
    const state = director.step(DT, input({
      positionMs: 20_000 + frame * DT * 1_000,
      lift: frame % 400 < 200 ? 0.2 : 0.9,
      playing: frame % 1_000 < 800,
      solo: frame % 700 < 300,
      pointer: frame % 90 < 45 ? { x: (frame % 7) / 7, y: (frame % 5) / 5 } : null,
      spectrum: { ...SILENT_FRAME, kick: frame % 30 < 4 ? 1 : 0, level: 0.5 },
    }));
    assert.ok(state.travel >= before.travel && state.travel - before.travel < 0.06);
    assert.ok(Math.abs(state.lift - before.lift) < 0.05);
    assert.ok(Math.abs(state.solo - before.solo) < 0.05);
    assert.ok(Math.hypot(state.camera.x - before.camera.x, state.camera.y - before.camera.y) < 0.08);
    before = { ...state, camera: { ...state.camera } };
  }
  assert.ok(director.state.beat > 50);
});

test('touches keep their place and use the oldest slot', () => {
  const director = new WorldDirector();
  for (let index = 0; index < 5; index += 1) {
    director.burst({ x: index / 10, y: 0.5 });
    director.step(DT, input());
  }
  const places = director.state.bursts.map(burst => burst.x).sort();
  assert.deepEqual(places, [0.1, 0.2, 0.3, 0.4]);
});

const run = (governor: DetailGovernor, seconds: number, frameMs: (detail: number) => number) => {
  for (let time = 0; time < seconds * 1_000;) {
    const cost = frameMs(governor.detail);
    governor.step(cost);
    time += cost;
  }
  return governor.detail;
};

test('a slow machine gets less detail until it is smooth, and never too little', () => {
  assert.equal(run(new DetailGovernor(), 20, () => 16.7), 1);
  const slow = run(new DetailGovernor(), 30, detail => Math.max(16.7, 34 * detail * detail));
  assert.ok(slow < 0.85 && slow >= 0.5);
  assert.ok(run(new DetailGovernor(), 60, detail => 90 * detail) >= 0.5);
});

test('when less detail does not help, the detail comes back', () => {
  const capped = new DetailGovernor();
  assert.equal(run(capped, 10, () => 33.3), 1);
});
