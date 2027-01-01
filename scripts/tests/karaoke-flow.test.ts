import assert from 'node:assert/strict';
import { test } from 'node:test';
import { leadTimes, lyricFlowAt, lyricRoles } from '../../web/src/karaoke/lyricFlow';
import type { KaraokeLine } from '../../web/src/karaoke/karaokeLyrics';

const line = (begin: number, end: number): KaraokeLine => ({ id: `${begin}`, begin, end, words: [] }) as KaraokeLine;
const song = [line(12_000, 15_000), line(15_020, 18_000), line(19_000, 22_000), line(40_000, 43_000)];
const DURATION = 60_000;
const leads = leadTimes(song);
const at = (time: number) => lyricFlowAt(song, leads, time, DURATION);
const roleOf = (time: number, index: number) =>
  lyricRoles(song, at(time), time).find(entry => entry.index === index)?.role ?? null;

test('every line is in the lead before it is sung, and they never swap order', () => {
  leads.forEach((lead, index) => {
    assert.ok(lead < song[index].begin, `line ${index} arrives late`);
    if (index) assert.ok(lead > leads[index - 1]);
  });
});

test('after a breath the next line comes up early; without one it waits for the last moment', () => {
  assert.ok(leads[2] >= song[1].end && leads[2] <= song[1].end + 400);
  assert.ok(song[1].begin - leads[1] <= 150);
});

test('long silences belong to the world and give the screen back before the voice', () => {
  assert.equal(at(3_000).solo, 'intro');
  assert.equal(at(30_000).solo, 'break');
  assert.equal(at(38_100).solo, null);
  assert.equal(at(50_000).solo, 'outro');
  assert.equal(roleOf(38_100, 3), 'lead');
  assert.equal(roleOf(30_000, 3), 'waiting');
  assert.ok(at(37_990).soloProgress > 0.99);
  assert.ok(at(23_000).soloProgress < 0.02);
});

test('a song that starts singing right away shows its first line from the beginning', () => {
  const early = [line(2_500, 5_000), line(5_400, 8_000)];
  const flow = lyricFlowAt(early, leadTimes(early), 0, DURATION);
  assert.equal(flow.lead, 0);
  assert.equal(flow.solo, null);
});

test('a line takes each role in order as the song plays', () => {
  const seen: string[] = [];
  for (let time = 0; time < DURATION; time += 20) {
    const role = roleOf(time, 2);
    if (role && role !== seen.at(-1)) seen.push(role);
  }
  assert.deepEqual(seen, ['waiting', 'next', 'lead', 'leaving']);
});

test('two voices at once: the first one finishes above the lead', () => {
  const duet = [line(1_000, 6_000), line(4_000, 8_000)];
  const times = leadTimes(duet);
  const roles = (time: number) => lyricRoles(duet, lyricFlowAt(duet, times, time, DURATION), time);
  assert.equal(roles(5_000).find(entry => entry.index === 0)?.role, 'echo');
  assert.equal(roles(6_100).find(entry => entry.index === 0)?.role, 'leaving');
});

test('a song without lyrics has nothing on stage', () => {
  const flow = lyricFlowAt([], leadTimes([]), 5_000, DURATION);
  assert.equal(flow.solo, null);
  assert.deepEqual(lyricRoles([], flow, 5_000), []);
});
