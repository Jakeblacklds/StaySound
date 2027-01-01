import { memo, useEffect, useMemo, useRef, type RefObject } from 'react';
import type { KaraokeLine } from '../karaoke/karaokeLyrics';
import type { LyricRole } from '../karaoke/lyricFlow';
import { buildRowSweep, sweepableWords, type RowSweep } from '../karaoke/lineSweep';

/** Where the voice is on screen, for the world to light up around it. */
export interface VoiceSpot {
  /** In CSS pixels of the window. */
  x: number;
  y: number;
  /** 0 when nobody is singing; a held note keeps growing. */
  level: number;
  /** The word being held, if this is a long note. */
  held: HTMLElement | null;
}

/** Side bleed of `.karaoke-word-face`, in em. Keep in step with app.css. */
const FACE_BLEED_EM = 0.08;

/** How early the line in the lead starts lighting up. */
const ENTRY_MS = 1_100;

const RTL_TEXT = /[\u0590-\u08ff]/u;

function splitCharacters(value: string): string[] {
  if (typeof Intl.Segmenter === 'function') {
    const segmenter = new Intl.Segmenter(undefined, { granularity: 'grapheme' });
    return Array.from(segmenter.segment(value), part => part.segment);
  }
  return Array.from(value);
}

function isSustainedWord(text: string, begin: number, end: number): boolean {
  const combined = text.replace(/\s+/g, '').trim();
  if (!combined || /[\u4e00-\u9fff\u3040-\u30ff\uac00-\ud7af]/u.test(combined)) return false;
  if (RTL_TEXT.test(combined) || combined.includes('-')) return false;
  const duration = Math.max(0, end - begin);
  const length = splitCharacters(combined).length;
  return duration >= 850
    && duration >= length * 200
    && (length >= 4 || duration / Math.max(1, length) >= 550);
}

interface PlacedWord {
  element: HTMLElement;
  face: HTMLElement;
  sweep: RowSweep;
  /** Start of the painted face along the reading direction. */
  origin: number;
  width: number;
  begin: number;
  end: number;
  sustained: boolean;
  painted: string;
}

/**
 * One lyric line. React only lays it out; the light is written straight to the
 * words on every frame, so it never waits for a render.
 */
export const KaraokeLineView = memo(function KaraokeLineView({
  line,
  role,
  readPosition,
  voiceRef,
}: {
  line: KaraokeLine;
  role: LyricRole;
  /** Lyric time in milliseconds, read once per frame. */
  readPosition: RefObject<() => number>;
  voiceRef: RefObject<VoiceSpot>;
}) {
  const lineRef = useRef<HTMLDivElement | null>(null);
  const roleRef = useRef(role);
  roleRef.current = role;
  const words = useMemo(() => sweepableWords(line).map(word => ({
    ...word,
    text: word.text.trim(),
    sustained: line.words.length > 1 && isSustainedWord(word.text, word.begin, word.end),
  })), [line]);
  const rtl = useMemo(() => words.some(word => RTL_TEXT.test(word.text)), [words]);

  useEffect(() => {
    const root = lineRef.current;
    if (!root) return;
    let placed: PlacedWord[] = [];
    let frame = 0;
    let painted = false;
    let box: DOMRect | null = null;
    let boxAt = 0;
    let entry = '';

    const measure = () => {
      const elements = Array.from(root.querySelectorAll<HTMLElement>('.karaoke-word'));
      const style = getComputedStyle(root);
      const feather = (Number.parseFloat(style.getPropertyValue('--fill-feather')) || 0.8)
        * Number.parseFloat(style.fontSize);
      // Echoes overlap the lead in time, so they carry their own light; and a
      // wrapped line has one light per row.
      const rows = new Map<string, number[]>();
      const boxes = elements.map((element, index) => {
        const box = {
          left: element.offsetLeft,
          width: element.offsetWidth,
          bleed: FACE_BLEED_EM * Number.parseFloat(getComputedStyle(element).fontSize),
        };
        const middle = Math.round((element.offsetTop + element.offsetHeight / 2) / 12);
        const layer = words[index].background ? 'echo' : 'lead';
        const near = [middle, middle - 1, middle + 1]
          .map(row => `${layer}:${row}`)
          .find(key => rows.has(key)) ?? `${layer}:${middle}`;
        rows.set(near, [...(rows.get(near) ?? []), index]);
        return box;
      });
      const next: PlacedWord[] = [];
      for (const row of rows.values()) {
        const rowRight = Math.max(...row.map(index => boxes[index].left + boxes[index].width));
        const start = (index: number) => (
          rtl ? rowRight - boxes[index].left - boxes[index].width : boxes[index].left
        );
        const sweep = buildRowSweep(row.map(index => ({
          begin: words[index].begin,
          end: words[index].end,
          left: start(index),
          right: start(index) + boxes[index].width,
        })), feather);
        for (const index of row) {
          next.push({
            element: elements[index],
            face: elements[index].firstElementChild as HTMLElement,
            sweep,
            origin: start(index) - boxes[index].bleed,
            width: boxes[index].width + 2 * boxes[index].bleed,
            begin: words[index].begin,
            end: words[index].end,
            sustained: words[index].sustained,
            painted: '',
          });
        }
      }
      placed = next;
      painted = false;
    };

    const paint = () => {
      frame = requestAnimationFrame(paint);
      const isLead = roleRef.current === 'lead';
      // A line waiting for its turn is dark and stays dark.
      if (painted && (roleRef.current === 'waiting' || roleRef.current === 'next')) return;
      painted = true;
      const time = readPosition.current();
      let voice: PlacedWord | null = null;
      for (const word of placed) {
        const { head, lead, trail } = word.sweep.at(time);
        // Outside the word the exact place no longer matters: pin it, so words
        // that are fully dark or fully lit cost nothing.
        const local = head - word.origin;
        const from = Math.max(-1, Math.min(word.width + 1, local - trail));
        const to = Math.max(0, Math.min(word.width + trail + lead + 1, local + lead));
        const painted = `${from.toFixed(1)}|${to.toFixed(1)}`;
        if (painted !== word.painted) {
          word.painted = painted;
          const dark = local + lead <= 0;
          const lit = local - trail >= word.width;
          word.face.style.setProperty('--sweep-from', `${dark ? -2 : lit ? word.width + 1 : (local - trail).toFixed(2)}px`);
          word.face.style.setProperty('--sweep-to', `${dark ? -1 : lit ? word.width + 2 : (local + lead).toFixed(2)}px`);
        }
        if (isLead && time >= word.begin && time < word.end) voice = word;
        if (word.sustained) {
          const active = time >= word.begin && time < word.end;
          word.element.classList.toggle('is-active', active);
          const hold = Math.max(0, Math.min(1, (time - word.begin) / (word.end - word.begin)));
          word.element.style.setProperty('--note-hold', hold.toFixed(3));
        }
      }
      // Waiting in the singer's place, the line lights up as its turn arrives.
      const near = isLead ? Math.max(0, Math.min(1, 1 - (line.begin - time) / ENTRY_MS)) : 1;
      const nextEntry = near.toFixed(2);
      if (nextEntry !== entry) {
        entry = nextEntry;
        root.style.setProperty('--entry', entry);
      }
      if (!isLead) return;
      const spot = voiceRef.current;
      if (!voice) {
        spot.level = 0;
        spot.held = null;
        return;
      }
      // The line glides into place, so where it is gets read again now and
      // then; a reading per frame would force a layout per frame.
      const now = performance.now();
      if (!box || now - boxAt > 200) {
        box = root.getBoundingClientRect();
        boxAt = now;
      }
      const { element, sweep, sustained, begin, end } = voice as PlacedWord;
      const along = sweep.at(time).head;
      const row = placed.filter(word => word.sweep === sweep);
      const edge = rtl
        ? Math.max(...row.map(word => word.element.offsetLeft + word.element.offsetWidth)) - along
        : along;
      spot.x = box.left + edge;
      spot.y = box.top + element.offsetTop + element.offsetHeight / 2;
      spot.held = sustained ? element : null;
      spot.level = sustained ? 0.7 + 0.6 * (time - begin) / (end - begin) : 0.7;
    };

    measure();
    paint();
    // Lines change role by transform alone; only the window can resize them.
    const observer = new ResizeObserver(measure);
    observer.observe(root);
    let alive = true;
    void document.fonts?.ready.then(() => { if (alive) measure(); });
    return () => {
      alive = false;
      cancelAnimationFrame(frame);
      observer.disconnect();
    };
  }, [line.begin, readPosition, rtl, voiceRef, words]);

  return (
    <div
      ref={lineRef}
      className={`karaoke-line is-${role}${rtl ? ' is-rtl' : ''}`}
      dir={rtl ? 'rtl' : undefined}
      data-line-id={line.id}
      aria-hidden={role === 'waiting' || role === 'leaving' ? true : undefined}
    >
      {words.map((word, index) => (
        <span key={word.id}>
          <span
            className={[
              'karaoke-word',
              word.background ? 'background-vocal' : '',
              word.sustained ? 'long-note' : '',
            ].filter(Boolean).join(' ')}
          >
            <span className="karaoke-word-face">{word.text}</span>
            {word.sustained ? (
              <span className="karaoke-note-tail" aria-hidden="true">
                <i /><i /><i /><i /><i />
              </span>
            ) : null}
          </span>
          {index < words.length - 1 && !word.part ? ' ' : null}
        </span>
      ))}
    </div>
  );
});
