import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
    buildYouTubeQuery, isTopicChannel, pickYouTubeMatch, scoreYouTubeCandidate, splitArtists,
} from '../../src/services/youtube/youtubeMatch';

const target = { title: 'Tití Me Preguntó', artist: 'Bad Bunny', durationMs: 243_000 };
const song = (title: string, uploader: string, durationMs: number, url = `https://youtube.com/watch?v=${title.length}${durationMs}`) =>
    ({ url, title, uploader, durationMs });

test('accepts the album track within the duration window', () => {
    assert.ok(scoreYouTubeCandidate(target, song('Tití Me Preguntó', 'Bad Bunny', 244_000)) >= 60);
});

test('rejects a video whose length shows an intro or outro', () => {
    assert.equal(scoreYouTubeCandidate(target, song('Tití Me Preguntó (Video Oficial)', 'Bad Bunny', 252_000)), 0);
});

test('rejects live takes, remixes and sped-up edits unless asked for', () => {
    assert.equal(scoreYouTubeCandidate(target, song('Tití Me Preguntó (En Vivo)', 'Bad Bunny', 243_500)), 0);
    assert.equal(scoreYouTubeCandidate(target, song('Tití Me Preguntó - Sped Up', 'Bad Bunny', 242_000)), 0);
    const remixTarget = { ...target, title: 'Tití Me Preguntó (Remix)' };
    assert.ok(scoreYouTubeCandidate(remixTarget, song('Tití Me Preguntó (Remix)', 'Bad Bunny', 243_000)) >= 60);
});

test('rejects another artist singing the same title', () => {
    assert.equal(scoreYouTubeCandidate(target, song('Tití Me Preguntó', 'Karaoke Hits', 243_000)), 0);
});

test('matches any credited artist and ignores feat. in the catalog title', () => {
    const duet = { title: 'Me Porto Bonito (feat. Chencho Corleone)', artist: 'Bad Bunny, Chencho Corleone', durationMs: 178_000 };
    assert.ok(scoreYouTubeCandidate(duet, song('Me Porto Bonito', 'Chencho Corleone - Topic', 178_400)) >= 60);
    assert.equal(buildYouTubeQuery(duet), 'Bad Bunny Me Porto Bonito');
});

test('video results only count from auto-generated Topic channels', () => {
    const candidates = [
        song('Tití Me Preguntó', 'BadBunnyFan', 243_000, 'fan'),
        song('Tití Me Preguntó', 'Bad Bunny - Topic', 243_200, 'topic'),
    ];
    assert.equal(pickYouTubeMatch(target, candidates, { requireTopicChannel: true })?.url, 'topic');
    assert.ok(isTopicChannel('Bad Bunny - Topic'));
    assert.ok(!isTopicChannel('Bad Bunny'));
});

test('picks the closest duration among equal titles', () => {
    const candidates = [song('Tití Me Preguntó', 'Bad Bunny', 245_500, 'far'), song('Tití Me Preguntó', 'Bad Bunny', 243_300, 'near')];
    assert.equal(pickYouTubeMatch(target, candidates)?.url, 'near');
});

test('splits credited artists', () => {
    assert.deepEqual(splitArtists('Wisin & Yandel, Romeo Santos feat. Ozuna'), ['wisin', 'yandel', 'romeo santos', 'ozuna']);
});
