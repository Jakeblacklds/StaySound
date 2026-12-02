import type { Album, Track } from '@staysound/types/audio';
import { useMemo, type CSSProperties } from 'react';
import { PlayIcon } from './icons';
import { hueFromId } from './circulo/CircleArt';
import { MotionArtwork } from './MotionArtwork';
import { useProgressive } from '../hooks/useProgressive';
import { useListMotion } from '../motion/useListMotion';
import { useIsDesktopViewport } from '../hooks/useIsDesktopViewport';

// Tiles paint at 118px (Círculo) to ~150px (collections); 360 is both the
// smallest rendition Apple publishes and enough for those at 2x.
const TILE_MOTION_WIDTH = 360;

function isRelinkNeeded(track: Track): boolean {
  return !track.uri || (track as Track & { needsRelink?: boolean }).needsRelink === true;
}

interface AlbumGridProps {
  albums: Album[];
  tracks: Track[];
  onSelectAlbum: (album: Album, origin?: HTMLElement) => void;
  onPlayAlbum?: (album: Album, origin?: HTMLElement | null) => void;
}

export function AlbumGrid({ albums, tracks, onSelectAlbum, onPlayAlbum }: AlbumGridProps) {
  const isDesktopViewport = useIsDesktopViewport();
  const covers = useMemo(() => new Map(tracks.filter(track => track.artwork).map(track => [track.id, track.artworkThumb ?? track.artwork!])), [tracks]);
  const coverOf = (album: Album) => album.artworkThumb ?? album.artwork ?? covers.get(album.tracks.find(id => covers.has(id)) ?? '');
  const { count, sentinelRef, more } = useProgressive(albums.length);
  const shown = albums.slice(0, count);
  const gridRef = useListMotion<HTMLElement>(shown.map(item => item.id).join());

  if (albums.length === 0) {
    return (
      <section className={isDesktopViewport ? 'circ-empty-state' : 'empty-state'}>
        <div className="empty-state-icon">◈</div>
        <h2>No hay álbumes todavía</h2>
      </section>
    );
  }

  // Círculo desktop: circular tiles. Keeps the exact same data-motion-role/-id and
  // viewTransitionName hooks as the legacy card grid below — runMotionTransition (App.tsx)
  // depends on them for the shared-element open animation into AlbumDetail.
  if (isDesktopViewport) {
    return (
      <section ref={gridRef} className="circ-tile-grid collection-albums">
        {shown.map(album => {
          const albumArtwork = coverOf(album);
          const transitionKey = album.id.replace(/[^a-zA-Z0-9_-]/g, '-');
          return (
            <div key={album.id} data-flip-key={album.id} className="circ-tile">
              {onPlayAlbum ? (
                <button type="button" className="lib-tile-play" aria-label={`Reproducir ${album.name}`} onClick={event => onPlayAlbum(album, event.currentTarget.parentElement)}>
                  <PlayIcon size={24} />
                </button>
              ) : null}
              <span
                role="button"
                tabIndex={0}
                className="circ-art"
                data-motion-role="artwork"
                data-motion-id={`album-card-art-${transitionKey}`}
                style={{ viewTransitionName: `album-art-${transitionKey}` } as CSSProperties}
                onClick={event => onSelectAlbum(album, event.currentTarget)}
                aria-label={`Abrir ${album.name}, ${album.artist}`}
                onKeyDown={event => {
                  if (event.key === 'Enter' || event.key === ' ') {
                    event.preventDefault();
                    onSelectAlbum(album, event.currentTarget);
                  }
                }}
              >
                <span className="circ-art-disc">
                  {albumArtwork ? (
                    <MotionArtwork
                      title={album.name}
                      artist={album.artist}
                      album={album.name}
                      size={TILE_MOTION_WIDTH}
                    >
                      <img src={albumArtwork} alt="" loading="lazy" decoding="async" />
                    </MotionArtwork>
                  ) : (
                    <span style={{ background: `oklch(0.3 0.12 ${hueFromId(album.id)})`, width: '100%', height: '100%', display: 'grid', placeItems: 'center', color: 'var(--text-primary)', fontWeight: 700, fontSize: '1.4rem' }}>
                      {album.name.slice(0, 1).toUpperCase()}
                    </span>
                  )}
                </span>
              </span>
              <strong
                data-motion-role="title"
                data-motion-id={`album-card-title-${transitionKey}`}
                style={{ viewTransitionName: `album-title-${transitionKey}` } as CSSProperties}
              >{album.name}</strong>
              <small>{album.artist}</small>
            </div>
          );
        })}
        {more ? <div ref={sentinelRef} className="lib-more" aria-hidden="true" /> : null}
      </section>
    );
  }

  return (
    <section className="card-grid">
      {albums.map((album, index) => {
        // Find artwork from album or its first track
        const albumArtwork = album.artwork
          || tracks.find(t => album.tracks.includes(t.id) && t.artwork)?.artwork;
        const transitionKey = album.id.replace(/[^a-zA-Z0-9_-]/g, '-');

        return (
          <button
            key={album.id}
            className="library-card"
            onClick={event => onSelectAlbum(album, event.currentTarget)}
            style={{ '--i': Math.min(index, 11) } as CSSProperties}
          >
            <div
              className="card-artwork"
              data-motion-role="artwork"
              data-motion-id={`album-card-art-${transitionKey}`}
              style={{ viewTransitionName: `album-art-${transitionKey}` } as CSSProperties}
            >
              {albumArtwork ? (
                <img src={albumArtwork} alt={album.name} loading="lazy" />
              ) : (
                <span className="card-artwork-letter">
                  {album.name.slice(0, 1).toUpperCase()}
                </span>
              )}
              <span className="card-play" aria-hidden="true"><PlayIcon size={16} /></span>
            </div>
            <span className="card-copy">
              <strong
                data-motion-role="title"
                data-motion-id={`album-card-title-${transitionKey}`}
                style={{ viewTransitionName: `album-title-${transitionKey}` } as CSSProperties}
              >{album.name}</strong>
              <small>{album.artist}</small>
              <span className="card-catalog">
                <small>{album.trackCount} {album.trackCount === 1 ? 'canción' : 'canciones'}</small>
                {album.year ? <small>{album.year}</small> : null}
              </span>
            </span>
          </button>
        );
      })}
    </section>
  );
}
