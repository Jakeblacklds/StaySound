// The desktop dot matrix (vendored OriginKit field) in one pass, driven through a kick, so its
// reaction can be measured and seen without a browser. Usage: node matrix.mjs <variant> [period]
import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
const HERE = new URL('.', import.meta.url).pathname;
const B = HERE + '.build/';
mkdirSync(B + 'out', { recursive: true });
const variant = process.argv[2] ?? 'reactor';
const period = Number(process.argv[3] ?? 500);

const source = readFileSync(HERE + '../../src/components/originkit/ui/dotmatrix.tsx', 'utf8');
const grab = name => source.match(new RegExp(`const ${name} = \`([\\s\\S]*?)\`;`))[1];
const perlin = grab('perlinFragmentShader');
const dots = grab('dotFragmentShader');
// Palette as the player wrapper builds it: secondary@E8, primary@B8, background@00.
const hex = h => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16) / 255);
const palette = [hex('#f6c27a'), hex('#f09630'), hex('#0b0a14')];
const alpha = [0xe8 / 255, 0xb8 / 255, 0];
const v3 = c => `vec3(${c.map(x => x.toFixed(4)).join(', ')})`;
const pad = (list, fill) => [...list, ...Array(10 - list.length).fill(fill)];
let perlinBody = perlin
  .replace(/#version 300 es[\s\S]*?out vec4 fragColor;\n/, '')
  .replace('void main() {', 'vec3 perlinAt(vec2 vUv) {')
  .replace('fragColor = vec4(rainbowColor, 1.0);', 'return rainbowColor;');
let glsl = dots
  .replace('uniform sampler2D uTexture;', `uniform float uFrequency;\nuniform float uPhase;\nuniform float uValue;\nuniform vec2 uDrift;\n`)
  .replace('uniform int uPaletteCount;', 'const int uPaletteCount = 3;')
  .replace('uniform vec3 uPalette[10];', `const vec3 uPalette[10] = vec3[10](${pad(palette.map(v3), 'vec3(0.0)').join(', ')});`)
  .replace('uniform float uPaletteA[10];', `const float uPaletteA[10] = float[10](${pad(alpha.map(a => a.toFixed(4)), '0.0').join(', ')});`)
  .replace('uniform int uUseGlyphAtlas;', 'const int uUseGlyphAtlas = 0;')
  .replace('uniform ivec2 uGlyphGrid;', 'const ivec2 uGlyphGrid = ivec2(0);')
  .replace('uniform int uCharCount;', 'const int uCharCount = 0;')
  .replace('out vec4 fragColor;', 'out vec4 fragColor;\n' + perlinBody)
  .replace('texture(uTexture, cellCenter / uResolution.xy).rgb', 'perlinAt(cellCenter / uResolution.xy)');
writeFileSync(B + 'matrix.glsl', glsl);

const approach = (c, t, dt, tau) => c + (t - c) * (1 - Math.exp(-dt / tau));
function synth(ms, out) {
  const beat = (ms % period) / period, kick = Math.exp(-beat * 7), hat = Math.exp(-(((ms + 250) % 250) / 250) * 9);
  const bass = 0.58 + 0.36 * kick, mid = 0.62 + 0.08 * Math.sin(ms * 0.004), treble = 0.3 + 0.35 * hat;
  return { bass, mid, treble, level: Math.min(1, bass * 0.5 + mid * 0.35 + treble * 0.15) };
}
const W = 1440 * 2, H = 900 * 2;
const s = { bass: 0, mid: 0, treble: 0, level: 0, pulse: 0, swell: 0, pulseAge: 4, calmPulse: 0 };
let baseline = 0, prevOnset = 0, phase = 0, dx = 0, dy = 0, prev = null;
const dt = 1 / 60, start = 6000 - 34, end = 6000 + period;
const report = [];
for (let ms = 0; ms <= end + 1; ms += 1000 / 60) {
  const x = synth(ms);
  s.bass = approach(s.bass, x.bass, dt, x.bass > s.bass ? 0.06 : 0.30);
  s.mid = approach(s.mid, x.mid, dt, x.mid > s.mid ? 0.07 : 0.34);
  s.treble = approach(s.treble, x.treble, dt, x.treble > s.treble ? 0.07 : 0.38);
  s.level = approach(s.level, x.level, dt, x.level > s.level ? 0.10 : 0.42);
  baseline = approach(baseline, x.bass, dt, 1.1);
  const onset = Math.min(1, Math.max(0, (Math.max(0, x.bass - baseline) - 0.012) * 4.2));
  s.pulseAge = onset > 0.28 && onset > prevOnset + 0.015 && s.pulseAge > 0.2 ? 0 : Math.min(8, s.pulseAge + dt);
  prevOnset = onset;
  s.pulse = approach(s.pulse, onset, dt, onset > s.pulse ? 0.045 : 0.38);
  s.calmPulse = approach(s.calmPulse, onset, dt, onset > s.calmPulse ? Number(process.env.UP ?? 0.22) : Number(process.env.DOWN ?? 1.1));
  s.swell = approach(s.swell, x.level, dt, x.level > s.swell ? 0.55 : 1.4);
  // What the field is handed: the reactor's signal, or the ambient one.
  const pulse = variant === 'calm' ? s.calmPulse * Number(process.env.SCALE ?? 0.5) : s.pulse;
  const react = 1;
  const warp = 1 + (s.level * 0.22 + pulse * 0.42) * react;
  phase += dt * 0.12 * warp;
  const decay = Math.exp(-dt / 6);
  dx = (dx + (s.treble - s.bass * 0.55) * 0.09 * react * dt) * decay;
  dy = (dy + (s.mid - s.bass * 0.42) * 0.075 * react * dt) * decay;
  if (ms < start) continue;
  const u = [
    `uResolution f 2 ${W} ${H}`, `uFrequency f 1 0.3`, `uPhase f 1 ${phase}`, `uValue f 1 1`,
    `uDrift f 2 ${dx} ${dy}`, `uPulse f 3 ${pulse} ${s.swell} ${process.env.NORING ? 8 : s.pulseAge}`, `uReactivity f 1 ${react}`,
    `uCellSize f 1 16.3636`, `uGamma f 1 1.6842`, `uPaletteBias f 1 0.5`, `uAudio f 4 ${s.bass} ${s.mid} ${s.treble} ${s.level}`,
  ].join('\n');
  writeFileSync(B + 'mu.txt', u + '\n');
  const out = `${B}out/matrix-${variant}-${Math.round(ms - 6000)}.raw`;
  execFileSync(B + 'glrender', [B + 'matrix.glsl', B + 'mu.txt', String(W), String(H), out], { stdio: ['ignore', 'ignore', 'pipe'] });
  const px = readFileSync(out);
  if (prev) {
    let sum = 0;
    for (let i = 1; i < px.length; i += 4 * 7) sum += Math.abs(px[i] - prev[i]);
    report.push(`${Math.round(ms - 6000)}:${(sum * 7 / (px.length / 4)).toFixed(2)}p${pulse.toFixed(2)}`);
  }
  prev = px;
}
console.log(variant, report.join(' '));
