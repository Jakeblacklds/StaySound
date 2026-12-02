// Just enough browser for the lyric helpers' module graph to load in Node.
const g = globalThis as Record<string, unknown>;
class Inert { addEventListener() {} removeEventListener() {} play() { return Promise.resolve(); } pause() {} }
const storage = { getItem: () => null, setItem() {}, removeItem() {} };
g.Audio ??= Inert;
g.window ??= Object.assign(g, { addEventListener() {}, removeEventListener() {}, localStorage: storage, matchMedia: () => ({ matches: false, addEventListener() {} }) });
g.localStorage ??= storage;
g.document ??= { addEventListener() {}, createElement: () => new Inert(), documentElement: { style: {} }, visibilityState: 'visible' };
g.navigator ??= { userAgent: 'node' };
