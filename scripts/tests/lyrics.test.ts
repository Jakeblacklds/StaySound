import test, { afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { fetchLyricsFromLrclib, parseLyricsfile, parseLrclibSyncedLyrics } from '../../src/services/lrclibLookup';
import { lrclibLinesToKaraoke } from '../../src/services/lrcLibService';
import { LyricsRepository } from '../../src/services/lyricsRepository';
import { records } from './helpers/lyrics-storage';

import { musicDraft, confirmTiming, reviewReason } from '../../web/src/karaoke/musicAlignment';
import { finalizeTimedLyrics, retimeWord } from '../../web/src/karaoke/lyricsTimingEdit';

test('Music draft separates echoes and keeps accented lyrics, phrases and punctuation', () => {
    const song = musicDraft('¡Sí! ( oh oh ) — hoy\n(Una voz)\n...', 'es');
    assert.equal(song.lines.length, 2);
    assert.deepEqual(song.lines[0].words.map(w => w.text), ['¡Sí!', '(oh', 'oh)—', 'hoy']);
    assert.deepEqual(song.lines[0].words.map(w => !!w.background), [false, true, true, false]);
    assert.ok(song.lines[1].words.every(w => !w.background && w.startMs === 0 && w.endMs === 0));
});

test('Timing review is undoable and saving a correction preserves the exact time', () => {
    const song = musicDraft('Hola', 'es');
    song.alignment = 'music-ctc-sylla-v1';
    const word = song.lines[0].words[0];
    Object.assign(word, { startMs: 150, endMs: 420, timingReview: 'repeat', timingDeltaMs: 220, timingSource: 'music-sylla' });
    assert.match(reviewReason(word), /220 ms/);
    const approved = confirmTiming(song.lines, { line: 0, word: 0 });
    assert.equal(approved[0].words[0].timingReview, undefined);
    assert.equal(word.timingReview, 'repeat');
    const edited = retimeWord(word, 188, 441);
    assert.equal(edited.timingSource, 'manual');
    assert.equal(edited.timingReview, undefined);
    const saved = finalizeTimedLyrics(song, [{...song.lines[0], startMs: 188, endMs: 441, words: [edited]}]);
    assert.equal(saved.lines[0].words[0].startMs, 188);
    assert.match(saved.alignmentNotes![0], /0 por revisar/);
});

const yaml = `version: "1.0"
lines:
  - text: "Hola mundo"
    start_ms: 1200
    end_ms: 3000
    words:
      - {text: "Ho", start_ms: 1200, end_ms: 1400}
      - {text: "la ", start_ms: 1400, end_ms: 1800}
      - {text: "mundo", start_ms: 2100, end_ms: 3000}
  - text: "oh sí"
    role: background
    start_ms: 1500
    end_ms: 2400
    words:
      - {text: "oh ", start_ms: 1500, end_ms: 1900}
      - {text: "sí", start_ms: 1900, end_ms: 2400}
`;
const record = { id: 1, trackName: 'Song', artistName: 'Artist', albumName: 'Album', duration: 120,
    instrumental: false, syncedLyrics: '[00:01.20]Hola mundo', plainLyrics: 'Hola mundo', hasWordSync: true, lyricsfile: yaml };
const originalFetch = globalThis.fetch;
afterEach(() => { globalThis.fetch = originalFetch; records.clear(); });
function mockNetwork(handler: (url: string) => unknown) {
    const urls: string[] = [];
    globalThis.fetch = async input => {
        const url = String(input); urls.push(url);
        const value = handler(url);
        if (value instanceof Response) return value;
        return new Response(typeof value === 'string' ? value : JSON.stringify(value), { status: value === null ? 404 : 200 });
    };
    return urls;
}

test('Lyricsfile preserves syllables, spaces, backing vocals and native seconds', () => {
    const payload = lrclibLinesToKaraoke(parseLyricsfile(yaml)!, 'Song', 'Artist', 120)!;
    assert.deepEqual(payload.lyrics.map(word => word.w), ['Ho', 'la', 'mundo', 'oh', 'sí']);
    assert.equal(payload.lyrics[0].s, 1.2);
    assert.equal(payload.lyrics[2].e, 3);
    assert.equal(payload.lyrics[1].p, true);
    assert.equal(payload.lyrics[1].sp, true);
    assert.equal(payload.lyrics[2].p, false);
    assert.equal(payload.lyrics[3].bg, true);
    assert.deepEqual(payload.lyrics.map(word => word.n), [false, false, false, false, true]);
});

test('line fallback supports offsets, repeated timestamps and empty gap markers', () => {
    const lines = parseLrclibSyncedLyrics('[offset:100]\n[00:01][00:05]Hola\n[00:03]\n[00:07]Adiós', 10_000);
    assert.equal(lines.length, 3);
    assert.equal(lines[0].timestamp, 1100);
    assert.equal(lines[0].endtime, 3100);
    const payload = lrclibLinesToKaraoke(lines, 'Song', 'Artist')!;
    assert.ok(payload.lyrics.every(word => word.n));
});

test('malformed or line-only Lyricsfiles are ignored safely', () => {
    assert.equal(parseLyricsfile('version: "1.0"\nlines: invalid'), null);
    assert.equal(parseLyricsfile('version: "1.0"\nlines:\n - {text: Hi, start_ms: 1000}'), null);
    assert.equal(parseLyricsfile('version: "1.0"\nlines:\n - {text: Hi, start_ms: .inf, words: []}'), null);
});

test('word-only exact LRCLIB record works without syncedLyrics and uses album/duration', async () => {
    const urls = mockNetwork(() => ({ ...record, syncedLyrics: null }));
    const result = await fetchLyricsFromLrclib({ title: 'Song', artist: 'Artist', album: 'Album', durationMs: 120_000 });
    assert.ok(result?.lines[0].isWordSynced);
    assert.equal(urls.length, 1);
    assert.match(urls[0], /album_name=Album&duration=120/);
});

test('search upgrades an older exact line-only record to word timing', async () => {
    mockNetwork(url => url.includes('/get?') ? { ...record, hasWordSync: false, lyricsfile: null } : [{ ...record, id: 2 }]);
    const result = await fetchLyricsFromLrclib({ title: 'Song', artist: 'Artist', album: 'Album', durationMs: 120_000 });
    assert.ok(result?.lines[0].isWordSynced);
});

test('search rejects another artist and a different recording duration', async () => {
    mockNetwork(() => [{ ...record, artistName: 'Other person' }, { ...record, id: 2, duration: 180 }]);
    assert.equal(await fetchLyricsFromLrclib({ title: 'Song', artist: 'Artist', durationMs: 120_000 }), null);
});

test('search skips lyricless candidates instead of losing a usable line fallback', async () => {
    mockNetwork(() => [{ ...record, lyricsfile: null, syncedLyrics: null, plainLyrics: null },
        { ...record, id: 2, hasWordSync: false, lyricsfile: null }]);
    const result = await fetchLyricsFromLrclib({ title: 'Song', artist: 'Artist', durationMs: 120_000 });
    assert.ok(result?.lines.length);
});

test('Android selects LRCLIB words before Apple, caches them, and honors disabled sources', async () => {
    const urls = mockNetwork(url => url.includes('lrclib.net') ? [record] : { hits: [] });
    const options = await LyricsRepository.getAppleWordLyricsOptions('Song', 'Artist', undefined, 120, 'track', undefined, ['lrc-red', 'lrclib', 'apple']);
    assert.equal(options[0]?.sourceId, 'lrclib');
    assert.equal(options[0]?.wordLevel, true);
    assert.ok(options[0]?.payload.lyrics.some(word => !word.n));
    assert.ok(!urls.some(url => url.includes('binimum')));
    const before = urls.length;
    assert.deepEqual(await LyricsRepository.getAppleWordLyricsOptions('Song', 'Artist', undefined, 120, 'track', undefined, ['lrc-red', 'lrclib', 'apple']), JSON.parse(JSON.stringify(options)));
    assert.equal(urls.length, before);
    const disabled = await LyricsRepository.getAppleWordLyricsOptions('Song', 'Artist', undefined, 120, 'track', undefined, ['lrc-red']);
    assert.deepEqual(disabled, []);
    assert.equal(urls.filter(url => url.includes('lrclib.net')).length, 1);
});

test('Android retains uploaded LRCLIB words in the picker alongside original lrc.red TTML', async () => {
    const ttml = `<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="1s" end="3s"><span begin="1s" end="2s">Hola</span> <span begin="2s" end="3s">mundo</span></p></div></body></tt>`;
    const urls = mockNetwork(url => url.includes('lrclib.net') ? [record]
        : url.includes('/search.json') ? { hits: [{ isrc: 'USABC2600001', title: 'Song', artist: 'Artist', duration: 120 }] } : ttml);
    const options = await LyricsRepository.getAppleWordLyricsOptions('Song', 'Artist', undefined, 120, 'track', undefined, ['lrc-red', 'lrclib']);
    assert.equal(options[0]?.sourceId, 'lrc-red');
    assert.deepEqual(options[0]?.payload.lyrics.map(word => word.s), [1, 2]);
    assert.equal(options[1]?.sourceId, 'lrclib');
    assert.ok(options[1]?.payload.lyrics.some(word => !word.n));
    assert.ok(urls.some(url => url.includes('lrclib.net')));
});

const busy = () => new Response('{"statusCode":503}', { status: 503, headers: { 'Retry-After': '1' } });
const lineOnly = { ...record, id: 2, hasWordSync: false, lyricsfile: null };

test('a busy LRCLIB search is retried so an uploaded word lyric is still found', async () => {
    let attempts = 0;
    const urls = mockNetwork(url => url.includes('/get?') ? busy() : ++attempts < 3 ? busy() : [lineOnly, record]);
    const result = await fetchLyricsFromLrclib({ title: 'Song', artist: 'Artist', album: 'Album', durationMs: 120_000 });
    assert.ok(result?.lines.some(line => line.isWordSynced));
    assert.equal(urls.filter(url => url.includes('/get?')).length, 1);
    assert.equal(attempts, 3);
});

test('an LRCLIB outage is neither cached as empty nor settled on the line fallback', async () => {
    let down = true;
    mockNetwork(url => !url.includes('lrclib.net') ? { hits: [] } : down ? (url.includes('/get?') ? lineOnly : busy()) : [lineOnly, record]);
    const lookup = () => LyricsRepository.getAppleWordLyricsOptions('Song', 'Artist', 'Album', 120, 'track', undefined, ['lrclib']);
    assert.deepEqual(await lookup(), []);
    assert.equal((await LyricsRepository.getLrcLibLyrics('Song', 'Artist', 120, 'track', 'Album'))?.lyrics[0].n, true);
    assert.equal(await LyricsRepository.getCachedLrcLibLyrics('Song', 'Artist', 'track'), null);
    down = false;
    const options = await lookup();
    assert.equal(options[0]?.sourceId, 'lrclib');
    assert.equal(options[0]?.wordLevel, true);
});

test('a line lyric cached before an upload gives way to its word timing', async () => {
    mockNetwork(() => [lineOnly]);
    await LyricsRepository.getLrcLibLyrics('Song', 'Artist', 120, 'track');
    assert.ok((await LyricsRepository.getCachedLrcLibLyrics('Song', 'Artist', 'track'))?.lyrics[0].n);
    mockNetwork(() => [lineOnly, record]);
    const options = await LyricsRepository.getAppleWordLyricsOptions('Song', 'Artist', undefined, 120, 'track', undefined, ['lrclib']);
    assert.equal(options[0]?.wordLevel, true);
    assert.ok((await LyricsRepository.getCachedLrcLibLyrics('Song', 'Artist', 'track'))?.lyrics.some(word => !word.n));
});

test('Android line fallback remains available and plain text is not falsely timed', async () => {
    mockNetwork(() => [{ ...record, hasWordSync: false, lyricsfile: null }]);
    assert.deepEqual(await LyricsRepository.getAppleWordLyricsOptions('Song', 'Artist', undefined, 120, 'track', undefined, ['lrclib']), []);
    const fallback = await LyricsRepository.getLrcLibLyrics('Song', 'Artist', 120, 'track');
    assert.equal(fallback?.lyrics[0].w, 'Hola mundo');
    assert.equal(fallback?.lyrics[0].n, true);
    records.clear();
    mockNetwork(() => [{ ...record, hasWordSync: false, lyricsfile: null, syncedLyrics: null }]);
    assert.equal(await LyricsRepository.getLrcLibLyrics('Song', 'Artist', 120, 'track'), null);
});

const herTitle = 'her (feat. Leon Leiden & Macario Martínez)';
const herArtist = 'JVKE, Leon Leiden, Macario Martínez';
const herUpload = { ...record, id: 37198524, trackName: 'her (feat. Leon Leiden & Macario Martinez)',
    artistName: 'JVKE', albumName: 'her (feat. Leon Leiden & Macario Martinez)', duration: 186 };
const herLineEntry = { ...record, id: 37883078, trackName: herTitle, artistName: 'JVKE; Leon Leiden; Macario Martínez',
    albumName: herTitle, duration: 187, hasWordSync: false, lyricsfile: null };

test('her: Android full artist credits discover the contribution filed under JVKE', async () => {
    const urls = mockNetwork(url => {
        if (url.includes('/get?')) return herLineEntry;
        return new URL(url).searchParams.get('artist_name') === 'JVKE' ? [herUpload] : [herLineEntry];
    });
    const result = await fetchLyricsFromLrclib({ title: herTitle, artist: herArtist, album: herTitle, durationMs: 186669 });
    assert.ok(result?.lines[0].isWordSynced);
    assert.equal(urls.length, 3);
    assert.equal(new URL(urls[2]).searchParams.get('artist_name'), 'JVKE');
    assert.equal(new URL(urls[2]).searchParams.get('track_name'), herTitle);
});

test('her: short file title uses featured credits from the album without accepting another remix', async () => {
    const urls = mockNetwork(url => url.includes('/get?') ? null : new URL(url).searchParams.get('track_name') === herTitle
        ? [{ ...herUpload, id: 2, trackName: 'her (feat. OXYGEN)' }, herUpload] : []);
    const result = await fetchLyricsFromLrclib({ title: 'her', artist: herArtist, album: herTitle, durationMs: 186669 });
    assert.ok(result?.lines[0].isWordSynced);
    assert.equal(new URL(urls[urls.length - 1]).searchParams.get('track_name'), herTitle);
});

test('her: primary artist fallback still rejects a different lead artist or recording duration', async () => {
    mockNetwork(url => new URL(url).searchParams.get('artist_name') === 'JVKE'
        ? [{ ...herUpload, artistName: 'Macario Martínez' }, { ...herUpload, id: 2, duration: 128 }] : []);
    assert.equal(await fetchLyricsFromLrclib({ title: herTitle, artist: herArtist, durationMs: 186669 }), null);
});

test('multi-artist search does not make a fallback request when word lyrics already match', async () => {
    const urls = mockNetwork(() => [{ ...herUpload, artistName: herArtist }]);
    const result = await fetchLyricsFromLrclib({ title: herTitle, artist: herArtist, durationMs: 186669 });
    assert.ok(result?.lines[0].isWordSynced);
    assert.equal(urls.length, 1);
});

test('Android upgrade ignores old cached her line lyrics and promotes the uploaded word version', async () => {
    const oldLine = { meta: { song: herTitle, artist: herArtist, total_duration: 187 },
        lyrics: [{ w: 'Hola mundo', s: 1.2, e: 3, n: true }] };
    records.set('lrc-lib-track-cache-v2-her-track', JSON.stringify(oldLine));
    records.set('apple-word-track-cache-v4-her-track', JSON.stringify({ options: [], attemptedSources: ['lrclib'], savedAt: Date.now() }));
    const urls = mockNetwork(url => {
        if (url.includes('/get?')) return herLineEntry;
        return new URL(url).searchParams.get('artist_name') === 'JVKE' ? [herUpload] : [herLineEntry];
    });
    const options = await LyricsRepository.getAppleWordLyricsOptions(herTitle, herArtist, herTitle, 186.669, 'her-track', undefined, ['lrclib']);
    assert.equal(options[0]?.sourceId, 'lrclib');
    assert.ok(options[0]?.wordLevel);
    assert.ok(options[0]?.payload.lyrics.some(word => !word.n));
    assert.equal(urls.length, 3);
});

test('Spanish draft passes exact spelling proposals, without inventing timings', () => {
    const song = musicDraft('En mi casa hay música', 'auto');
    const words = song.lines[0].words;
    assert.deepEqual(words[2].syllables?.map(s => s.text), ['ca', 'sa']);
    assert.deepEqual(words[4].syllables?.map(s => s.text), ['mú', 'si', 'ca']);
    assert.ok(words.every(w => !w.syllabic && w.syllables?.every(s => !s.startMs && !s.endMs)));
});

import { canonicalPhrases, missingLeadLines } from '../../web/src/karaoke/candidateLyrics';

test('mixed TTML lines keep the lead and old incomplete drafts can be recovered safely', () => {
    const source = {
        id: 'fixture', source: 'Fixture', syncKind: 'word' as const, preview: '', lineCount: 4,
        lines: [
            { text: [{ text: 'Llega la noche' }], background: true, backgroundText: [{ text: '(sí)' }] },
            { text: [{ text: 'La luz se va' }] },
            { text: [{ text: 'Eco' }], background: true },
            { text: [{ text: 'Otra voz' }], background: true, backgroundText: [{ text: '(ya)' }] },
        ],
    };
    const text = 'Llega la noche\nLa luz se va\nOtra voz';
    assert.equal(canonicalPhrases(source).map(line => line.text).join('\n'), text);
    const saved = { ...musicDraft('La luz se va', 'es', source.source), alignment: 'music-ctc-sylla-v1' };
    assert.deepEqual(missingLeadLines(saved, [source]), { count: 2, text });
    assert.equal(missingLeadLines({ ...saved, textSource: 'Other' }, [source]), null);
    assert.equal(missingLeadLines({ ...saved, lines: musicDraft('Mi propia letra', 'es').lines }, [source]), null);
    assert.equal(missingLeadLines({ ...saved, lines: musicDraft(text, 'es').lines }, [source]), null);
});
