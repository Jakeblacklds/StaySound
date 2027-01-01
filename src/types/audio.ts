// Audio types for StaySound

export interface Track {
    id: string;
    uri: string;
    title: string;
    artist: string;
    album: string;
    duration: number; // milliseconds
    artwork?: string; // URI to artwork image
    artworkThumb?: string; // Small thumbnail URI for list rendering
    albumId?: string;
    artistId?: string;
    trackNumber?: number;
    year?: number;
    genre?: string;
    format?: string;
    codec?: string;
    sampleRate?: number; // Hz
    bitDepth?: number;
    quality?: string;
    source?: 'local' | 'tidal' | 'tidal_stream' | 'spotify';
    tidalId?: number;
    tidalAlbumId?: number;
    spotifyId?: string;
    spotifyUri?: string;
    spotifyUrl?: string;
    isrc?: string;
    dateAdded: number;
    /** Timestamp assigned after a StaySound download completes. */
    downloadedAt?: number;
    favorite?: boolean;
    /** @internal Temporary field set during scan for filename-based matching. Not persisted. */
    _filename?: string;
    /** @internal Native MediaStore relative path used for deferred local/Tidal enrichment. */
    relativePath?: string;
    cloudOnly?: boolean;
    /** Streams only: some hosts (googlevideo) answer only to the client that resolved the URL. */
    userAgent?: string;
}

export interface Album {
    id: string;
    name: string;
    artist: string;
    artistId?: string;
    artwork?: string;
    artworkThumb?: string;
    year?: number;
    trackCount: number;
    tracks: string[]; // Track IDs
}

export interface Artist {
    id: string;
    name: string;
    artwork?: string; // From Deezer API
    albumCount: number;
    trackCount: number;
    albums: string[]; // Album IDs
}

export interface Playlist {
    id: string;
    name: string;
    description?: string;
    artwork?: string;
    trackIds: string[];
    createdAt: number;
    updatedAt: number;
    source?: 'local' | 'spotify';
    readonly?: boolean;
    externalUrl?: string;
}

export type RepeatMode = 'off' | 'one' | 'all';

export interface PlayerState {
    currentTrack: Track | null;
    queue: Track[];
    queueIndex: number;
    isPlaying: boolean;
    isLoading: boolean;
    position: number; // milliseconds
    duration: number; // milliseconds
    repeatMode: RepeatMode;
    shuffleEnabled: boolean;
    volume: number; // 0-1
    playerVariant: 'aurora' | 'cyber' | 'brutal' | 'immersive';
}

export interface ScanProgress {
    total: number;
    scanned: number;
    currentPath: string;
}

export type TidalQuality = 'HI_RES_LOSSLESS' | 'LOSSLESS' | 'MP3' | 'HIGH' | 'LOW';

export interface TidalTrack {
    id: number;
    title: string;
    artist: string;
    artistId?: number;
    album: string;
    albumId?: number;
    durationMs: number;
    quality: string;
    isHiRes: boolean;
    coverUuid?: string | null;
    artworkUrl?: string;
    trackNumber?: number;
    year?: number;
    explicit?: boolean;
    popularity?: number;
    sampleRate?: number;
    bitDepth?: number;
    codec?: string;
    isrc?: string;
}

export type TidalSearchResult = TidalTrack;

export interface TidalArtist {
    id: number;
    name: string;
    picture?: string;
    artworkUrl?: string;
    popularity?: number;
}

export interface TidalAlbum {
    id: number;
    title: string;
    artistId?: number;
    artistName: string;
    coverUuid?: string | null;
    artworkUrl?: string;
    releaseDate?: string;
    year?: number;
    numberOfTracks?: number;
    explicit?: boolean;
    /** ALBUM, EP, SINGLE o COMPILATION cuando la fuente lo informa. */
    type?: string;
    popularity?: number;
}

export interface TidalArtistDetail {
    artist: TidalArtist;
    topTracks: TidalTrack[];
    albums: TidalAlbum[];
    /** Sencillos y EP, separados de los álbumes cuando la fuente lo permite. */
    singles?: TidalAlbum[];
}

/** Búsqueda unificada y ordenada por relevancia, con su "mejor resultado". */
export type TidalTopResult =
    | { kind: 'artist'; artist: TidalArtist }
    | { kind: 'track'; track: TidalTrack }
    | { kind: 'album'; album: TidalAlbum };

export interface TidalCatalogSearch {
    tracks: TidalTrack[];
    albums: TidalAlbum[];
    artists: TidalArtist[];
    top: TidalTopResult | null;
}

export interface TidalAlbumDetail {
    album: TidalAlbum;
    tracks: TidalTrack[];
}

export interface TidalPlaylist {
    uuid: string;
    title: string;
    description?: string;
    numberOfTracks?: number;
    artworkUrl?: string;
}

export interface TidalPlaylistDetail {
    playlist: TidalPlaylist;
    tracks: TidalTrack[];
}

export interface DownloadState {
    status: 'idle' | 'downloading' | 'done' | 'error';
    progress: number;
    error?: string;
    /** Soulseek: which of the six steps it is on, and what to tell the listener. */
    step?: number;
    stageText?: string;
    updatedAt: number;
}

export interface LibraryState {
    tracks: Map<string, Track>;
    albums: Map<string, Album>;
    artists: Map<string, Artist>;
    playlists: Map<string, Playlist>;
    cloudPlaylistTracks: Map<string, Map<string, Track>>;
    catalogRevision: number;
    recentSearches: string[];
    isScanning: boolean;
    scanProgress: ScanProgress | null;
    lastScanDate: number | null;
    /** Folder the library scan reads: '' for every folder, else a /storage/... path. */
    scanFolder: string;
    _hasHydrated: boolean;
}



