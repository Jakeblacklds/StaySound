import test from 'node:test';
import assert from 'node:assert/strict';

// The desktop player without a network: every provider fails, only disk answers.
const disk = new Map<string, any>();
const asyncRequest = (result: unknown) => {
  const request: any = { result };
  queueMicrotask(() => request.onsuccess?.());
  return request;
};
const objectStore = {
  get: (key: string) => asyncRequest(structuredClone(disk.get(key))),
  put: (entry: any) => { disk.set(entry.trackKey, structuredClone(entry)); return asyncRequest(null); },
  count: () => asyncRequest(disk.size),
  getAllKeys: () => asyncRequest([...disk.keys()]),
};
const database = {
  transaction: () => {
    const transaction: any = { objectStore: () => objectStore };
    setTimeout(() => transaction.oncomplete?.(), 0);
    return transaction;
  },
};
let found: any[] = [];
let asked: string[] = [];
const globals = globalThis as any;
globals.window = globalThis;
globals.addEventListener ??= () => {};
globals.removeEventListener ??= () => {};
const settings = new Map<string, string>();
Object.defineProperty(globalThis, 'localStorage', { value: {
  getItem: (key: string) => settings.get(key) ?? null,
  setItem: (key: string, value: string) => { settings.set(key, value); },
} });
globals.__TAURI_INTERNALS__ = { invoke: () => Promise.reject(new Error('offline')) };
globals.indexedDB = { open: () => asyncRequest(database) };
globals.fetch = () => Promise.reject(new TypeError('offline'));
globals.customElements = {
  get: () => ({ fetchLyricsFromBiniLyrics: async (title: string) => { asked.push(title); return found[0] ?? null; } }),
};

const track = (title: string) => ({ id: title, title, artist: 'Artista', album: '', duration: 1000 }) as any;
const line = (text: string) => ({ text: [{ text, timestamp: 10, endtime: 90 }], timestamp: 10, endtime: 90 });
const wordLine = { ...line('Hola'), isWordSynced: true };
const save = (title: string, syncKind: string, lines: any[]) => disk.set(`artista::${title.toLowerCase()}`, {
  trackKey: `artista::${title.toLowerCase()}`, fetchedAt: 1, selectedId: 'guardada',
  candidates: [{ id: 'guardada', source: 'Guardada', syncKind, lineCount: 1, preview: '', lines }],
});
const makeElement = () => ({ isConnected: true, isLoading: true, fetchAbortController: new AbortController() }) as any;
const wait = (ms: number) => new Promise(resolve => setTimeout(resolve, ms));

test('offline, saved letters show whatever their sync and stay saved', async () => {
  const { lyricsSourcesStore: store } = await import('../../web/src/library/lyricsSources');
  for (const [kind, lines] of [['word', [wordLine]], ['line', [line('Hola')]], ['plain', [line('Hola')]]] as const) {
    save(kind, kind, lines as any[]);
    const element = makeElement();
    store.attach(element, track(kind));
    await wait(60);
    assert.equal(element.lyrics?.length, 1, kind);
    assert.equal(element.isLoading, false);
    assert.equal(element.fetchAbortController.signal.aborted, true);
    assert.equal(store.getState().status, 'ready');
    assert.equal(disk.get(`artista::${kind}`).candidates.length, 1);

    // The element's own chain lands late with nothing and clears the letter.
    element.lyrics = undefined;
    await wait(300);
    assert.equal(element.lyrics?.length, 1, `${kind} restored`);
    store.detach(element);
  }
});

test('online, a word-synced result replaces a saved line-synced one', async () => {
  const { lyricsSourcesStore: store } = await import('../../web/src/library/lyricsSources');
  save('mejora', 'line', [line('Hola')]);
  found = [{ source: 'BiniLyrics', lines: [wordLine] }];
  const element = makeElement();
  store.attach(element, track('mejora'));
  await wait(60);
  assert.equal(element.lyricsSource, 'BiniLyrics');
  assert.equal(disk.get('artista::mejora').selectedId, 'binilyrics');
  assert.equal(disk.get('artista::mejora').candidates.length, 2);
  store.detach(element);
});

test('desktop keeps more than the old 80 letters', async () => {
  const { writeCachedLyrics } = await import('../../web/src/storage/webLyricsCache');
  for (let i = 0; i < 100; i += 1) {
    await writeCachedLyrics({ trackKey: `k${i}`, fetchedAt: i, selectedId: null, candidates: [] });
  }
  assert.ok(disk.has('k0') && disk.has('k99'));
});

const local = (title: string) => ({ ...track(title), nativePath: `/Music/${title}.flac` });
const timing = { startMs: 0, betweenMs: 1, offlineMs: 40 };

test('the library download saves what is missing and respects what is saved', async () => {
  const { LyricsLibrarySync } = await import('../../web/src/library/lyricsLibrarySync');
  disk.clear(); asked = [];
  found = [{ source: 'BiniLyrics', lines: [wordLine] }];
  save('ya', 'line', [line('Mía')]);
  const sync = new LyricsLibrarySync(timing);
  sync.setLibrary([local('ya'), local('nueva'), local('Nueva'), local('otra'), track('streaming')]);
  await wait(150);
  assert.deepEqual(asked, ['nueva', 'otra']);
  assert.equal(disk.get('artista::ya').selectedId, 'guardada');
  assert.equal(disk.get('artista::otra').selectedId, 'binilyrics');
  assert.deepEqual(sync.getState(), { enabled: true, status: 'idle', total: 3, saved: 3, missing: 0 });
});

test('a dropped network is not recorded as "no lyrics" and resumes by itself', async () => {
  const { LyricsLibrarySync } = await import('../../web/src/library/lyricsLibrarySync');
  disk.clear(); asked = []; found = [];
  const sync = new LyricsLibrarySync(timing);
  sync.setLibrary(['a', 'b', 'c', 'd'].map(local));
  await wait(30);
  assert.deepEqual(asked, ['a', 'b', 'c']);
  assert.equal(sync.getState().status, 'offline');
  assert.equal(sync.getState().missing, 0);
  found = [{ source: 'BiniLyrics', lines: [wordLine] }];
  await wait(200);
  assert.equal(sync.getState().saved, 4);
});

test('songs nobody has are remembered, and turning it off stops the search', async () => {
  const { LyricsLibrarySync } = await import('../../web/src/library/lyricsLibrarySync');
  disk.clear(); asked = []; found = [];
  globals.fetch = async () => ({ ok: true, status: 200, headers: new Headers(), json: async () => [], text: async () => '' });
  const sync = new LyricsLibrarySync({ ...timing, betweenMs: 60 });
  sync.setLibrary([local('nadie'), local('despues')]);
  await wait(30);
  assert.equal(sync.getState().missing, 1);
  sync.setEnabled(false);
  await wait(120);
  assert.deepEqual(asked, ['nadie']);
  assert.equal(sync.getState().status, 'idle');
  assert.equal(new LyricsLibrarySync(timing).getState().enabled, false);
});
