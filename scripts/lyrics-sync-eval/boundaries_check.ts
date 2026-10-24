// Scores web/src/karaoke/vocalBoundaries.ts against Apple word timings.
// node .build/boundaries_check.mjs <DATA dir> <song ids...>
import { readFileSync } from 'node:fs';
import { detectVocalBoundaries, nearestBoundary } from '../../web/src/karaoke/vocalBoundaries';

const [data, ...songs] = process.argv.slice(2);
const pct = (xs: boolean[]) => Math.round((100 * xs.filter(Boolean).length) / Math.max(1, xs.length));
const median = (xs: number[]) => { const s = [...xs].sort((a, b) => a - b); return s.length ? s[Math.floor(s.length / 2)] : NaN; };
const r50: boolean[] = [], r100: boolean[] = [], end100: boolean[] = [], end200: boolean[] = [];
const endDist: number[] = [];
let onsetCount = 0, seconds = 0;
for (const id of songs) {
  const buffer = readFileSync(`${data}/pcm/${id}.f32`);
  const samples = new Float32Array(buffer.buffer, buffer.byteOffset, buffer.byteLength / 4);
  const started = Date.now();
  const { onsets, offsets } = await detectVocalBoundaries(samples);
  const elapsed = Date.now() - started;
  onsetCount += onsets.length; seconds += samples.length / 16000;
  const lines = JSON.parse(readFileSync(`${data}/refs/${id}.json`, 'utf8')).lyrics;
  let words = 0;
  for (const [index, line] of lines.entries()) {
    const syllables = line.syllabus ?? [];
    let wordStart = true;
    for (const piece of syllables) {
      if (wordStart) {
        const near = nearestBoundary(onsets, piece.time, 100);
        r100.push(near !== null); r50.push(near !== null && Math.abs(near - piece.time) <= 50);
        words += 1;
      }
      wordStart = piece.text.endsWith(' ');
    }
    const next = lines[index + 1];
    const last = syllables.at(-1);
    if (last && next && next.time - (last.time + last.duration) >= 400) {
      const end = last.time + last.duration;
      const near = nearestBoundary(offsets, end, 600);
      if (near !== null) endDist.push(Math.abs(near - end));
      end100.push(near !== null && Math.abs(near - end) <= 100);
      end200.push(near !== null && Math.abs(near - end) <= 200);
    }
  }
  console.log(`${id}: ${onsets.length} onsets, ${offsets.length} offsets, ${words} ref words, ${elapsed} ms`);
}
console.log(`onsets/s ${(onsetCount / seconds).toFixed(1)}  start recall ±50 ${pct(r50)}%  ±100 ${pct(r100)}%`);
console.log(`line-end recall ±100 ${pct(end100)}%  ±200 ${pct(end200)}%  median distance ${median(endDist)} ms (n ${end100.length})`);
