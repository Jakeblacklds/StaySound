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
import { analyseRhythm, beatAt } from '../../web/src/audio/rhythmAnalysis';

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
  const silent = model.frame(frame());
  assert.ok((silent.uLevels as Float32Array).every(level => level === 0));

  const bands = new Float32Array(SPECTRUM_BANDS).fill(0.25);
  for (let i = 0; i < 8; i += 1) bands[i] = 0.95; // a loud low end
  let uniforms = silent;
  for (let step = 0; step < 120; step += 1) uniforms = model.frame(frame({ bands }));
  const levels = uniforms.uLevels as Float32Array;
  assert.ok(levels[1] > 0.5, 'lows stand tall');
  assert.ok(levels[40] < 0.1, 'a quiet band stays near the dotted ring');
  assert.ok(levels.every(level => level >= 0 && level <= 1));
});

test('a paused glass holds the facets still without a ripple', () => {
  const model = new DiscFxModel('glass', false);
  const uniforms = model.frame(frame({ isPlaying: false, signal: { ...quiet, pulse: 0.9, pulseAge: 0.05 } }));
  assert.equal((uniforms.uRipple as number[])[1], 0);
  assert.deepEqual(uniforms.uBeat, [0, 0, 8]);
});

test('the ring dims continuously on pause and holds its resting light', () => {
  const model = new DiscFxModel('ring', false);
  const light = (isPlaying: boolean, time: number) =>
    model.frame(frame({ isPlaying, time })).uBreath as number;
  for (let i = 0; i < 120; i++) light(true, i / 60);
  const playing = light(true, 2);
  const first = light(false, 2 + 1 / 60);
  assert.ok(first < playing && first > playing - 0.05);
  for (let i = 0; i < 180; i++) light(false, 2 + i / 60);
  const resting = light(false, 5);
  assert.ok(resting < first && resting > 0);
  assert.ok(Math.abs(light(false, 20) - resting) < 0.001);
  assert.ok(light(true, 21) > resting);
});

test('an accent reaches the lights, their reflection and the outer glass in order', () => {
  const stage = new StageLightsModel(false);
  const glass = new DiscFxModel('glass', false);
  const light: number[] = [], floor: number[] = [], edge: number[] = [];
  for (let i = 0; i < 90; i++) {
    const f = frame({ signal: { ...quiet, pulse: Math.exp(-i / 20), pulseAge: i / 60 } });
    const rig = stage.frame(f);
    const taps = glass.frame(f).uRipple as number[];
    light.push(rig.uPulse as number);
    floor.push(rig.uReflection as number);
    edge.push(taps[3]);
    assert.equal(taps[0], rig.uPulse);
    assert.ok(taps.every(x => x >= 0 && x <= 1));
  }
  const peak = (signal: number[]) => signal.indexOf(Math.max(...signal));
  assert.ok(peak(light) > 0 && peak(light) < peak(floor));
  assert.ok(peak(floor) < peak(edge));
  assert.ok(Math.max(...edge) > .15 && edge[89] < .01);
});

test('fast beats overlap smoothly and pause stops both sweeps', () => {
  for (const fps of [30, 60, 120]) {
    const stage = new StageLightsModel(true);
    const glass = new DiscFxModel('glass', true);
    let phase = 0;
    let outer = 0;
    for (let i = 0; i < fps * 2; i++) {
      const age = (i / fps) % .25;
      const f = frame({ dt: 1 / fps, time: 1800 + i / fps,
        signal: { ...quiet, pulse: .8, bass: .65, pulseAge: age } });
      const rig = stage.frame(f);
      const lens = glass.frame(f);
      assert.equal(rig.uTime, lens.uTime);
      const next = rig.uTime as number;
      assert.ok(next > phase && next - phase < 2.5 / fps);
      phase = next;
      outer = (lens.uRipple as number[])[3];
      if (i > fps) assert.ok(outer > .1);
    }
    assert.ok(phase > 1);
    for (let i = 0; i < 40; i++) {
      const paused = frame({ isPlaying: false, dt: 1 / 12 });
      assert.equal(stage.frame(paused).uTime, phase);
      const lens = glass.frame(paused);
      assert.equal(lens.uTime, phase);
      outer = (lens.uRipple as number[])[3];
    }
    assert.ok(outer < .001);
  }
});

test('each full player projects its own light across the viewport while tracking the disc', () => {
  const disc = { x: 445, y: 408, r: 195 };
  const wide = frame({ width: 2048, height: 940, disc });
  for (const [index, effect] of (['escenario', 'waveform', 'refraccion'] as const).entries()) {
    const light = new StageLightsModel(false, effect).frame(wide);
    assert.equal(light.uScene, index);
    assert.deepEqual(light.uRes, [2048, 940]);
    assert.deepEqual(light.uDisc, [445, 408]);
    assert.equal(light.uDiscR, 195);
  }
  assert.equal(new StageLightsModel(true).frame(wide).uScene, 0);
});

test('a new note can light the stage without changing volume or the beat', () => {
  for (let zone = 0; zone < 4; zone++) {
    const model = new StageLightsModel(false);
    const bands = new Float32Array(SPECTRUM_BANDS);
    bands[zone * 16] = .75;
    const f = frame({ bands });
    assert.deepEqual(model.frame(f).uAccents, [0, 0, 0, 0]);
    // Move one peak without changing either the sum or the zone average.
    bands[zone * 16] = 0;
    bands[zone * 16 + 9] = .75;
    for (let i = 0; i < 8; i++) model.frame(f);
    const accents = model.frame(f).uAccents as number[];
    assert.ok(accents[zone] > .4);
    assert.ok(accents.every((value, i) => i === zone || value === 0));
    for (let i = 0; i < 240; i++) model.frame(f);
    assert.ok((model.frame(f).uAccents as number[])[zone] < .01);
  }
});

test('spectral drift freezes on pause and a new track starts without stale accents', () => {
  const model = new StageLightsModel(false, 'escenario', 3);
  model.frame(frame());
  const bands = new Float32Array(SPECTRUM_BANDS).fill(.8, 0, 16);
  const f = frame({ bands });
  for (let i = 0; i < 12; i++) model.frame(f);
  const flow = [...model.frame(f).uFlow as number[]];
  assert.ok(flow[0] > 3);
  for (let i = 0; i < 30; i++) model.frame(frame({ isPlaying: false }));
  model.resetSpectrum();
  bands.fill(.85);
  const next = model.frame(f);
  assert.deepEqual(next.uAccents, [0, 0, 0, 0]);
  assert.deepEqual(next.uFlow, flow);
});

test('a busy register leaves room for a stronger accent and returns to darkness', () => {
  for (const fps of [30, 60, 120]) {
    const stage = new StageLightsModel(false);
    const bands = new Float32Array(SPECTRUM_BANDS);
    const f = frame({ dt: 1 / fps, bands });
    const read = () => (stage.frame(f).uAccents as number[])[2];
    let peak = 0;
    for (let i = 0; i < fps * 4; i++) {
      bands.fill(Math.floor(8 * i / fps) % 2 ? .54 : .41, 32, 48);
      const value = read();
      if (i >= 3 * fps) peak = Math.max(peak, value);
    }
    bands.fill(.97, 32, 48);
    let attack = 0;
    for (let i = 0; i < fps * .15; i++) attack = read();
    assert.ok(attack > peak + .25);
    bands.fill(0);
    for (let i = 0; i < fps; i++) read();
    assert.ok(read() < .01);
  }
});

test('stage changes direction, crosses the cover and disperses outside without jumping', () => {
  for (const fps of [30, 60, 120]) {
    const model = new StageLightsModel(false);
    const bands = new Float32Array(SPECTRUM_BANDS);
    const f = frame({ dt: 1 / fps, bands, signal: { ...quiet, level: .8, mid: .6, swell: .75 } });
    let inside = false, outside = false, clockwise = false, reverse = false;
    let previous = 0;
    for (let i = 0; i < 80 * fps; i++) {
      bands.fill(Math.floor(i / fps * 10) % 2);
      const [x, y] = model.phrase.position;
      const u = model.frame(f);
      const next = (u.uAccents as number[])[0];
      assert.ok(Math.abs(next - previous) <= 3.501 / fps);
      previous = next;
      const [a, b] = u.uSweep as number[];
      assert.ok(Math.hypot(x-a, y-b) < 3 / fps);
      const radius = Math.hypot(a,b);
      inside ||= radius < .38;
      outside ||= radius > 1.3 && model.phrase.optics[1] > .5;
      clockwise ||= x*b - y*a > .001;
      reverse ||= x*b - y*a < -.001;
    }
    assert.ok(inside && outside && clockwise && reverse);
    const pos = [...model.phrase.position];
    model.frame(frame({ isPlaying: false }));
    assert.deepEqual(model.phrase.position, pos);
  }
});

test('rapid drum hits merge into fewer strong swells and the last light fades', () => {
  for (const fps of [30, 60, 120]) {
    const model = new StageLightsModel(false);
    let events = 0, last = 0, max = 0;
    for (let i = 0; i < fps * 12; i++) {
      const age = (i / fps) % .25;
      const u = model.frame(frame({dt: 1/fps, signal: {...quiet, pulseAge: age, pulse: 1, level: .8}}));
      const light = (u.uPhrase as number[])[0];
      if (last < .5 && light >= .5) events++;
      max = Math.max(max, light);
      last = light;
    }
    assert.ok(events >= 5 && events <= 10);
    assert.ok(max > .88);
    for (let i = 0; i < fps * 4; i++) model.frame(frame({dt: 1/fps}));
    assert.ok(model.phrase.light.every(v => v < .001));
  }
});

test('glass shares its curved reflection with the backdrop and pools fast beats', () => {
  for (const fps of [30, 60, 120]) {
    const room = new StageLightsModel(false, 'refraccion', 4.11);
    const disc = new DiscFxModel('glass', false, room.glassLight);
    const bands = new Float32Array(SPECTRUM_BANDS);
    let rises = 0, previous = 0, max = 0;
    for (let i = 0; i < fps * 16; i++) {
      const age = (i / fps) % .25;
      bands.fill(age < .12 ? .9 : .2);
      const f = frame({dt: 1 / fps, bands, signal: {...quiet, pulseAge: age, pulse: 1, level: .8}});
      const bg = room.frame(f);
      const wave = [...bg.uGlassWave as number[]];
      const lens = disc.frame(f);
      assert.equal(lens.uGlassPoint, bg.uGlassPoint);
      assert.equal(lens.uGlassOptics, bg.uGlassOptics);
      assert.deepEqual(lens.uGlassWave, wave);
      if (wave[0] >= .5 && previous < .5) rises++;
      previous = wave[0];
      max = Math.max(max, previous);
    }
    assert.ok(rises >= 3 && rises <= 12, String(rises));
    assert.ok(max > .85);
    const point = [...room.glassLight!.position];
    for (let i = 0; i < 48; i++) room.frame(frame({isPlaying: false, dt: 1/12}));
    assert.deepEqual(room.glassLight!.position, point);
    assert.ok(room.glassLight!.wave.every(v => v < .001));
  }
});

test('glass steers on the beat and the outer rim follows the inner impulse', () => {
  for (const fps of [30, 60, 120]) {
    const room = new StageLightsModel(false, 'refraccion', 4.11);
    const disc = new DiscFxModel('glass', false, room.glassLight);
    const dt = 1 / fps;
    assert.deepEqual(room.frame(frame({ dt })).uGlassGesture, [0, 0, 0, 0]);
    let inner = 0, outer = 0, innerPeak = 0, outerPeak = 0;
    for (let i = 0; i < fps / 2; i++) {
      const f = frame({ dt, signal: { ...quiet, pulseAge: i * dt, bass: 1, pulse: 1 } });
      const g = room.frame(f).uGlassGesture as number[];
      assert.equal(disc.frame(f).uGlassGesture, g);
      if (g[0] > inner) { inner = g[0]; innerPeak = i; }
      if (g[1] > outer) { outer = g[1]; outerPeak = i; }
    }
    // A gentle breath, not a hit: visible, inner ring leading the outer.
    assert.ok(inner > .12 && inner < .45 && outer > .06 && innerPeak < outerPeak, `${inner} ${outer}`);
    assert.ok(room.glassLight!.gesture[2] > .08);
    for (let i = 0; i < fps * 4; i++) room.frame(frame({ dt, isPlaying: false }));
    assert.ok(room.glassLight!.gesture.every(v => Math.abs(v) < .001));
  }
});

/** A drum loop: kick on 1 and 3, snare on 2 and 4, hats on the eighths, a held chord. */
function drumLoop(bpm: number, seconds: number, rate = 16000, offset = .2): Float32Array {
  const out = new Float32Array(Math.round(seconds * rate));
  const period = 60 / bpm;
  let seed = 7;
  const noise = () => ((seed = (seed * 1664525 + 1013904223) >>> 0) / 2147483648) - 1;
  for (let i = 0; i < out.length; i++) {
    const t = i / rate;
    let v = .05 * Math.sin(2 * Math.PI * 220 * t) + .04 * Math.sin(2 * Math.PI * 277 * t);
    const since = t - offset;
    if (since >= 0) {
      const beat = Math.floor(since / period);
      const bt = since - beat * period;
      if (beat % 2 === 0) v += .8 * Math.exp(-bt * 12) * Math.sin(2 * Math.PI * (50 + 90 * Math.exp(-bt * 30)) * bt);
      else v += .35 * Math.exp(-bt * 20) * noise();
      const ht = since % (period / 2);
      v += .08 * Math.exp(-ht * 80) * noise();
    }
    out[i] = v;
  }
  return out;
}

test('the rhythm grid finds the tempo, lands on the hits and marks the kick bar', async () => {
  for (const bpm of [96, 124, 150]) {
    const rhythm = (await analyseRhythm(drumLoop(bpm, 30), 16000))!;
    assert.ok(Math.abs(rhythm.tempo - bpm) < 2.5, `${bpm} read as ${rhythm.tempo}`);
    const period = 60 / bpm;
    let worst = 0;
    for (const time of rhythm.beats) {
      if (time < 2 || time > 28) continue;
      const k = (time - .2) / period;
      worst = Math.max(worst, Math.abs(k - Math.round(k)) * period);
    }
    assert.ok(worst < .035, `${bpm}: a beat sits ${Math.round(worst * 1000)} ms off`);
    // Downbeats fall on kicks: an even beat of the loop.
    const downbeats = Array.from(rhythm.beats).filter((_, i) => rhythm.bar[i] === 0 && rhythm.beats[i] > 2);
    for (const time of downbeats) assert.equal(Math.round((time - .2) / period) % 2, 0);
    assert.ok(rhythm.steady[Math.floor(rhythm.beats.length / 2)] > .5);
  }
});

test('a held chord with no drums is read as having no pulse', async () => {
  const rate = 16000;
  const pad = new Float32Array(rate * 20);
  let seed = 11;
  const noise = () => ((seed = (seed * 1664525 + 1013904223) >>> 0) / 4294967296) - .5;
  for (let i = 0; i < pad.length; i++) {
    const t = i / rate;
    // One swelling tone over a soft noise bed. (Two close sines would beat
    // against the analysis hop and alias into a fake pulse.)
    pad[i] = .1 * Math.sin(2 * Math.PI * 196 * t) * (1 + .3 * Math.sin(t * .7)) + .01 * noise();
  }
  const rhythm = await analyseRhythm(pad, rate);
  assert.ok(!rhythm || rhythm.steady.every(v => v < .3));
});

test('playback position maps onto beat, phase and bar', () => {
  const rhythm = {
    tempo: 120,
    beats: Float32Array.from([1, 1.5, 2, 2.5, 3]),
    bar: Uint8Array.from([0, 1, 2, 3, 0]),
    strength: new Float32Array(5).fill(1),
    steady: new Float32Array(5).fill(1),
    lift: Float32Array.from([.1, .2, .3, .4, .5]),
    register: new Float32Array(15).fill(1 / 3),
  };
  const at = beatAt(rhythm, 1.625);
  assert.equal(at.index, 1);
  assert.ok(Math.abs(at.phase - .25) < 1e-6 && Math.abs(at.period - .5) < 1e-6);
  assert.equal(at.bar, 1);
  assert.equal(beatAt(rhythm, .5).index, -1);
  // After the last beat the song is ending: no pulse is reported.
  assert.equal(beatAt(rhythm, 3.2).steady, 0);
});

test('with a grid, the glass turns once per bar, on the downbeat, and not on the live detector', () => {
  const room = new StageLightsModel(false, 'refraccion', 2);
  const rhythm = {
    tempo: 120,
    beats: Float32Array.from({ length: 40 }, (_, i) => i * .5),
    bar: Uint8Array.from({ length: 40 }, (_, i) => i % 4),
    strength: new Float32Array(40).fill(1),
    steady: new Float32Array(40).fill(1),
    lift: new Float32Array(40).fill(.8),
    register: new Float32Array(120).fill(1 / 3),
  };
  const dt = 1 / 60;
  const steps: number[] = [];
  let last = room.glassLight!.turn[0];
  let wasMoving = false;
  for (let i = 0; i < 60 * 12; i++) {
    const t = i * dt;
    // The live detector fires off the beat; the grid must win.
    const live = { ...quiet, pulse: 1, bass: 1, level: .8, pulseAge: (t + .21) % .37 };
    room.frame(frame({ dt, time: t, signal: live, beat: beatAt(rhythm, t) }));
    const turn = room.glassLight!.turn[0];
    // A move starts when the lens leaves rest.
    const moving = Math.abs(turn - last) > 1e-4;
    if (moving && !wasMoving) steps.push(t);
    wasMoving = moving;
    last = turn;
  }
  assert.ok(steps.length >= 4 && steps.length <= 7, `${steps.length} moves in 12 s`);
  for (const t of steps.slice(1)) {
    const offBar = Math.abs(t / 2 - Math.round(t / 2)) * 2;
    assert.ok(offBar < .05, `the glass moved ${Math.round(offBar * 1000)} ms off the downbeat`);
  }
});
