import { useEffect, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import type { KaraokeLine } from '../karaoke/karaokeLyrics';
import type { LyricRole } from '../karaoke/lyricFlow';
import type { LyricBox } from '../karaoke/world/worldRenderer';
import { KaraokeLineView, type VoiceSpot } from './KaraokeLineView';

/** Size of each role next to the lead, which is laid out at full size. */
const ROLE_SCALE: Record<LyricRole, number> = {
  lead: 1,
  echo: 0.46,
  leaving: 0.86,
  next: 0.42,
  waiting: 0.38,
};

/** Space between lines, as a share of the lead's font size. */
const LINE_GAP = 0.62;

/** Tallest the lead can get, as a share of the stage. */
const MAX_LEAD_SHARE = 0.56;

interface Place {
  y: number;
  scale: number;
  /** Just laid out: it appears where it belongs instead of travelling there. */
  fresh: boolean;
}

/**
 * The lyric as one continuous movement. Every line is laid out once at its full
 * size and only ever moved and scaled, so the next line grows into the lead
 * instead of being swapped for a bigger copy of itself.
 */
export function KaraokeLyricStage({
  lines,
  roles,
  readPosition,
  voiceRef,
  boxRef,
}: {
  lines: KaraokeLine[];
  /** The lines on stage. A new array only when one of them changes. */
  roles: Array<{ index: number; role: LyricRole }>;
  readPosition: RefObject<() => number>;
  voiceRef: RefObject<VoiceSpot>;
  /** Published for the world, which keeps this part of the room quiet. */
  boxRef: RefObject<LyricBox>;
}) {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const holders = useRef(new Map<number, HTMLDivElement>());
  const [places, setPlaces] = useState(() => new Map<number, Place>());
  const placedRef = useRef(places);
  const [size, setSize] = useState(0);

  useEffect(() => {
    const stage = stageRef.current;
    if (!stage) return;
    const observer = new ResizeObserver(() => setSize(stage.clientWidth * 10_000 + stage.clientHeight));
    observer.observe(stage);
    let alive = true;
    void document.fonts?.ready.then(() => { if (alive) setSize(current => current + 0.5); });
    return () => {
      alive = false;
      observer.disconnect();
    };
  }, []);

  useLayoutEffect(() => {
    const stage = stageRef.current;
    if (!stage) return;
    const heightOf = (index: number) => holders.current.get(index)?.offsetHeight ?? 0;
    const leadEntry = roles.find(entry => entry.role === 'lead');
    const leadNatural = leadEntry ? heightOf(leadEntry.index) : 0;
    // A very long phrase steps back a little so the whole of it fits.
    const fit = leadNatural ? Math.min(1, stage.clientHeight * MAX_LEAD_SHARE / leadNatural) : 1;
    const leadHeight = leadNatural * fit;
    const first = holders.current.values().next().value;
    const gap = LINE_GAP * (first ? Number.parseFloat(getComputedStyle(first).fontSize) : 80);
    const nextEntry = roles.find(entry => entry.role === 'next');
    const nextHeight = nextEntry ? heightOf(nextEntry.index) * ROLE_SCALE.next : 0;
    // Lead and next are centred together, leaning towards the lead.
    const lift = nextEntry ? -(nextHeight + gap) * 0.28 : 0;
    const placed = new Map<number, Place>();
    const known = placedRef.current;
    for (const { index, role } of roles) {
      const scale = ROLE_SCALE[role] * (role === 'lead' ? fit : 1);
      const half = heightOf(index) * scale / 2;
      let y = lift;
      if (role === 'next') y = lift + leadHeight / 2 + gap + half;
      if (role === 'waiting') y = lift + leadHeight / 2 + gap * 1.7 + nextHeight + half;
      if (role === 'echo') y = lift - leadHeight / 2 - gap * 0.8 - half;
      if (role === 'leaving') y = lift - leadHeight / 2 - gap * 0.35 - half;
      placed.set(index, { y, scale, fresh: !known.has(index) });
    }
    placedRef.current = placed;
    setPlaces(placed);

    const box = boxRef.current;
    const bounds = stage.getBoundingClientRect();
    const reading = roles.filter(({ role }) => role === 'lead' || role === 'next' || role === 'echo');
    box.presence = reading.length ? 1 : 0;
    if (!reading.length) return;
    let top = Infinity;
    let bottom = -Infinity;
    let width = 0;
    for (const { index } of reading) {
      const { y, scale } = placed.get(index)!;
      const half = heightOf(index) * scale / 2;
      top = Math.min(top, y - half);
      bottom = Math.max(bottom, y + half);
      width = Math.max(width, (holders.current.get(index)?.offsetWidth ?? 0) * scale);
    }
    const middle = bounds.top + bounds.height / 2 + (top + bottom) / 2;
    box.x = (bounds.left + bounds.width / 2) / window.innerWidth;
    box.y = 1 - middle / window.innerHeight;
    box.halfWidth = width / 2 / window.innerWidth;
    box.halfHeight = (bottom - top) / 2 / window.innerHeight;
  }, [roles, size, boxRef]);

  useEffect(() => () => { boxRef.current.presence = 0; }, [boxRef]);

  return (
    <div className="karaoke-lyric-stage" ref={stageRef}>
      {roles.map(({ index, role }) => {
        const place = places.get(index);
        return (
          <div
            key={lines[index].id}
            ref={element => {
              if (element) holders.current.set(index, element);
              else holders.current.delete(index);
            }}
            className={`karaoke-line-holder is-${role}${!place ? ' is-unplaced' : place.fresh ? ' is-fresh' : ''}`}
            style={{
              transform: `translate(-50%, -50%) translate3d(0, ${(place?.y ?? 0).toFixed(1)}px, 0) scale(${place?.scale ?? ROLE_SCALE[role]})`,
            }}
          >
            <KaraokeLineView
              line={lines[index]}
              role={role}
              readPosition={readPosition}
              voiceRef={voiceRef}
            />
          </div>
        );
      })}
    </div>
  );
}
