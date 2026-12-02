export const calls = { writes: [] as any[], acknowledgements: [] as number[], played: [] as any[], resumes: 0, adopted: [] as any[], failWrite: false, failPersist: false };
export let pending: any = { revision: 0, favorites: {} };
let library: any;
let player: any;
let sequence = 0;
function store(get: () => any) {
    return {
        getState: get,
        setState: (patch: any) => Object.assign(get(), patch),
        persist: {
            hasHydrated: () => true, rehydrate: async () => {},
            getOptions: () => ({ name: 'test', version: 1, partialize: (state: any) => state,
                storage: { setItem: async () => { if (calls.failPersist) throw new Error('disk full'); } } }),
        },
    };
}
export const useLibraryStore = store(() => library);
export const usePlayerStore = store(() => player);
export const NativeModules = { StaySoundAndroidAutoCatalog: {
    updateCatalog: async (json: string) => {
        if (calls.failWrite) throw new Error('write failed');
        calls.writes.push(JSON.parse(json));
    },
    getAutoState: async () => JSON.stringify(pending),
    acknowledgeAutoState: async (revision: number) => {
        calls.acknowledgements.push(revision);
        if (revision === pending.revision) pending = { revision, favorites: {} };
    },
} };
export const Platform = { OS: 'android' };
export const generateArtistId = (name: string) => name;
export const isTrackPlayable = (track: any) => !track.cloudOnly && !track.uri.startsWith('spotify:');
export function setPending(value: any) { pending = value; }
export function track(id: string, patch: any = {}) {
    return { id, uri: `file:///music/${id}.flac`, title: id, artist: 'Zoé', album: 'Reptilectric', duration: 120000, dateAdded: 1, ...patch };
}
export function reset() {
    sequence++;
    Object.assign(calls, { writes: [], acknowledgements: [], played: [], resumes: 0, adopted: [], failWrite: false, failPersist: false });
    pending = { revision: 0, favorites: {} };
    library = {
        _hasHydrated: true, tracks: new Map([[`seed-${sequence}`, track(`seed-${sequence}`)]]),
        albums: new Map(), artists: new Map(), playlists: new Map(),
        toggleFavorite: (id: string) => { const t = library.tracks.get(id); library.tracks.set(id, { ...t, favorite: !t.favorite }); },
    };
    player = { recentlyPlayed: [], queue: [], position: 0, shuffleEnabled: false, repeatMode: 'off', currentTrack: null,
        play: async (selected: any, queue: any[]) => calls.played.push({ selected, queue }),
        resume: async () => { calls.resumes++; },
        adoptAndroidAutoQueue: (...args: any[]) => calls.adopted.push(args),
    };
}
