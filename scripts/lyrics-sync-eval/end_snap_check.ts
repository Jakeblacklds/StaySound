// Would snapping line-final word ends to detected voice-offs help?
// node .build/end_snap_check.mjs <DATA> <tag> <ids...>
import { readFileSync } from 'node:fs';
import { detectVocalBoundaries, nearestBoundary } from '../../web/src/karaoke/vocalBoundaries';
const [data, tag, ...songs] = process.argv.slice(2);
const stat = (xs: number[]) => { const a = xs.map(Math.abs).sort((p, q) => p - q); return `median ${a[Math.floor(a.length / 2)]} p90 ${a[Math.floor(0.9 * (a.length - 1))]} <100 ${Math.round(100 * a.filter(x => x < 100).length / a.length)}% <200 ${Math.round(100 * a.filter(x => x < 200).length / a.length)}%`; };
const norm = (t: string) => t.normalize('NFKD').replace(/[̀-ͯ]/g, '').toLowerCase().replace(/[^\p{L}\p{N}']/gu, '');
const base: number[] = []; const snapped: Record<number, number[]> = { 200: [], 400: [], 700: [] };
for (const id of songs) {
  const buffer = readFileSync(`${data}/pcm/${id}.f32`);
  const { offsets } = await detectVocalBoundaries(new Float32Array(buffer.buffer, buffer.byteOffset, buffer.byteLength / 4));
  const ref = JSON.parse(readFileSync(`${data}/refs/${id}.json`, 'utf8')).lyrics;
  const ours = JSON.parse(readFileSync(`${data}/runs/${tag}/${id}/exp.json`, 'utf8')).lines;
  // Pair each reference line end (before a pause) with our line whose last word matches and is nearest in time.
  for (const [index, line] of ref.entries()) {
    const syl = line.syllabus ?? []; const next = ref[index + 1]; const last = syl.at(-1);
    if (!last || !next || next.time - (last.time + last.duration) < 400) continue;
    const end = last.time + last.duration;
    const lastText = norm(line.text.split(/\s+/).at(-1) ?? '');
    const candidates = ours.map((l: any) => l.words.at(-1)).filter((w: any) => w && norm(w.text) === lastText && Math.abs(w.startMs - last.time) < 3000);
    if (!candidates.length) continue;
    const word = candidates.reduce((a: any, b: any) => (Math.abs(a.endMs - end) < Math.abs(b.endMs - end) ? a : b));
    base.push(word.endMs - end);
    for (const radius of [200, 400, 700]) {
      // Only ever extend: a held note can outlast the aligner, not the reverse.
      const near = nearestBoundary(offsets, word.endMs, radius);
      const value = near !== null && near > word.startMs + 80 ? near : word.endMs;
      snapped[radius].push(value - end);
    }
  }
}
console.log(`${tag} ends  n ${base.length}  ${stat(base)}`);
for (const radius of [200, 400, 700]) console.log(`snap ±${radius}       ${stat(snapped[radius])}`);
