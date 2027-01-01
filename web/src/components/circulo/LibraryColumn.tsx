import type { Playlist, Track } from '@staysound/types/audio';
import { useEffect, useState, type CSSProperties, type FormEvent, type ReactNode } from 'react';
import { GITHUB_REPO_URL } from '../../appDownload';
import { StayIcon } from '../../icons/StayIcon';
import { useDownloadsStatus } from '../downloads/downloadsStatus';
import { useSlidingThumb } from '../../motion/useSlidingThumb';
import { useWebLibraryStore } from '../../library/webLibraryStore';
import type { Tab } from '../types';
import { CircleArt, hueFromId } from './CircleArt';
import { countSongs } from './library/LibraryChrome';
import { useTrackMenu } from './library/trackMenuStore';

interface LibraryColumnProps {
  tab: Tab;
  selectedPlaylistId: string | null;
  playlists: Playlist[];
  tracks: Map<string, Track>;
  counts: { songs: number; albums: number; artists: number };
  /** The desktop app offers only Android; the browser build offers every platform. */
  desktopApp: boolean;
  onNavigate: (tab: Tab) => void;
  onOpenPlaylist: (playlistId: string) => void;
  settingsOpen: boolean;
  onSettings: () => void;
  /** Update / install buttons, when there is something to offer. */
  footer?: ReactNode;
}

/** The whole app's navigation: one column with the library and its playlists. */
export function LibraryColumn({
  tab, selectedPlaylistId, playlists, tracks, counts, desktopApp, onNavigate, onOpenPlaylist, settingsOpen, onSettings, footer,
}: LibraryColumnProps) {
  const [naming, setNaming] = useState(false);
  const [name, setName] = useState('');
  const received = useTrackMenu(state => state.received);
  const downloads = useDownloadsStatus();
  const scrollRef = useSlidingThumb<HTMLDivElement>(':scope > .on', `${tab}:${selectedPlaylistId}:${playlists.length}:${naming}`);

  useEffect(() => {
    if (!received) return;
    const timeout = window.setTimeout(() => useTrackMenu.setState({ received: null }), 700);
    return () => window.clearTimeout(timeout);
  }, [received]);

  function create(event: FormEvent) {
    event.preventDefault();
    const playlist = useWebLibraryStore.getState().createPlaylist(name);
    if (!playlist) return;
    setName('');
    setNaming(false);
    onOpenPlaylist(playlist.id);
  }

  const section = (id: Tab, icon: string, label: string, count?: number) => (
    <button
      type="button"
      className={`lib-section ${tab === id ? 'on' : ''}`}
      data-section={id}
      aria-current={tab === id ? 'page' : undefined}
      onClick={() => onNavigate(id)}
    >
      <StayIcon name={icon} size={22} state={tab === id ? 1 : id === 'radio' ? 0.25 : 0} />
      <span>{label}</span>
      {id === 'downloads' && downloads.active > 0 ? (
        <em className="lib-badge" style={{ '--p': Math.max(.04, downloads.progress) } as CSSProperties} aria-label={`${downloads.active} en curso`}>
          <b>{downloads.active}</b>
        </em>
      ) : count ? <em>{count}</em> : null}
    </button>
  );

  return (
    <nav className="lib-column" aria-label="Navegación principal">
      <div className="lib-brand">
        <strong>StaySound</strong>
        <a href={GITHUB_REPO_URL} target="_blank" rel="noreferrer noopener" aria-label="Dale una estrella a StaySound en GitHub" title="Dale una estrella en GitHub">
          <StayIcon name="github" size={18} />
        </a>
        <button type="button" onClick={onSettings} aria-expanded={settingsOpen} aria-label="Ajustes de biblioteca" title="Ajustes de biblioteca">
          <StayIcon name="settings" size={20} state={settingsOpen ? 1 : 0} />
        </button>
      </div>

      <div className="lib-column-scroll" ref={scrollRef}>
        <span className="lib-thumb" data-thumb aria-hidden="true" />
        {section('home', 'tab-home', 'Inicio')}
        {section('downloads', 'download', 'Descargas')}

        <h2>
          <StayIcon name="tab-library" size={18} state={['songs', 'albums', 'artists', 'radio'].includes(tab) ? 1 : 0} />
          Biblioteca
        </h2>
        {section('songs', 'music', 'Canciones', counts.songs)}
        {section('albums', 'disc', 'Álbumes', counts.albums)}
        {section('artists', 'artist', 'Artistas', counts.artists)}
        {section('radio', 'playing', 'Radio')}

        <div className="lib-playlists-head">
          <span><StayIcon name="tab-playlists" size={18} state={tab === 'playlists' ? 1 : 0} />Tus playlists</span>
          <button type="button" onClick={() => setNaming(value => !value)} aria-expanded={naming}>
            <StayIcon name="add" size={14} state={naming ? 1 : 0} />
            Nueva
          </button>
        </div>
        {naming ? (
          <form className="lib-new-playlist" onSubmit={create}>
            <input
              autoFocus
              value={name}
              onChange={event => setName(event.target.value)}
              onKeyDown={event => { if (event.key === 'Escape') { setNaming(false); setName(''); } }}
              placeholder="Nombre"
              aria-label="Nombre de la nueva playlist"
            />
          </form>
        ) : null}
        {playlists.map(playlist => {
          const songs = playlist.trackIds.filter(id => tracks.has(id));
          const cover = songs.map(id => tracks.get(id)?.artwork).find(Boolean);
          const on = tab === 'playlists' && selectedPlaylistId === playlist.id;
          return (
            <button
              key={playlist.id}
              type="button"
              className={`lib-playlist ${on ? 'on' : ''} ${received?.playlistId === playlist.id ? 'received' : ''}`}
              aria-current={on ? 'page' : undefined}
              data-playlist={playlist.id}
              data-drop-playlist={playlist.readonly ? undefined : playlist.id}
              onClick={() => onOpenPlaylist(playlist.id)}
            >
              <CircleArt size={38} src={cover} hue={hueFromId(playlist.id)} />
              <span>
                <strong>{playlist.name}</strong>
                <small>{countSongs(songs.length)}</small>
              </span>
            </button>
          );
        })}
      </div>

      <div className="lib-column-foot">
        {footer}
        <button
          type="button"
          className={`lib-get-app ${tab === 'get-app' ? 'on' : ''}`}
          aria-current={tab === 'get-app' ? 'page' : undefined}
          onClick={() => onNavigate('get-app')}
        >
          <i><StayIcon name="phone" size={20} /></i>
          <strong>{desktopApp ? 'App de Android' : 'Descargar app'}</strong>
        </button>
      </div>
    </nav>
  );
}
