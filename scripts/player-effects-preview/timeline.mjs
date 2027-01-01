// Drives the real StageLightsModel through a sectioned synthetic song, logs its state, renders frames.
import { execFileSync } from 'node:child_process';
import { writeFileSync } from 'node:fs';
const B = new URL('./.build/', import.meta.url).pathname;
const OUT = process.argv[2];
const seedOffset = Number(process.argv[3] ?? 3.3);
const renderEvery = Number(process.argv[4] ?? 1000);
const { StageLightsModel, effectTint, SPECTRUM_BANDS } = await import(B + 'js/effectModels.js');
const approach = (c, t, dt, tau) => c + (t - c) * (1 - Math.exp(-dt / tau));
const avg = (b, a, z) => { let s = 0; for (let i = a; i < z; i++) s += b[i]; return s / (z - a); };
// Sections: pad (0-8s), verse 100bpm (8-20), drop 128bpm (20-32), breakdown pad (32-40), drop again (40-48)
function section(t) {
  if (t < 8) return { name: 'pad', bpm: 0, drums: 0 };
  if (t < 20) return { name: 'verse', bpm: 100, drums: .6 };
  if (t < 32) return { name: 'drop', bpm: 128, drums: 1 };
  if (t < 40) return { name: 'break', bpm: 0, drums: 0 };
  return { name: 'drop2', bpm: 128, drums: 1 };
}
const chords = [0.30, 0.46, 0.38, 0.55];
function bandsAt(t, out) {
  const s = section(t);
  const period = s.bpm ? 60 / s.bpm : 1e9;
  const beat = (t % period) / period;
  const kick = s.drums * Math.exp(-beat * 8);
  const snareOn = Math.floor(t / period) % 2 === 1;
  const snare = s.drums * (snareOn ? Math.exp(-beat * 10) : 0);
  const hat = s.drums * Math.exp(-(((t / period * 2) % 1)) * 9);
  const chord = chords[Math.floor(t / 2) % 4];
  const voice = .35 + .25 * Math.max(0, Math.sin(t * 1.7)) * (s.name === 'pad' ? .5 : 1);
  for (let i = 0; i < out.length; i++) {
    const f = i / (out.length - 1);
    const low = Math.exp(-f * 7) * (0.30 + 0.55 * kick);
    const pad = Math.exp(-(((f - chord) / 0.07) ** 2)) * 0.6 + Math.exp(-(((f - chord - .12) / 0.05) ** 2)) * .45;
    const vox = Math.exp(-(((f - 0.6) / 0.1) ** 2)) * voice;
    const sn = Math.exp(-(((f - 0.55) / 0.25) ** 2)) * snare * .6;
    const air = Math.exp(-(((f - 0.88) / 0.1) ** 2)) * (0.15 + 0.45 * hat);
    out[i] = Math.min(1, Math.max(low, pad, vox, sn, air) + .02 * Math.sin(i * 3.1 + t * 11));
  }
}
const W = 720, H = 450, dpr = 1;
const disc = { x: 189, y: 186, r: 86 };
const model = new StageLightsModel(false, 'escenario', seedOffset);
const bands = new Float32Array(SPECTRUM_BANDS);
const signal = { bass: 0, mid: 0, treble: 0, level: 0, pulse: 0, swell: 0, pulseAge: 4 };
let baseline = 0, prevOnset = 0;
const dt = 1 / 60; const log = [];
let nextShot = 0;
for (let ms = 0; ms <= 48000; ms += 1000 / 60) {
  const t = ms / 1000;
  bandsAt(t, bands);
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
  const u = model.frame({ width: W, height: H, unit: dpr, time: t, dt, disc, signal, bands, isPlaying: true, tint: effectTint('#f09630'), tint2: effectTint('#d8506a') });
  const ph = model.phrase;
  log.push([t.toFixed(3), section(t).name, signal.pulseAge === 0 ? 1 : 0, u.uTime.toFixed(3), u.uPulse.toFixed(3), u.uLevel.toFixed(3), ...u.uAccents.map(v => v.toFixed(3)), ...u.uPhrase.map(v => v.toFixed(3)), ...u.uFlow.map(v => v.toFixed(3)), ...ph.position.map(v => v.toFixed(3)), ph.optics[0].toFixed(3), u.uOpen.toFixed(2)].join(','));
  if (renderEvery > 0 && ms >= nextShot) {
    nextShot += renderEvery;
    let text = '';
    for (const [key, value] of Object.entries(u)) {
      const v = typeof value === 'number' ? [value] : Array.from(value);
      text += `${key} f ${v.length} ${v.join(' ')}\n`;
    }
    writeFileSync(`${OUT}/u.txt`, text);
    execFileSync(`${B}glrender`, [B + 'stage.glsl', `${OUT}/u.txt`, String(W), String(H), `${OUT}/f-${String(Math.round(t * 10)).padStart(4, '0')}.raw`], { stdio: ['ignore', 'ignore', 'pipe'] });
  }
}
writeFileSync(`${OUT}/log.csv`, 't,section,onset,phase,pulse,level,a0,a1,a2,a3,l0,l1,l2,l3,fx,fy,px,py,tilt,open\n' + log.join('\n'));
