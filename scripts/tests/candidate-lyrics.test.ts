import test from 'node:test';
import assert from 'node:assert/strict';
import { candidateIsEditable, candidateToGeneratedLyrics } from '../../web/src/karaoke/candidateLyrics';
import { buildLyricsfile } from '../../web/src/karaoke/lyricsfile';
import { parseLyricsfile } from '../../src/services/lrclibLookup';
import type { EngineLine } from '../../web/src/library/lyricsSources';

// Shaped like LRCLIB's word-timed Lyricsfile after parsing: "Ho"+"la " is one word.
const lrclibLines: EngineLine[] = [{
  timestamp: 1200,
  endtime: 3000,
  isWordSynced: true,
  text: [
    { text: 'Ho', part: true, timestamp: 1200, endtime: 1400 },
    { text: 'la ', part: false, timestamp: 1400, endtime: 1800 },
    { text: 'mundo', part: false, timestamp: 2100, endtime: 3000 },
  ],
  background: true,
  backgroundText: [
    { text: 'oh ', part: false, timestamp: 1500, endtime: 1900 },
    { text: 'sí', part: false, timestamp: 1900, endtime: 2400 },
  ],
}, {
  timestamp: 4000,
  endtime: 5200,
  isWordSynced: true,
  // Apple-style: spaces carried by `part: false` alone, no trailing spaces.
  text: [
    { text: 'te', part: false, timestamp: 4000, endtime: 4300 },
    { text: 'quie', part: true, timestamp: 4300, endtime: 4700 },
    { text: 'ro', part: false, timestamp: 4700, endtime: 5200 },
  ],
}];

test('downloaded word-timed letter becomes an editable local letter', () => {
  const lyrics = candidateToGeneratedLyrics({ source: 'LRCLIB', syncKind: 'word', lines: lrclibLines });
  assert.ok(lyrics);
  assert.equal(lyrics.textSource, 'LRCLIB');
  assert.equal(lyrics.language, 'es');

  const [first, second] = lyrics.lines;
  assert.equal(first.text, 'Hola mundo (oh sí)');
  assert.deepEqual(first.words.map(word => [word.text, word.startMs, word.endMs, !!word.background]), [
    ['Hola', 1200, 1800, false],
    ['mundo', 2100, 3000, false],
    ['oh', 1500, 1900, true],
    ['sí', 1900, 2400, true],
  ]);
  // Source syllables are kept as a hand split so the fill stays the same.
  assert.equal(first.words[0].syllabic, true);
  assert.deepEqual(first.words[0].syllables?.map(piece => piece.text), ['Ho', 'la']);
  assert.equal(first.words[1].syllables, undefined);

  assert.equal(second.text, 'te quiero');
  assert.deepEqual(second.words.map(word => word.text), ['te', 'quiero']);
});

test('every word and syllable sits inside its line, as the desktop validator demands', () => {
  const messy: EngineLine[] = [{
    timestamp: 1000,
    endtime: 1500, // shorter than its words
    isWordSynced: true,
    text: [
      { text: 'a', part: true, timestamp: 900, endtime: 1300 },
      { text: 'b', part: false, timestamp: 1100, endtime: 1100 },
    ],
  }];
  const lyrics = candidateToGeneratedLyrics({ source: 'x', syncKind: 'word', lines: messy })!;
  for (const line of lyrics.lines) {
    assert.ok(line.endMs > line.startMs);
    for (const word of line.words) {
      assert.ok(word.endMs > word.startMs);
      assert.ok(word.startMs >= line.startMs && word.endMs <= line.endMs);
      for (const piece of word.syllables ?? []) {
        assert.ok(piece.endMs > piece.startMs);
        assert.ok(piece.startMs >= word.startMs && piece.endMs <= word.endMs);
      }
    }
  }
});

test('line-synced and plain letters are not offered for editing', () => {
  const lineOnly: EngineLine[] = [{ timestamp: 0, endtime: 1000, isWordSynced: false, text: [{ text: 'hola', timestamp: 0, endtime: 1000 }] }];
  assert.equal(candidateIsEditable({ syncKind: 'line', lines: lineOnly }), false);
  assert.equal(candidateToGeneratedLyrics({ source: 'x', syncKind: 'line', lines: lineOnly }), null);
});

test('an edited copy publishes back to LRCLIB with words and coros intact', () => {
  const lyrics = candidateToGeneratedLyrics({ source: 'LRCLIB', syncKind: 'word', lines: lrclibLines })!;
  const yaml = buildLyricsfile(lyrics, { title: 'Song', artist: 'Artist', album: 'Album', durationMs: 120_000 });
  assert.match(yaml, /language: "es"/);
  const reread = parseLyricsfile(yaml, 120_000)!;
  assert.equal(reread.length, 2);
  assert.equal(reread[0].backgroundText?.length, 2);
  assert.deepEqual(reread[0].text.map(piece => piece.text.trim()), ['Ho', 'la', 'mundo']);
});
