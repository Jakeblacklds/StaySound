/**
 * "Buscar que conoce tu gusto": sections built from what the listener actually plays and
 * what the Tidal mirrors already expose (similar artists, artist catalogs with release dates,
 * similar albums, editorial playlists). No premium endpoints; downloads go through Soulseek.
 *
 * Each section resolves on its own so rows appear as they arrive and one failing mirror only
 * hides its own row. A day's result is cached so entering Buscar twice shows the same thing.
 */
import { getTidalArtistDetail, getTidalSimilarAlbums, getTidalSimilarArtists, searchTidal, searchTidalArtists, searchTidalPlaylists } from '../tidal';
import type { TidalAlbum, TidalArtist, TidalPlaylist, TidalTrack } from '../../types/audio';
import { usePlayerStore } from '../../stores/playerStore';
import { useOnboardingStore } from '../../stores/onboardingStore';
import { isHiddenArtist, libraryArtistKeys, primaryArtist, topArtists } from './tasteProfile';
import { balancedShuffle } from '../shuffle';

export type DiscoverEntity = {
    kind: 'artist' | 'album' | 'playlist' | 'mix';
    id: string;
    title: string;
    subtitle: string;
    artwork: string;
};

export type DiscoverSection =
    | { key: string; title: string; subtitle: string; kind: 'tracks'; tracks: TidalTrack[] }
    | { key: string; title: string; subtitle: string; kind: 'rail'; entities: DiscoverEntity[] };

/** A mix's songs, kept apart so the rail stays light and the mix opens in place. */
export type DiscoverMix = { id: string; title: string; tracks: TidalTrack[] };

export type DiscoverResult = { sections: DiscoverSection[]; mixes: DiscoverMix[]; day: string };

const DAY_MS = 24 * 60 * 60 * 1000;
const today = () => new Date().toISOString().slice(0, 10);
const keyOf = (name: string) => name.trim().toLocaleLowerCase();

/** Day-stable pseudo-random, so a mix doesn't reshuffle every time Buscar opens. */
function seededRng(seed: string) {
    let h = 2166136261;
    for (const c of seed) { h ^= c.codePointAt(0)!; h = Math.imul(h, 16777619); }
    let a = h >>> 0 || 1;
    return () => {
        a = (a + 0x6D2B79F5) | 0;
        let t = Math.imul(a ^ (a >>> 15), 1 | a);
        t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
}

const artistIds = new Map<string, TidalArtist | null>();
async function resolveArtist(name: string): Promise<TidalArtist | null> {
    const key = keyOf(name);
    if (artistIds.has(key)) return artistIds.get(key)!;
    const picked = useOnboardingStore.getState().tasteArtists.find(artist => keyOf(artist.name) === key);
    if (picked) {
        const artist = { id: picked.id, name: picked.name, artworkUrl: picked.artworkUrl };
        artistIds.set(key, artist); return artist;
    }
    const found = (await searchTidalArtists(name).catch(() => [])).find(artist => keyOf(artist.name) === key)
        ?? (await searchTidalArtists(name).catch(() => []))[0] ?? null;
    artistIds.set(key, found);
    return found;
}

/** No more than two songs in a row by the same artist. */
function spreadArtists(tracks: TidalTrack[]): TidalTrack[] {
    const pool = [...tracks];
    const out: TidalTrack[] = [];
    while (pool.length) {
        const recent = out.slice(-2).map(track => keyOf(primaryArtist(track.artist)));
        const index = pool.findIndex(track => !(recent.length === 2 && recent.every(name => name === keyOf(primaryArtist(track.artist)))));
        out.push(...pool.splice(index < 0 ? 0 : index, 1));
    }
    return out;
}

function uniqueTracks(tracks: TidalTrack[], exclude = new Set<number>()) {
    const seen = new Set(exclude);
    return tracks.filter(track => !seen.has(track.id) && seen.add(track.id));
}

function releasedAgo(date: string | undefined): number | null {
    if (!date) return null;
    const time = Date.parse(date);
    return Number.isFinite(time) ? Math.floor((Date.now() - time) / DAY_MS) : null;
}

function agoLabel(days: number) {
    if (days <= 0) return 'Hoy';
    if (days === 1) return 'Ayer';
    if (days < 7) return `Hace ${days} días`;
    const weeks = Math.round(days / 7);
    return weeks === 1 ? 'Hace 1 semana' : `Hace ${weeks} semanas`;
}

function albumKind(album: TidalAlbum) {
    const type = (album.type ?? '').toUpperCase();
    if (type === 'SINGLE' || (album.numberOfTracks ?? 0) <= 3) return 'Sencillo';
    if (type === 'EP') return 'EP';
    return 'Álbum';
}

// ── sections ──────────────────────────────────────────

async function similarArtistsSection(seeds: TidalArtist[]): Promise<DiscoverSection | null> {
    const owned = libraryArtistKeys();
    const seedKeys = new Set(seeds.map(seed => keyOf(seed.name)));
    const tally = new Map<string, { artist: TidalArtist; because: string; score: number }>();
    const lists = await Promise.allSettled(seeds.slice(0, 5).map(seed => getTidalSimilarArtists(seed.id)));
    lists.forEach((list, index) => {
        if (list.status !== 'fulfilled') return;
        list.value.slice(0, 12).forEach((artist, rank) => {
            const key = keyOf(artist.name);
            if (owned.has(key) || seedKeys.has(key) || isHiddenArtist(artist.name)) return;
            const previous = tally.get(key);
            const score = (previous?.score ?? 0) + (12 - rank) * (5 - index);
            tally.set(key, { artist, because: previous?.because ?? seeds[index].name, score });
        });
    });
    const picks = Array.from(tally.values()).sort((a, b) => b.score - a.score).slice(0, 10);
    if (!picks.length) return null;
    return {
        key: 'similarArtists', kind: 'rail', title: 'Artistas que te pueden gustar', subtitle: 'Parecidos a los que más escuchas',
        entities: picks.map(({ artist, because }) => ({ kind: 'artist', id: String(artist.id), title: artist.name,
            subtitle: `Porque escuchas ${because}`, artwork: artist.artworkUrl ?? '' })),
    };
}

async function newReleasesSection(seeds: TidalArtist[]): Promise<DiscoverSection | null> {
    const details = await Promise.allSettled(seeds.slice(0, 12).map(seed => getTidalArtistDetail(seed.id, seed.name)));
    const releases: { album: TidalAlbum; days: number }[] = [];
    const seen = new Set<number>();
    details.forEach(detail => {
        if (detail.status !== 'fulfilled') return;
        [...detail.value.albums, ...(detail.value.singles ?? [])].forEach(album => {
            const days = releasedAgo(album.releaseDate);
            if (days === null || days < 0 || days > 30 || seen.has(album.id)) return;
            seen.add(album.id); releases.push({ album, days });
        });
    });
    if (!releases.length) return null;
    releases.sort((a, b) => a.days - b.days);
    return {
        key: 'newReleases', kind: 'rail', title: 'Nuevo de tus artistas', subtitle: 'Lanzamientos de los últimos 30 días',
        entities: releases.slice(0, 10).map(({ album, days }) => ({ kind: 'album', id: String(album.id), title: album.title,
            subtitle: `${agoLabel(days)} · ${albumKind(album)} · ${album.artistName}`, artwork: album.artworkUrl ?? '' })),
    };
}

async function radioSection(): Promise<DiscoverSection | null> {
    const last = usePlayerStore.getState().currentTrack ?? usePlayerStore.getState().recentlyPlayed[0];
    if (!last) return null;
    const name = primaryArtist(last.artist);
    const artist = await resolveArtist(name);
    if (!artist) return null;
    const [detail, similar] = await Promise.all([
        getTidalArtistDetail(artist.id, artist.name).catch(() => null),
        getTidalSimilarArtists(artist.id).catch(() => [] as TidalArtist[]),
    ]);
    const neighbours = await Promise.allSettled(similar.filter(item => !isHiddenArtist(item.name)).slice(0, 4)
        .map(item => getTidalArtistDetail(item.id, item.name)));
    const own = (detail?.topTracks ?? []).filter(track => keyOf(track.title) !== keyOf(last.title)).slice(0, 4);
    const others = neighbours.flatMap(result => result.status === 'fulfilled' ? result.value.topTracks.slice(0, 3) : []);
    const mixed: TidalTrack[] = [];
    for (let i = 0; mixed.length < 12 && (i < own.length || i < others.length); i++) {
        if (others[i * 2]) mixed.push(others[i * 2]);
        if (own[i]) mixed.push(own[i]);
        if (others[i * 2 + 1]) mixed.push(others[i * 2 + 1]);
    }
    const tracks = spreadArtists(uniqueTracks(mixed)).slice(0, 10);
    if (!tracks.length) return null;
    return {
        key: 'radio', kind: 'tracks', title: `Porque escuchaste ${last.title}`,
        subtitle: `${name} · y artistas que suenan parecido`, tracks,
    };
}

async function similarAlbumsSection(): Promise<DiscoverSection | null> {
    const recent = usePlayerStore.getState().recentlyPlayed;
    const anchor = recent.find(track => track.tidalAlbumId) ?? null;
    let albumId = anchor?.tidalAlbumId;
    let albumName = anchor?.album;
    if (!albumId && recent[0]) {
        const hit = (await searchTidal(`${recent[0].artist} ${recent[0].title}`).catch(() => []))[0];
        albumId = hit?.albumId; albumName = hit?.album;
    }
    if (!albumId) return null;
    const albums = (await getTidalSimilarAlbums(albumId).catch(() => [] as TidalAlbum[]))
        .filter(album => !isHiddenArtist(album.artistName)).slice(0, 10);
    if (!albums.length) return null;
    return {
        key: 'similarAlbums', kind: 'rail', title: 'Discos parecidos a los tuyos',
        subtitle: albumName ? `Por lo que escuchas de ${albumName}` : 'Por lo que escuchas',
        entities: albums.map(album => ({ kind: 'album', id: String(album.id), title: album.title,
            subtitle: album.artistName, artwork: album.artworkUrl ?? '' })),
    };
}

async function playlistsSection(seeds: TidalArtist[]): Promise<DiscoverSection | null> {
    const lists = await Promise.allSettled(seeds.slice(0, 4).map(seed => searchTidalPlaylists(seed.name)));
    const picks: TidalPlaylist[] = [];
    const seen = new Set<string>();
    lists.forEach((list, index) => {
        if (list.status !== 'fulfilled') return;
        const name = keyOf(seeds[index].name);
        // Prefer the editorial one named after the artist ("… Essentials", "This Is …").
        const best = list.value.find(item => keyOf(item.title).includes(name)) ?? list.value[0];
        if (best && !seen.has(best.uuid)) { seen.add(best.uuid); picks.push(best); }
    });
    if (!picks.length) return null;
    return {
        key: 'playlists', kind: 'rail', title: 'Playlists de Tidal para ti', subtitle: 'De tus artistas',
        entities: picks.map(item => ({ kind: 'playlist', id: item.uuid, title: item.title,
            subtitle: item.numberOfTracks ? `TIDAL · ${item.numberOfTracks} canciones` : 'TIDAL', artwork: item.artworkUrl ?? '' })),
    };
}

/**
 * Daily mixes: favourite artists grouped by how they relate (via similar artists), each
 * group filled with its own top songs and those of neighbours. Stable for the whole day.
 */
async function mixes(seeds: TidalArtist[]): Promise<{ section: DiscoverSection; mixes: DiscoverMix[] } | null> {
    const pool = seeds.slice(0, 9);
    if (pool.length < 2) return null;
    const similar = new Map<number, TidalArtist[]>();
    await Promise.allSettled(pool.map(async seed => similar.set(seed.id, await getTidalSimilarArtists(seed.id).catch(() => []))));
    const related = (a: TidalArtist, b: TidalArtist) =>
        (similar.get(a.id) ?? []).some(item => item.id === b.id) || (similar.get(b.id) ?? []).some(item => item.id === a.id);

    const groups: TidalArtist[][] = [];
    const left = [...pool];
    while (left.length && groups.length < 3) {
        const head = left.shift()!;
        const group = [head, ...left.filter(other => related(head, other))].slice(0, 4);
        group.slice(1).forEach(member => left.splice(left.indexOf(member), 1));
        groups.push(group);
    }
    // Leftover favourites join the smallest group so nobody is dropped.
    left.forEach(artist => groups.sort((a, b) => a.length - b.length)[0]?.push(artist));

    const day = today();
    const built = await Promise.all(groups.map(async (group, index) => {
        const members = await Promise.allSettled(group.map(artist => getTidalArtistDetail(artist.id, artist.name)));
        const neighbours = group.flatMap(artist => (similar.get(artist.id) ?? []).slice(0, 2))
            .filter(artist => !isHiddenArtist(artist.name) && !group.some(member => member.id === artist.id)).slice(0, 5);
        const extra = await Promise.allSettled(neighbours.map(artist => getTidalArtistDetail(artist.id, artist.name)));
        const songs = [
            ...members.flatMap(result => result.status === 'fulfilled' ? result.value.topTracks.slice(0, 6) : []),
            ...extra.flatMap(result => result.status === 'fulfilled' ? result.value.topTracks.slice(0, 3) : []),
        ];
        const rng = seededRng(`${day}:${index}`);
        const shuffled = spreadArtists(balancedShuffle(uniqueTracks(songs) as never, { rng }) as unknown as TidalTrack[]).slice(0, 40);
        const names = group.slice(0, 3).map(artist => artist.name);
        return { id: `mix-${index + 1}`, title: `Mezcla ${index + 1}`, names, tracks: shuffled, art: group[0]?.artworkUrl ?? '' };
    }));
    const usable = built.filter(mix => mix.tracks.length >= 8);
    if (!usable.length) return null;
    return {
        section: {
            key: 'mixes', kind: 'rail', title: 'Tus mezclas', subtitle: 'Se renuevan cada mañana',
            // No artwork on purpose: a mix wears its StaySound cover, seeded by its name.
            entities: usable.map(mix => ({ kind: 'mix', id: mix.id, title: `${mix.names.join(', ')} y más`,
                subtitle: `${mix.title} · ${mix.tracks.length} canciones`, artwork: '' })),
        },
        mixes: usable.map(({ id, title, tracks }) => ({ id, title, tracks })),
    };
}

let cached: DiscoverResult | null = null;

/**
 * Builds Discover, calling [onUpdate] each time a section lands. Today's result is reused
 * unless [force] (pull to refresh / the refresh button).
 */
export async function buildDiscover(onUpdate: (result: DiscoverResult) => void, force = false): Promise<DiscoverResult> {
    if (cached && cached.day === today() && !force) { onUpdate(cached); return cached; }
    const order = ['mixes', 'newReleases', 'radio', 'similarArtists', 'similarAlbums', 'playlists'];
    const result: DiscoverResult = { sections: [], mixes: [], day: today() };
    const publish = (section: DiscoverSection | null) => {
        if (!section) return;
        result.sections = [...result.sections.filter(item => item.key !== section.key), section]
            .sort((a, b) => order.indexOf(a.key) - order.indexOf(b.key));
        onUpdate({ ...result });
    };
    const names = topArtists(12);
    const seeds = (await Promise.all(names.map(resolveArtist))).filter((artist): artist is TidalArtist => !!artist);
    await Promise.allSettled([
        mixes(seeds).then(value => { if (value) { result.mixes = value.mixes; publish(value.section); } }),
        newReleasesSection(seeds).then(publish),
        radioSection().then(publish),
        similarArtistsSection(seeds).then(publish),
        similarAlbumsSection().then(publish),
        playlistsSection(seeds).then(publish),
    ]);
    cached = result;
    return result;
}
