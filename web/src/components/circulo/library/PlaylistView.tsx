import { balancedShuffle } from '@staysound/services/shuffle';
import type { Playlist, Track } from '@staysound/types/audio';
import { useEffect, useState, type FormEvent } from 'react';
import { StayIcon } from '../../../icons/StayIcon';
import { useWebLibraryStore } from '../../../library/webLibraryStore';
import { CircleArt, hueFromId } from '../CircleArt';
import { countSongs, LibraryToolbar, totalTime } from './LibraryChrome';
import { TrackRows } from './TrackRows';

interface PlaylistViewProps {
  playlist: Playlist | null;
  activeTrackId?: string;
  isPlaying: boolean;
  onPlay: (track: Track, queue: Track[]) => void;
  onSelectArtist: (track: Track) => void;
  onDeleted: () => void;
}

export function PlaylistView({ playlist, activeTrackId, isPlaying, onPlay, onSelectArtist, onDeleted }: PlaylistViewProps) {
  const library = useWebLibraryStore(state => state.tracks);
  const [query, setQuery] = useState('');
  const [renaming, setRenaming] = useState(false);
  const [name, setName] = useState('');
  const [options, setOptions] = useState<'closed' | 'open' | 'confirm'>('closed');

  useEffect(() => {
    setQuery('');
    setRenaming(false);
    setOptions('closed');
  }, [playlist?.id]);

  if (!playlist) {
    return (
      <div className="lib-empty">
        <h2>Sin playlists</h2>
      </div>
    );
  }

  const all = playlist.trackIds.map(id => library.get(id)).filter((track): track is Track => Boolean(track));
  const needle = query.trim().toLocaleLowerCase();
  const shown = needle
    ? all.filter(track => `${track.title} ${track.artist} ${track.album}`.toLocaleLowerCase().includes(needle))
    : all;
  const cover = all.find(track => track.artwork)?.artwork;

  function rename(event: FormEvent) {
    event.preventDefault();
    useWebLibraryStore.getState().renamePlaylist(playlist!.id, name);
    setRenaming(false);
  }

  return (
    <>
      <header className="lib-playlist-head">
        <CircleArt size={168} src={cover} hue={hueFromId(playlist.id)} />
        <div>
          {renaming ? (
            <form onSubmit={rename}>
              <input
                autoFocus
                className="lib-rename"
                value={name}
                onChange={event => setName(event.target.value)}
                onKeyDown={event => { if (event.key === 'Escape') setRenaming(false); }}
                onBlur={() => setRenaming(false)}
                aria-label="Nuevo nombre de la playlist"
              />
            </form>
          ) : <h1>{playlist.name}</h1>}
          <p>{countSongs(all.length)} · {totalTime(all.reduce((sum, track) => sum + (track.duration || 0), 0))}</p>
        </div>
      </header>

      <LibraryToolbar
        title={playlist.name}
        query={query}
        onQuery={setQuery}
        onPlay={all.length ? () => onPlay(shown[0] ?? all[0], shown.length ? shown : all) : undefined}
        onShuffle={all.length ? () => {
          const shuffled = balancedShuffle(all);
          if (shuffled[0]) onPlay(shuffled[0], shuffled);
        } : undefined}
      >
        {playlist.readonly ? null : options === 'closed' ? (
          <button type="button" className="lib-icon-button" aria-label="Opciones de la playlist" onClick={() => setOptions('open')}>
            <StayIcon name="more" size={22} />
          </button>
        ) : (
          <div className="lib-inline-options">
            {options === 'open' ? (
              <>
                <button type="button" onClick={() => { setName(playlist.name); setRenaming(true); setOptions('closed'); }}>Renombrar</button>
                <button type="button" onClick={() => setOptions('confirm')}>Eliminar</button>
              </>
            ) : (
              <button type="button" className="danger" onClick={() => {
                useWebLibraryStore.getState().deletePlaylist(playlist.id);
                onDeleted();
              }}>Sí, eliminar playlist</button>
            )}
            <button type="button" aria-label="Cerrar opciones" onClick={() => setOptions('closed')}>
              <StayIcon name="close" size={16} />
            </button>
          </div>
        )}
      </LibraryToolbar>

      {shown.length ? (
        <TrackRows
          tracks={shown}
          activeTrackId={activeTrackId}
          isPlaying={isPlaying}
          onPlay={onPlay}
          playlistId={playlist.id}
          onSelectArtist={onSelectArtist}
        />
      ) : (
        <div className="lib-empty">
          <h2>{needle ? 'Sin resultados' : 'Playlist vacía'}</h2>
        </div>
      )}
    </>
  );
}
