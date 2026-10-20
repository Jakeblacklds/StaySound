// Drives the real effect models with a synthetic song and renders their shaders off-browser.
import { execFileSync } from 'node:child_process';
import { writeFileSync } from 'node:fs';
const S = new URL('./.build/', import.meta.url).pathname;
const { StageLightsModel, DiscFxModel, discFxMargin, effectTint, SPECTRUM_BANDS } = await import(S + 'js/effectModels.js');

const approach = (c, t, dt, tau) => c + (t - c) * (1 - Math.exp(-dt / tau));
function synthBands(ms, out, period = 500) {
  const beat = (ms % period) / period, kick = Math.exp(-beat * 7), hat = Math.exp(-(((ms + 250) % 250) / 250) * 9);
  for (let i = 0; i < out.length; i++) {
    const f = i / (out.length - 1);
    const low = Math.exp(-f * 7) * (0.58 + 0.36 * kick);
    const mid = Math.exp(-(((f - 0.42) / 0.22) ** 2)) * (0.62 + 0.14 * Math.sin(ms * 0.004 + i * 0.5));
    const air = Math.exp(-(((f - 0.85) / 0.14) ** 2)) * (0.3 + 0.35 * hat);
    out[i] = Math.min(1, Math.max(low, mid, air));
  }
}
const avg = (b, a, z) => { let s = 0; for (let i = a; i < z; i++) s += b[i]; return s / (z - a); };

function run(name, W, H, unit, disc, makeModel, frameOf, captures, playing = true, period = 500) {
  const model = makeModel();
  const bands = new Float32Array(SPECTRUM_BANDS);
  const signal = { bass: 0, mid: 0, treble: 0, level: 0, pulse: 0, swell: 0, pulseAge: 4 };
  let baseline = 0, prevOnset = 0, ambient = 0;
  const dt = 1 / 60;
  for (let ms = 0; ms <= Math.max(...Object.keys(captures).map(Number)) + 10; ms += 1000 / 60) {
    if (playing) synthBands(ms, bands, period); else bands.fill(0);
    const s = { bass: avg(bands, 0, 13), mid: avg(bands, 19, 41), treble: avg(bands, 49, 61) };
    s.level = Math.min(1, s.bass * 0.5 + s.mid * 0.35 + s.treble * 0.15);
    signal.bass = approach(signal.bass, s.bass, dt, s.bass > signal.bass ? 0.06 : 0.30);
    signal.mid = approach(signal.mid, s.mid, dt, s.mid > signal.mid ? 0.07 : 0.34);
    signal.treble = approach(signal.treble, s.treble, dt, s.treble > signal.treble ? 0.07 : 0.38);
    signal.level = approach(signal.level, s.level, dt, s.level > signal.level ? 0.10 : 0.42);
    baseline = approach(baseline, s.bass, dt, 1.1);
    const onset = Math.min(1, Math.max(0, (Math.max(0, s.bass - baseline) - 0.012) * 4.2));
    signal.pulseAge = onset > 0.28 && onset > prevOnset + 0.015 && signal.pulseAge > 0.2 ? 0 : Math.min(8, signal.pulseAge + dt);
    prevOnset = onset;
    signal.pulse = approach(signal.pulse, onset, dt, onset > signal.pulse ? 0.045 : 0.38);
    signal.swell = approach(signal.swell, s.level, dt, s.level > signal.swell ? 0.55 : 1.4);
    ambient = approach(ambient, onset, dt, onset > ambient ? 0.3 : 0.9);
    const heard = name.startsWith('glass') ? signal : { ...signal, pulse: ambient };
    const uniforms = frameOf(model, { width: W, height: H, unit, time: ms / 1000, dt, disc, signal: heard, bands, isPlaying: playing, tint: effectTint('#f09630'), tint2: effectTint('#d8506a') });
    const label = Object.entries(captures).find(([at]) => Math.abs(Number(at) - ms) < 8)?.[1];
    if (!label) continue;
    let text = '';
    for (const [key, value] of Object.entries(uniforms)) {
      if (value instanceof Float32Array) text += `${key} a ${value.length} ${Array.from(value).join(' ')}\n`;
      else { const v = typeof value === 'number' ? [value] : Array.from(value); text += `${key} f ${v.length} ${v.join(' ')}\n`; }
    }
    if (name.includes('glass')) text += `uCover t ${S}cover.raw 512 512\n`;
    writeFileSync(`${S}u.txt`, text);
    const shader = name.startsWith('stage') ? 'stage.glsl' : 'disc.glsl';
    try { execFileSync(`${S}glrender`, [S + shader, `${S}u.txt`, String(W), String(H), `${S}out/${name}-${label}.raw`], { stdio: ['ignore', 'inherit', 'pipe'] }); }
    catch (error) { console.error(String(error.stderr)); process.exit(1); }
    writeFileSync(`${S}out/${name}-${label}.size`, `${W} ${H}`);
    if (label === 'hit') console.log(name, 'pulse', signal.pulse.toFixed(2), 'bass', signal.bass.toFixed(2), 'level', signal.level.toFixed(2));
  }
}

const shots = { 6000: 'pre', 6083: 'hit', 6300: 'rest' };
const dpr = 2;
// Full player in a 1440x900 window: stage canvas covers the overlay; the disc is 343px.
const D = 343, discFull = { x: 378 * dpr, y: 372 * dpr, r: (D / 2) * dpr };
run('stage-full', 1440 * dpr, 900 * dpr, dpr, discFull, () => new StageLightsModel(false), (m, f) => m.frame(f), shots);
for (const mode of ['ring', 'glass']) {
  const margin = discFxMargin(mode, false);
  const size = Math.round((D + 2 * (margin.px + margin.ratio * D)) * dpr);
  run(`${mode}-full`, size, size, dpr, { x: size / 2, y: size / 2, r: (D / 2) * dpr }, () => new DiscFxModel(mode, false), (m, f) => m.frame(f, mode === 'glass', [1, 1]), mode === 'glass' ? { 6400: 'pre', 6483: 'hit', 6700: 'rest', 7150: 'wake' } : shots, true, mode === 'glass' ? 800 : 500);
}
const glassSize = Math.round(D * (1 + 2 * discFxMargin('glass', false).ratio) * dpr);
run('glass-nocover-full', glassSize, glassSize, dpr, { x: glassSize / 2, y: glassSize / 2, r: (D / 2) * dpr }, () => new DiscFxModel('glass', false), (m, f) => m.frame(f, false, [1, 1]), { 6083: 'hit' });
run('ring-paused-full', 878, 878, dpr, { x: 439, y: 439, r: (D / 2) * dpr }, () => new DiscFxModel('ring', false), (m, f) => m.frame(f, false, [1, 1]), { 2000: 'hit' }, false);
// The bar: 150px tall, a 64px disc 37px in from the left.
const d = 64;
run('stage-bar', 560 * dpr, 150 * dpr, dpr, { x: 69 * dpr, y: 75 * dpr, r: 32 * dpr }, () => new StageLightsModel(true), (m, f) => m.frame(f), shots);
for (const mode of ['ring', 'glass', 'matrix']) {
  const margin = discFxMargin(mode, true);
  const size = Math.round((d + 2 * (margin.px + margin.ratio * d)) * dpr);
  run(`${mode}-bar`, size, size, dpr, { x: size / 2, y: size / 2, r: 32 * dpr }, () => new DiscFxModel(mode, true), (m, f) => m.frame(f, mode === 'glass', [1, 1]), mode === 'glass' ? { 6400: 'pre', 6483: 'hit', 6700: 'rest', 7150: 'wake' } : shots, true, mode === 'glass' ? 800 : 500);
}
