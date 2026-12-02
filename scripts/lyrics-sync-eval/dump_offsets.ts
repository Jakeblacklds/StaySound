// Writes the editor's detected voice-offs and onsets per song, for Python experiments.
// node .build/dump_offsets.mjs <DATA> <ids...>
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { detectVocalBoundaries } from '../../web/src/karaoke/vocalBoundaries';
const [data, ...songs] = process.argv.slice(2);
mkdirSync(`${data}/boundaries`, { recursive: true });
for (const id of songs) {
  const buffer = readFileSync(`${data}/pcm/${id}.f32`);
  const { onsets, offsets } = await detectVocalBoundaries(new Float32Array(buffer.buffer, buffer.byteOffset, buffer.byteLength / 4));
  writeFileSync(`${data}/boundaries/${id}.json`, JSON.stringify({ onsets: [...onsets], offsets: [...offsets] }));
}
