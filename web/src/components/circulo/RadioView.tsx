import { formatDuration } from '@staysound/services/metadataService';
import type { TidalTrack, Track } from '@staysound/types/audio';
import { useRef, useState } from 'react';
import { TIDAL_DISCOVERY_MOODS, type TidalDiscoveryMood } from '../../library/tidalDiscovery';
import { stayCover } from '../../library/stayCover';
import { useWebLibraryStore } from '../../library/webLibraryStore';
import { StayIcon } from '../../icons/StayIcon';
import { flyDiscTo } from '../../motion/motionSystem';
import { CircleArt } from './CircleArt';

export interface Station {
  name: string;
  artwork: string;
}

interface RadioViewProps {
  seeds: Track[];
  /** A station's songs, or the results of a search while no station is on. */
  tracks: TidalTrack[];
  station: Station | null;
  busyKey: string | null;
  message: string | null;
  onSearch: (query: string) => void;
  onMood: (mood: TidalDiscoveryMood) => void;
  onSeed: (track: Track) => void;
  onPlayStation: () => void;
  onCloseStation: () => void;
  onPlay: (track: TidalTrack) => void;
  onRadioFrom: (track: TidalTrack) => void;
  onSimilar: (track: TidalTrack) => void;
  onAdd: (track: TidalTrack) => void;
}

export const moodCover = (mood: TidalDiscoveryMood) => stayCover(`vibe ${mood.label}`);
export const seedCover = (track: Track) => track.artwork ?? stayCover(`${track.title} ${track.artist}`);

/** Radio as discs: press a mood or one of your songs and its disc becomes the station. */
export function RadioView(props: RadioViewProps) {
  const { seeds, tracks, station, busyKey, message } = props;
  const [query, setQuery] = useState('');
  const discRef = useRef<HTMLSpanElement>(null);
  const playingTitle = useWebLibraryStore(state => state.audio.isPlaying ? state.audio.currentTrack?.title : undefined);
  const spinning = Boolean(station && playingTitle && tracks.some(track => track.title === playingTitle));
  const busy = Boolean(busyKey);

  // The pressed disc travels up into the station.
  function tune(source: HTMLElement, start: () => void) {
    const disc = source.querySelector('.circ-art-disc');
    source.closest('.circ-content')?.scrollTo({ top: 0, behavior: 'smooth' });
    start();
    window.requestAnimationFrame(() => {
      const target = discRef.current;
      if (!target) return;
      target.style.visibility = 'hidden';
      void flyDiscTo(disc, target).then(() => { target.style.visibility = ''; });
    });
  }

  return (
    <section className={`radio ${station ? 'tuned' : ''}`}>
      <header className="lib-head"><h1>Radio</h1></header>
      <form className="radio-search" role="search" onSubmit={event => { event.preventDefault(); props.onSearch(query); }}>
        <StayIcon name={busyKey === 'search' ? 'spinner' : 'search'} size={22} />
        <input value={query} onChange={event => setQuery(event.target.value)} placeholder="Canción o artista" aria-label="Buscar en la radio" />
      </form>

      {station ? (
        <section className="radio-station">
          <span className={`radio-orbit ${spinning ? 'spinning' : ''}`} ref={discRef}>
            <CircleArt size={208} src={station.artwork} />
          </span>
          <div>
            <h2>{station.name}</h2>
            <p>{busy ? message ?? 'Cargando…' : tracks.length ? `${tracks.length} canciones` : message}</p>
            <div className="radio-actions">
              <button type="button" className="lib-play" disabled={busy || !tracks.length} onClick={props.onPlayStation} aria-label="Reproducir radio">
                <StayIcon name={busyKey === 'play-radio' ? 'spinner' : 'play'} size={26} />
              </button>
              <button type="button" className="lib-icon-button" onClick={props.onCloseStation} aria-label="Cerrar radio">
                <StayIcon name="close" size={20} />
              </button>
            </div>
          </div>
        </section>
      ) : null}

      <div className="radio-moods">
        {TIDAL_DISCOVERY_MOODS.map(mood => (
          <button key={mood.id} type="button" disabled={busy} className={station?.name === mood.label ? 'on' : ''}
            onClick={event => tune(event.currentTarget, () => props.onMood(mood))}>
            <CircleArt size="100%" src={moodCover(mood)} />
            <strong>{mood.label}</strong>
          </button>
        ))}
      </div>

      {!station && message ? <p className="radio-message" role="status">{message}</p> : null}

      {tracks.length > 0 ? (
        <>
          <h3 className="radio-group">{station ? 'A continuación' : 'Resultados'}</h3>
          <div className="radio-rows">
            {tracks.map(track => (
              <div key={track.id} className={`radio-row ${playingTitle === track.title ? 'active' : ''}`}>
                <button type="button" className="radio-row-main" onClick={() => props.onPlay(track)} disabled={busy}>
                  <CircleArt size={56} src={track.artworkUrl ?? stayCover(`${track.title} ${track.artist}`)} />
                  <span>
                    <strong>{track.title}</strong>
                    <small>{track.artist}</small>
                  </span>
                </button>
                <span className="radio-row-time">{busyKey === `play:${track.id}` ? <StayIcon name="spinner" size={16} /> : track.durationMs ? formatDuration(track.durationMs) : ''}</span>
                <button type="button" className="lib-icon-button" disabled={busy} onClick={() => props.onRadioFrom(track)} aria-label={`Radio desde ${track.title}`} title="Radio desde esta">
                  <StayIcon name="playing" state={1} size={20} />
                </button>
                <button type="button" className="lib-icon-button" disabled={busy} onClick={() => props.onSimilar(track)} aria-label={`Parecidas a ${track.title}`} title="Parecidas">
                  <StayIcon name="shuffle" size={20} />
                </button>
                <button type="button" className="lib-icon-button" disabled={busy} onClick={() => props.onAdd(track)} aria-label={`Añadir ${track.title} a la biblioteca`} title="Añadir a la biblioteca">
                  <StayIcon name={busyKey === `save:${track.id}` ? 'spinner' : 'add'} size={20} />
                </button>
              </div>
            ))}
          </div>
        </>
      ) : !station && seeds.length > 0 ? (
        <>
          <h3 className="radio-group">De tu biblioteca</h3>
          <div className="radio-seeds">
            {seeds.map(track => (
              <button key={track.id} type="button" disabled={busy} onClick={event => tune(event.currentTarget, () => props.onSeed(track))}>
                <CircleArt size="100%" src={seedCover(track)} />
                <strong>{track.title}</strong>
                <small>{track.artist}</small>
              </button>
            ))}
          </div>
        </>
      ) : null}
    </section>
  );
}
