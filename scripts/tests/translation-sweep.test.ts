import test from 'node:test';
import assert from 'node:assert/strict';
import {
  ECHO_LAG_MS, letterWeight, sweepGlow, sweepProgress, voiceProgress, type VoiceLine,
} from '../../web/src/library/translationSweep';

// Same line as Android's TranslationSweepTest: four quick words, a breath, a held note.
const words: [string, number, number][] = [
  ['Questions', 0, 500], ['of', 500, 700], ['science,', 700, 1300],
  ['science', 1800, 2300], ['and', 2300, 2500], ['progress', 2500, 4500],
];
const line: VoiceLine = {
  startMs: 0, endMs: 4500,
  parts: words.map(([text, startMs, endMs]) => ({ startMs, endMs, weight: letterWeight(text) })),
};

test('nothing is lit before the voice and everything once it is sung', () => {
  assert.equal(sweepProgress(line, -500), 0);
  assert.equal(sweepProgress(line, ECHO_LAG_MS), 0);
  assert.equal(sweepProgress(line, 4600 + ECHO_LAG_MS), 1);
});

test('the sweep holds still while the singer breathes', () => {
  assert.equal(sweepProgress(line, 1350 + ECHO_LAG_MS), sweepProgress(line, 1750 + ECHO_LAG_MS));
  assert.ok(sweepProgress(line, 2000 + ECHO_LAG_MS) > sweepProgress(line, 1750 + ECHO_LAG_MS));
});

test('it follows the letters sung, not the clock', () => {
  assert.ok(Math.abs(voiceProgress(line, 1300) - 18 / 36) < 1e-9);
});

test('the head burns while the voice moves and cools on a held note', () => {
  assert.ok(sweepGlow(line, 600 + ECHO_LAG_MS) > 0.6);
  assert.ok(sweepGlow(line, 1600 + ECHO_LAG_MS) < 0.05);
  assert.ok(sweepGlow(line, 4000 + ECHO_LAG_MS) < sweepGlow(line, 600 + ECHO_LAG_MS) * 0.5);
  assert.equal(sweepGlow(line, 5000), 0);
});

test('line-timed lyrics sweep with the clock', () => {
  const flat: VoiceLine = { startMs: 1000, endMs: 3000, parts: [{ startMs: 1000, endMs: 1000, weight: 5 }] };
  assert.ok(Math.abs(voiceProgress(flat, 2000) - 0.5) < 1e-9);
});
