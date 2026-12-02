import { formatDuration } from '@staysound/services/metadataService';
import type { Track } from '@staysound/types/audio';
import { memo, useEffect, useMemo, useRef, useState, type CSSProperties, type MouseEvent } from 'react';
import { StayIcon } from '../../../icons/StayIcon';
import { formatQualitySpecs } from '../../../library/formatQuality';
import { flyArtwork } from '../../../motion/motionSystem';
import { useListMotion } from '../../../motion/useListMotion';
import { CircleArt, hueFromId } from '../CircleArt';
import { beginTrackDrag } from './trackDrag';
import { useTrackMenu } from './trackMenuStore';

const ROW_HEIGHT = 76;
const HEADING_HEIGHT = 48;
const VIRTUALIZE_AFTER = 80;
const OVERSCAN = 600;

type Item =
  | { kind: 'heading'; key: string; label: string }
  | { kind: 'track'; key: string; track: Track };

/** "Hoy / Esta semana / Antes" for a list already sorted newest first. */
function groupByAdded(tracks: Track[]): Item[] {
  const today = new Date().setHours(0, 0, 0, 0);
  const week = today - 6 * 24 * 60 * 60 * 1000;
  const items: Item[] = [];
  let last = '';
  for (const track of tracks) {
    const label = track.dateAdded >= today ? 'Hoy' : track.dateAdded >= week ? 'Esta semana' : 'Antes';
    if (label !== last) items.push({ kind: 'heading', key: `heading:${label}`, label });
    last = label;
    items.push({ kind: 'track', key: track.id, track });
  }
  // A lone "Antes" over the whole library says nothing.
  const [first] = items;
  return first?.kind === 'heading' && first.label === 'Antes' ? items.slice(1) : items;
}

interface TrackRowsProps {
  tracks: Track[];
  activeTrackId?: string;
  isPlaying: boolean;
  onPlay: (track: Track, queue: Track[]) => void;
  /** Newest-first lists can be split by when the songs arrived. */
  grouped?: boolean;
  playlistId?: string;
  /** On an album page the album column would repeat the title. */
  inAlbum?: boolean;
  onSelectArtist?: (track: Track) => void;
}

export function TrackRows({
  tracks, activeTrackId, isPlaying, onPlay, grouped = false, playlistId, inAlbum = false, onSelectArtist,
}: TrackRowsProps) {
  const items = useMemo<Item[]>(
    () => grouped ? groupByAdded(tracks) : tracks.map(track => ({ kind: 'track', key: track.id, track })),
    [grouped, tracks],
  );
  const offsets = useMemo(() => {
    const result = [0];
    for (const item of items) result.push(result[result.length - 1] + (item.kind === 'track' ? ROW_HEIGHT : HEADING_HEIGHT));
    return result;
  }, [items]);
  const virtual = items.length > VIRTUALIZE_AFTER;
  // Sorting, searching and removing move the rows instead of swapping them.
  const spaceRef = useListMotion<HTMLDivElement>(items);
  const [range, setRange] = useState<[number, number]>([0, 40]);

  useEffect(() => {
    const space = spaceRef.current;
    const scroller = space?.closest<HTMLElement>('.circ-content');
    if (!virtual || !space || !scroller) return;
    let frame = 0;
    const update = () => {
      frame = 0;
      const top = scroller.getBoundingClientRect().top - space.getBoundingClientRect().top;
      const from = top - OVERSCAN;
      const to = top + scroller.clientHeight + OVERSCAN;
      // First item ending after `from`, then forward until past `to`.
      let low = 0;
      let high = items.length;
      while (low < high) {
        const middle = (low + high) >> 1;
        if (offsets[middle + 1] < from) low = middle + 1; else high = middle;
      }
      let end = low;
      while (end < items.length && offsets[end] < to) end += 1;
      setRange(previous => previous[0] === low && previous[1] === end ? previous : [low, end]);
    };
    const schedule = () => { if (!frame) frame = window.requestAnimationFrame(update); };
    update();
    scroller.addEventListener('scroll', schedule, { passive: true });
    const observer = new ResizeObserver(schedule);
    observer.observe(scroller);
    return () => {
      if (frame) window.cancelAnimationFrame(frame);
      scroller.removeEventListener('scroll', schedule);
      observer.disconnect();
    };
  }, [virtual, items.length, offsets]);

  const play = useRef({ onPlay, tracks, onSelectArtist });
  play.current = { onPlay, tracks, onSelectArtist };

  const handlers = useMemo(() => ({
    play: (track: Track) => play.current.onPlay(track, play.current.tracks),
    artist: (track: Track) => play.current.onSelectArtist?.(track),
  }), []);

  const [start, end] = virtual ? range : [0, items.length];

  return (
    <div ref={spaceRef} className={`lib-rows ${inAlbum ? 'in-album' : ''}`}
      style={virtual ? { height: offsets[items.length], position: 'relative' } : undefined}>
      {items.slice(start, end).map((item, offset) => {
        const style: CSSProperties | undefined = virtual
          ? { position: 'absolute', top: offsets[start + offset], left: 0, right: 0 }
          : undefined;
        return item.kind === 'heading' ? (
          <h3 key={item.key} data-flip-key={item.key} className="lib-group" style={style}>{item.label}</h3>
        ) : (
          <Row
            key={item.key}
            track={item.track}
            style={style}
            active={activeTrackId === item.track.id}
            playing={activeTrackId === item.track.id && isPlaying}
            playlistId={playlistId}
            inAlbum={inAlbum}
            linkArtist={Boolean(onSelectArtist)}
            onPlay={handlers.play}
            onArtist={handlers.artist}
          />
        );
      })}
    </div>
  );
}

const Row = memo(function Row({
  track, style, active, playing, playlistId, inAlbum, linkArtist, onPlay, onArtist,
}: {
  track: Track;
  style?: CSSProperties;
  active: boolean;
  playing: boolean;
  playlistId?: string;
  inAlbum: boolean;
  linkArtist: boolean;
  onPlay: (track: Track) => void;
  onArtist: (track: Track) => void;
}) {
  const quality = formatQualitySpecs(track);
  const specs = track.bitDepth && track.sampleRate
    ? ` ${track.bitDepth}/${Math.round(track.sampleRate / 1000)}`
    : '';

  const rowRef = useRef<HTMLDivElement>(null);

  function openMenu(x: number, y: number, anchor?: { x: number; y: number }) {
    const disc = rowRef.current?.querySelector('.circ-art-disc');
    useTrackMenu.getState().open({ track, x, y, anchor, disc, playlistId, inAlbum });
  }

  // The disc leaves its row and lands in the player.
  function play() {
    if (active) onPlay(track);
    else flyArtwork(rowRef.current, '.circ-pb-art', () => onPlay(track));
  }

  return (
    <div
      ref={rowRef}
      className={`lib-row ${active ? 'active' : ''} ${playing ? 'playing' : ''}`}
      style={style}
      data-flip-key={track.id}
      role="button"
      tabIndex={0}
      aria-label={`Reproducir ${track.title}, ${track.artist}`}
      onClick={play}
      onKeyDown={event => {
        if (event.key === 'Enter' && event.target === event.currentTarget) play();
      }}
      onPointerDown={event => beginTrackDrag(event, track)}
      onContextMenu={(event: MouseEvent) => { event.preventDefault(); openMenu(event.clientX, event.clientY); }}
    >
      <span className="lib-art">
        <CircleArt size={56} src={track.artworkThumb ?? track.artwork} hue={hueFromId(track.albumId ?? track.album ?? track.id)} />
      </span>
      <span className="lib-title">
        <strong>{track.title}</strong>
        <small>
          {linkArtist ? (
            <span className="lib-artist-link" onClick={event => { event.stopPropagation(); onArtist(track); }}>{track.artist}</span>
          ) : track.artist}
        </small>
      </span>
      <span className="lib-album">{inAlbum ? '' : track.album}</span>
      <span className="lib-quality">{quality ? <span>{quality.format}{specs}</span> : null}</span>
      <span className="lib-duration">{formatDuration(track.duration)}</span>
      <button
        type="button"
        className="lib-icon-button"
        aria-label={`Opciones de ${track.title}`}
        aria-haspopup="menu"
        onClick={event => {
          event.stopPropagation();
          const box = event.currentTarget.getBoundingClientRect();
          openMenu(box.right - 260, box.bottom + 4, { x: box.left + box.width / 2, y: box.top + box.height / 2 });
        }}
      >
        <StayIcon name="more" size={22} />
      </button>
    </div>
  );
});
