import { collectScannedTrack, isPlayableScanRow, type NativeScanTrack, type ScanDirectoryEntry, type TidalMetadataSidecar } from '../../src/services/scanCollect';

const NOW = 1_700_000_000_000;
const row = (id: number, displayName: string | undefined, extra: Partial<NativeScanTrack> = {}): NativeScanTrack => ({
    id: `ms_${id}`, uri: `content://media/external/audio/media/${id}`, title: 'Unknown Title', artist: 'Unknown Artist', album: 'Unknown Album',
    durationMs: 200000, dateAddedMs: 1000, size: 4_000_000, artwork: `content://media/external/audio/albumart/${id}`, albumId: String(id),
    relativePath: 'Music/', displayName, ...extra,
});
const entry = (name: string): ScanDirectoryEntry => ({ name, uri: `file:///storage/emulated/0/Download/StaySound/${encodeURIComponent(name)}` });
const image = (name: string): ScanDirectoryEntry => ({ name, uri: `content://media/external/images/media/${name.length}` });
const staySound = 'Download/StaySound/';

interface Case { name: string; row: NativeScanTrack; sidecar?: TidalMetadataSidecar; entries?: ScanDirectoryEntry[] }
const cases: Case[] = [
    { name: 'plain tagged file keeps its tags', row: row(1, 'whatever.mp3', { title: 'Tagged', artist: 'Band', album: 'Record' }) },
    { name: 'unknown tags come from the file name', row: row(2, 'Édith Piaf - La Vie - La vie en rose.flac') },
    { name: 'title equal to the file name is parsed', row: row(3, 'Jay-Z - Song Two.MP3', { title: 'jay-z - song two ', artist: 'Jay-Z' }) },
    { name: 'generic album falls back to the parsed one', row: row(4, 'A - B - C.m4a', { album: 'Downloads', artist: 'Real', title: 'Real Title' }) },
    { name: 'blank tags count as missing', row: row(5, '01 Only Title.ogg', { title: '  ', artist: '', album: '  ' }) },
    { name: 'no display name reads the uri', row: row(6, undefined, { uri: 'file:///storage/emulated/0/Music/Solo%20-%20Song.opus' }) },
    { name: 'empty display name reads the uri', row: row(7, '', { uri: 'content://media/external/audio/media/7' }) },
    { name: 'undated and timeless rows', row: row(8, 'x.wav', { durationMs: 0, dateAddedMs: 0 }) },
    { name: 'format stops at a query', row: row(9, '', { uri: 'https://cdn.example/a.b.AAC?sig=1' }) },
    { name: 'no extension has no format', row: row(10, 'noextension') },
    { name: 'dotted name strips only the last extension', row: row(11, 'Mr. Big - To Be.With You.mp3') },

    { name: 'sidecar wins over tags', row: row(20, 'A - B - C.flac', { title: 'T', artist: 'X', album: 'Y', relativePath: staySound }), sidecar: {
        title: 'Side Title', artist: 'Side Artist', album: 'Side Album', artwork: 'http://img.example/side.jpg', trackNumber: 3, year: 2001,
        quality: 'LOSSLESS', codec: 'flac', sampleRate: 96000, bitDepth: 24, source: 'tidal', tidalId: 1234567890123, tidalAlbumId: 99, isrc: 'USABC', } },
    { name: 'empty sidecar fields do not win', row: row(21, 'A - B - C.flac', { title: 'T', artist: 'X', album: 'Y' }), sidecar: { title: '', artist: '', album: '', artwork: '', source: '' as 'local' } },
    { name: 'zero sidecar numbers stay', row: row(22, 'z.flac'), sidecar: { trackNumber: 0, year: 0 } },
    { name: 'blank sidecar artwork clears the cover', row: row(23, 'z.flac'), sidecar: { artwork: '   ' } },
    { name: 'sidecar source wins over the folder', row: row(24, 'z.flac', { relativePath: staySound }), sidecar: { source: 'spotify' } },
    { name: 'a StaySound folder marks the source', row: row(25, 'z.flac', { relativePath: 'Music/staysound/Rock/' }) },

    { name: 'a cover names the missing album', row: row(30, 'Song.flac', { artist: 'AC/DC', relativePath: staySound, album: 'StaySound' }), entries: [entry('other.png'), entry('AC_DC - Back in Black.JPG')] },
    { name: 'raw artist prefix also matches', row: row(31, 'Song.flac', { artist: 'Who?', relativePath: staySound }), entries: [entry('Who? - Tommy.png')] },
    { name: 'cover name with nothing after the artist', row: row(32, 'Song.flac', { artist: 'Solo', relativePath: staySound }), entries: [entry('Solo - .jpg')] },
    { name: 'album inferred from the cover also finds it', row: row(33, 'Song.flac', { artist: 'Band', relativePath: staySound }), entries: [entry('Band - Live - Vol. 2.jpeg')] },
    { name: 'mediastore covers are the second choice', row: row(34, 'Song.flac', { artist: 'Band', album: 'Live', artworkEntries: [image('Band - Live.jpg')] }) },
    { name: 'folder covers beat mediastore covers', row: row(35, 'Song.flac', { artist: 'Band', album: 'Live', artworkEntries: [image('Band - Live.jpg')] }), entries: [entry('band - live.PNG')] },
    { name: 'inference falls through to mediastore images', row: row(36, 'Song.flac', { artist: 'Band', artworkEntries: [image('Band - Unplugged.png')] }), entries: [entry('unrelated.jpg')] },
    { name: 'a known album is never inferred', row: row(37, 'Song.flac', { artist: 'Band', album: 'Kept' }), entries: [entry('Band - Other.jpg')] },
    { name: 'a parsed album is never inferred', row: row(38, 'Band - Parsed - Song.flac', { artist: 'Band' }), entries: [entry('Band - Other.jpg')] },
    { name: 'a sidecar album blocks inference', row: row(39, 'Song.flac', { artist: 'Band' }), sidecar: { album: 'Side' }, entries: [entry('Band - Other.jpg'), entry('Band - Side.jpg')] },
    { name: 'folder cover beats sidecar artwork', row: row(40, 'Song.flac', { artist: 'Band', album: 'Live' }), sidecar: { artwork: 'https://img.example/side.jpg' }, entries: [entry('Band - Live.jpg')] },
    { name: 'reserved characters in the cover name', row: row(41, 'Song.flac', { artist: 'A:B', album: 'C/D' }), entries: [entry('A_B - C_D.jpg')] },
    { name: 'artwork is trimmed and upgraded', row: row(42, 'Song.flac', { artwork: '  http://img.example/x.jpg ' }) },
    { name: 'a row without artwork', row: row(43, 'Song.flac', { artwork: undefined, albumId: undefined, relativePath: undefined }) },

    { name: 'unsupported container', row: row(50, 'clip.wma') },
    { name: 'unknown extension stays', row: row(51, undefined, { uri: 'content://media/external/audio/media/51' }) },
    { name: 'uri decides when the name has no extension', row: row(52, 'noext', { uri: 'file:///x/clip.amr' }) },
    { name: 'cached download is junk', row: row(53, 'a.flac', { relativePath: 'Android/data/app.staysound/cache/StaySound/Downloads/' }) },
    { name: 'app cache is junk', row: row(54, 'a.flac', { relativePath: 'Android\\data\\com.other\\cache\\x' }) },
    { name: 'tiny StaySound file is junk', row: row(55, 'a.FLAC', { relativePath: staySound, size: 16383 }) },
    { name: 'a 16 KiB StaySound file is kept', row: row(56, 'a.flac', { relativePath: staySound, size: 16384 }) },
    { name: 'silent StaySound file is junk', row: row(57, 'a.mp3', { relativePath: staySound, durationMs: 0 }) },
    { name: 'tiny file elsewhere is kept', row: row(58, 'a.mp3', { size: 10, durationMs: 0 }) },
];

export function generate() {
    return {
        now: NOW,
        cases: cases.map(({ name, row: scanned, sidecar, entries = [] }) => ({
            name, row: scanned, sidecar: sidecar ?? null, entries,
            playable: isPlayableScanRow(scanned),
            expected: collectScannedTrack(scanned, sidecar ?? null, entries, NOW),
        })),
    };
}
