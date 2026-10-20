import test from 'node:test';
import assert from 'node:assert/strict';
import {
  DiscFxModel,
  type EffectFrame,
  effectTint,
  parseColor,
  SPECTRUM_BANDS,
  StageLightsModel,
} from '../../web/src/effects/effectModels';

const quiet = { bass: 0, mid: 0, treble: 0, level: 0, pulse: 0, swell: 0, pulseAge: 8 };

function frame(overrides: Partial<EffectFrame> = {}): EffectFrame {
  return {
    width: 800,
    height: 600,
    unit: 2,
    time: 1,
    dt: 1 / 60,
    disc: { x: 300, y: 300, r: 120 },
    signal: { ...quiet },
    bands: new Float32Array(SPECTRUM_BANDS),
    isPlaying: true,
    tint: [1, 0.6, 0.2],
    tint2: [0.85, 0.3, 0.4],
    ...overrides,
  };
}

test('reads six-digit hex as six digits, not as its first three', () => {
  assert.deepEqual(parseColor('#f09630').map(v => Math.round(v * 255)), [240, 150, 48]);
  assert.deepEqual(parseColor('#fa3').map(v => Math.round(v * 255)), [255, 170, 51]);
  assert.deepEqual(parseColor(' rgb(10, 20, 30) ').map(v => Math.round(v * 255)), [10, 20, 30]);
});

test('lifts a dark cover colour to a usable light without changing its hue', () => {
  const [r, g, b] = effectTint('#201008');
  assert.ok(Math.abs(Math.max(r, g, b) - 0.55) < 1e-6);
  assert.ok(Math.abs(r / g - 2) < 1e-6 && Math.abs(g / b - 2) < 1e-6);
});

test('the stage rig keeps its shape around the disc and the bar drops the floor lights', () => {
  const full = new StageLightsModel(false).frame(frame());
  assert.deepEqual(full.uKey, [300, 300 - 2.5 * 120]);
  assert.equal(full.uFloorGain, 1);
  const bar = new StageLightsModel(true).frame(frame({ disc: { x: 138, y: 150, r: 64 } }));
  assert.equal(bar.uFloorGain, 0);
  // Every fixture of the bar's rig sits above the bar's top edge.
  for (const key of ['uKey', 'uFillLeft', 'uFillRight'] as const) {
    assert.ok((bar[key] as number[])[1] < 0, `${key} is above the bar`);
  }
});

test('the ring rests as dots in silence and rises with the band under each bar', () => {
  const model = new DiscFxModel('ring', false);
  const silent = model.frame(frame(), false, [1, 1]);
  assert.ok((silent.uLevels as Float32Array).every(level => level === 0));

  const bands = new Float32Array(SPECTRUM_BANDS).fill(0.25);
  for (let i = 0; i < 8; i += 1) bands[i] = 0.95; // a loud low end
  let uniforms = silent;
  for (let step = 0; step < 120; step += 1) uniforms = model.frame(frame({ bands }), false, [1, 1]);
  const levels = uniforms.uLevels as Float32Array;
  assert.ok(levels[1] > 0.5, 'lows stand tall');
  assert.ok(levels[40] < 0.1, 'a quiet band stays near the dotted ring');
  assert.ok(levels.every(level => level >= 0 && level <= 1));
});

test('a paused glass sends no ripple and no wake', () => {
  const model = new DiscFxModel('glass', false);
  const uniforms = model.frame(frame({ isPlaying: false, signal: { ...quiet, pulse: 0.9, pulseAge: 0.05 } }), true, [1, 1]);
  assert.equal((uniforms.uRipple as number[])[1], 0);
  assert.deepEqual(uniforms.uBeat, [0, 0, 8]);
});
