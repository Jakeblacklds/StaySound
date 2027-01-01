import test from 'node:test';
import assert from 'node:assert/strict';
import { buildRowSweep, sweepableWords } from '../../web/src/karaoke/lineSweep';
import { SmoothClock } from '../../web/src/karaoke/smoothClock';

const row = [
  { begin: 1000, end: 1300, left: 0, right: 200 },
  { begin: 1300, end: 1420, left: 225, right: 300 },
  { begin: 1440, end: 1900, left: 325, right: 600 },
  { begin: 2700, end: 3000, left: 625, right: 800 },
];
const FEATHER = 90;
const sweep = buildRowSweep(row, FEATHER);

test('the light never stops, jumps or goes back between sung words', () => {
  let previous = sweep.at(1000).head;
  let previousStep = -1;
  for (let time = 1004; time <= 1900; time += 4) {
    const { head } = sweep.at(time);
    const step = head - previous;
    assert.ok(step > 0.05, `moving at ${time}`);
    if (previousStep >= 0) assert.ok(Math.abs(step - previousStep) < 0.6, `no speed jump at ${time}`);
    previous = head;
    previousStep = step;
  }
});

test('the light is on each word when it is sung', () => {
  for (const word of row) {
    assert.ok(Math.abs(sweep.at(word.begin).head - word.left) < 1);
    const middle = sweep.at((word.begin + word.end) / 2).head;
    assert.ok(middle > word.left && middle < word.right);
  }
});

test('its edge spans two words when legato and waits outside after a pause', () => {
  const crossing = sweep.at(1290);
  assert.ok(crossing.head - crossing.trail < 200 && crossing.head + crossing.lead > 225);
  const waiting = sweep.at(2300);
  assert.ok(waiting.head + waiting.lead <= 625.01);
});

test('a finished row is fully lit and an unsung one fully dark', () => {
  const done = sweep.at(3300);
  assert.ok(done.head - done.trail >= 800 - 0.01);
  const before = sweep.at(500);
  assert.ok(before.head + before.lead <= 0.01);
});

test('overlapping or zero-length timings stay finite and ordered', () => {
  const messy = buildRowSweep([
    { begin: 0, end: 500, left: 0, right: 50 },
    { begin: 300, end: 300, left: 60, right: 90 },
    { begin: 300, end: 700, left: 100, right: 160 },
  ], 40);
  let previous = -Infinity;
  for (let time = -300; time < 1200; time += 5) {
    const { head, lead } = messy.at(time);
    assert.ok(Number.isFinite(head) && Number.isFinite(lead) && head >= previous - 1e-6);
    previous = head;
  }
});

test('a line-synced lyric is read word by word inside its own time', () => {
  const words = sweepableWords({ id: 'l', begin: 0, end: 9000, words: [
    { id: 'w', text: 'Hola mi amor', begin: 0, end: 9000, background: false },
  ] });
  assert.deepEqual(words.map(word => word.text), ['Hola', 'mi', 'amor']);
  assert.ok(words[2].end < 2000 && words[1].begin === words[0].end);
});

test('the clock turns stepped media time into even motion', () => {
  const clock = new SmoothClock();
  let previous = clock.read(0, true, 0);
  for (let now = 16; now < 3000; now += 16) {
    const media = Math.floor(now / 40) * 40;
    const value = clock.read(media, true, now);
    if (now > 200) assert.ok(value - previous > 12 && value - previous < 20);
    assert.ok(Math.abs(value - now) < 45);
    previous = value;
  }
  assert.equal(clock.read(9000, true, 3010), 9000);
  assert.equal(clock.read(9000, false, 3400), 9000);
});
