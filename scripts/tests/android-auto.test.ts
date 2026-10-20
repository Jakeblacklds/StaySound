import assert from 'node:assert/strict';
import { test, beforeEach, afterEach, mock } from 'node:test';
import { autoQuickAccess, scoreAutoQuery, orderAutoQueue } from '../../src/services/androidAutoModel';
import { syncAndroidAutoCatalogNow } from '../../src/services/androidAutoCatalogSync';
import { playFromMediaId, playFromSearch } from '../../src/services/androidAutoService';
import { calls, reset, track, setPending, useLibraryStore, usePlayerStore, NativeModules } from './fixtures/android-auto-mocks';

beforeEach(() => { reset(); mock.timers.enable({ apis: ['setTimeout'] }); mock.method(console, 'warn', () => {}); });
afterEach(() => { mock.timers.reset(); mock.restoreAll(); });
test('home excludes removed tracks, deduplicates history, and sorts additions without mutating the library', () => {
    const tracks = [track('old', { favorite: true, dateAdded: 1 }), track('new', { dateAdded: 10 })];
    assert.deepEqual(autoQuickAccess(tracks, ['gone', 'new', 'new', 'old'], 'gone'), {
        favorites: ['old'], recent: ['new', 'old'], added: ['new', 'old'], currentTrackId: undefined,
    });
    assert.deepEqual(tracks.map(t => t.id), ['old', 'new']);
});
test('search accepts accents, punctuation and reordered words but rejects weak fragments', () => {
    assert.equal(scoreAutoQuery('zoe', 'Zoé'), 100);
    assert.ok(scoreAutoQuery('zoe luna', 'Luna', 'Zoé') > 0);
    assert.equal(scoreAutoQuery('lu', 'Luna'), 0);
    assert.equal(scoreAutoQuery('Luna desconocida', 'Luna', 'Zoé'), 0);
    assert.equal(scoreAutoQuery('  ', 'Luna'), 0);
    assert.equal(scoreAutoQuery('AC DC', 'AC/DC'), 100);
});
test('failed catalog writes are retried with an identical library', async () => {
    calls.failWrite = true;
    await syncAndroidAutoCatalogNow();
    assert.equal(calls.writes.length, 0);
    calls.failWrite = false;
    await syncAndroidAutoCatalogNow();
    assert.equal(calls.writes.length, 1);
    await syncAndroidAutoCatalogNow();
    assert.equal(calls.writes.length, 1);
});
test('car favorites, recent history and controls merge into phone state before acknowledgement', async () => {
    const library = useLibraryStore.getState();
    library.tracks = new Map([['a', track('a')], ['b', track('b', { favorite: true })]]);
    usePlayerStore.setState({ recentlyPlayed: [track('b')] });
    setPending({ revision: 7, favorites: { a: true, b: false }, recentlyPlayedIds: ['a', 'missing'], controls: { shuffleEnabled: true, repeatMode: 'one' } });
    await syncAndroidAutoCatalogNow();
    assert.equal(library.tracks.get('a').favorite, true);
    assert.equal(library.tracks.get('b').favorite, false);
    assert.deepEqual(usePlayerStore.getState().recentlyPlayed.map((t: any) => t.id), ['a', 'b']);
    assert.equal(usePlayerStore.getState().shuffleEnabled, true);
    assert.equal(calls.writes[0].playback.repeatMode, 'one');
    assert.deepEqual(calls.writes[0].quickAccess.favorites, ['a']);
    assert.deepEqual(calls.acknowledgements, [7]);
});
test('phone persistence failure retains the only durable copy of car edits', async () => {
    const id = [...useLibraryStore.getState().tracks.keys()][0];
    setPending({ revision: 8, favorites: { [id]: true } });
    calls.failPersist = true;
    await syncAndroidAutoCatalogNow();
    assert.deepEqual(calls.acknowledgements, []);
    calls.failPersist = false;
    await syncAndroidAutoCatalogNow();
    assert.deepEqual(calls.acknowledgements, [8]);
    assert.equal(useLibraryStore.getState().tracks.get(id).favorite, true);
});
test('overlapping syncs rerun after a newer car command without discarding it', async () => {
    const id = [...useLibraryStore.getState().tracks.keys()][0];
    setPending({ revision: 9, favorites: { [id]: true } });
    const original = NativeModules.StaySoundAndroidAutoCatalog.updateCatalog;
    let changed = false;
    NativeModules.StaySoundAndroidAutoCatalog.updateCatalog = async json => {
        await original(json);
        if (!changed) {
            changed = true;
            setPending({ revision: 10, favorites: { [id]: false } });
            void syncAndroidAutoCatalogNow();
        }
    };
    try {
        await syncAndroidAutoCatalogNow();
        assert.equal(useLibraryStore.getState().tracks.get(id).favorite, false);
        assert.equal(calls.writes.at(-1).tracks.find((t: any) => t.id === id).favorite, false);
        assert.deepEqual(calls.acknowledgements, [9, 10]);
    } finally { NativeModules.StaySoundAndroidAutoCatalog.updateCatalog = original; }
});
test('catalog excludes unplayable tracks and data artwork, preserves playlist order and all 1200 tracks', async () => {
    const library = useLibraryStore.getState();
    const tracks = Array.from({ length: 1200 }, (_, i) => track(`t${i}`, { artwork: 'data:image/jpeg;base64,abc' }));
    library.tracks = new Map([...tracks, track('cloud', { cloudOnly: true })].map(t => [t.id, t]));
    library.playlists.set('large', { id: 'large', name: 'Viaje', trackIds: [...tracks.map(t => t.id), 'cloud', 'missing'] });
    await syncAndroidAutoCatalogNow();
    assert.equal(calls.writes[0].tracks.length, 1200);
    assert.deepEqual(calls.writes[0].playlists[0].trackIds, tracks.map(t => t.id));
    assert.equal(calls.writes[0].tracks[0].artwork, undefined);
});
test('voice honors MIME album focus, partial playlist names and explicit title/artist constraints', async () => {
    const library = useLibraryStore.getState();
    library.tracks = new Map([['a', track('a', { title: 'Luna', trackNumber: 1 })], ['b', track('b', { title: 'Nada', trackNumber: 2 })]]);
    library.albums.set('album', { id: 'album', name: 'Reptilectric', artist: 'Zoé', tracks: ['b', 'a'] });
    library.playlists.set('trip', { id: 'trip', name: 'Viaje de noche', trackIds: ['b', 'a'] });
    assert.equal(await playFromSearch({ query: 'Reptilectric', focus: 'vnd.android.cursor.item/album' } as any), true);
    assert.deepEqual(calls.played[0].queue.map((t: any) => t.id), ['a', 'b']);
    assert.equal(await playFromSearch({ query: 'Viaje', focus: 'playlist' } as any), true);
    assert.deepEqual(calls.played[1].queue.map((t: any) => t.id), ['b', 'a']);
    assert.equal(await playFromSearch({ query: 'Luna', title: 'Luna', artist: 'Otro artista' } as any), false);
});
test('ambiguous or weak voice searches do not autoplay', async () => {
    useLibraryStore.getState().tracks = new Map([['a', track('a', { title: 'Luna azul' })], ['b', track('b', { title: 'Luna roja' })]]);
    assert.equal(await playFromSearch({ query: 'Luna' } as any), false);
    assert.equal(await playFromSearch({ query: 'lu' } as any), false);
    assert.equal(calls.played.length, 0);
});
test('fallback media IDs preserve playlist context instead of switching to the album', async () => {
    const library = useLibraryStore.getState();
    library.tracks = new Map([['a', track('a')], ['b', track('b')]]);
    library.playlists.set('trip', { id: 'trip', name: 'Viaje', trackIds: ['b', 'a'] });
    assert.equal(await playFromMediaId('ctx::playlist::trip::track::a'), true);
    assert.equal(calls.played[0].selected.id, 'a');
    assert.deepEqual(calls.played[0].queue.map((t: any) => t.id), ['b', 'a']);
});

test('native queue adoption preserves car shuffle order and rejects corrupt traversals', () => {
    const queue = [track('a'), track('b'), track('c')];
    assert.deepEqual(orderAutoQueue(queue, ['c', 'a', 'b']).map(t => t.id), ['c', 'a', 'b']);
    assert.equal(orderAutoQueue(queue, ['a', 'a', 'c']), queue);
    assert.equal(orderAutoQueue(queue, ['a', 'b', 'missing']), queue);
    assert.equal(orderAutoQueue(queue, ['a']), queue);
});
test('car playback hands its complete queue and native traversal to the mobile player', async () => {
    const library = useLibraryStore.getState();
    library.tracks = new Map([['a', track('a')], ['b', track('b')]]);
    setPending({ revision: 11, favorites: {}, playback: { currentTrackId: 'b', queueIds: ['a', 'b', 'missing'], orderedQueueIds: ['b', 'a'] } });
    await syncAndroidAutoCatalogNow();
    assert.deepEqual(calls.adopted[0][0].map((t: any) => t.id), ['a', 'b']);
    assert.deepEqual(calls.adopted[0].slice(1), ['b', ['b', 'a']]);
});
