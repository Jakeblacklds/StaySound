/**
 * The karaoke fill as one light travelling along a row of words.
 *
 * Every word used to run its own wipe, so the light stopped at the end of a
 * word and started over in the next one. Here a row has a single head: it
 * crosses the spaces, keeps its speed from one word to the next, and its soft
 * edge can be leaving one word while it is already entering the following one.
 *
 * Pure on purpose: the view measures the words, this says where the light is.
 */

import type { KaraokeLine, KaraokeWord } from './karaokeLyrics';

export interface SweepWord {
  begin: number;
  end: number;
  /** Edges along the reading direction, in pixels from the start of the row. */
  left: number;
  right: number;
}

export interface SweepPoint {
  /** Where the light is: letters here are half lit. */
  head: number;
  /** Soft edge ahead of the head; shorter while the singer holds. */
  lead: number;
  /** Soft edge behind the head. */
  trail: number;
}

export interface RowSweep {
  at(timeMs: number): SweepPoint;
}

const LEAD_SHARE = 0.45;
/** A shorter gap than this is sung in one breath: the light never waits. */
const LEGATO_GAP_MS = 60;
/** From this gap on, the next word stays dark until its turn. */
const HOLD_GAP_MS = 280;
/** How early the light starts leaning into a word that follows a pause. */
const PRE_WIPE_MS = 150;
/** Time the soft edge takes to clear the last letters of a row. */
const RELEASE_MS = 220;

function smooth(value: number): number {
  const t = Math.max(0, Math.min(1, value));
  return t * t * (3 - 2 * t);
}

export function buildRowSweep(words: SweepWord[], featherPx: number): RowSweep {
  const leadPx = featherPx * LEAD_SHARE;
  const trailPx = featherPx - leadPx;

  // Lyrics overlap by a few milliseconds all the time; the head cannot.
  const begin: number[] = [];
  const end: number[] = [];
  words.forEach((word, index) => {
    begin[index] = Math.max(word.begin, index ? end[index - 1] : -Infinity);
    end[index] = Math.max(word.end, begin[index] + 1);
    const next = words[index + 1];
    if (next && (next.begin < end[index] || next.begin - end[index] < LEGATO_GAP_MS)) {
      end[index] = Math.max(begin[index] + 1, next.begin);
    }
  });

  const times: number[] = [];
  const xs: number[] = [];
  const knot = (time: number, x: number) => {
    const last = times.length - 1;
    if (last >= 0 && time <= times[last]) {
      xs[last] = Math.max(xs[last], x);
      return;
    }
    times.push(time);
    xs.push(last >= 0 ? Math.max(xs[last], x) : x);
  };
  const lastWord = words.length - 1;
  knot(begin[0] - PRE_WIPE_MS, words[0].left - leadPx);
  words.forEach((word, index) => {
    knot(begin[index], word.left);
    // The space is crossed during the gap, or as part of the word when legato.
    knot(end[index], index < lastWord && begin[index + 1] <= end[index]
      ? words[index + 1].left
      : word.right);
  });
  knot(end[lastWord] + RELEASE_MS, words[lastWord].right + trailPx);

  // Monotone cubic (Fritsch–Carlson): speed is continuous across words, and
  // the light never overshoots a syllable or moves backwards.
  const secants = xs.slice(1).map((x, index) => (x - xs[index]) / (times[index + 1] - times[index]));
  const slopes = xs.map((_, index) => {
    if (index === 0) return secants[0];
    if (index === xs.length - 1) return 0;
    const before = secants[index - 1];
    const after = secants[index];
    if (before <= 0 || after <= 0) return 0;
    const spanBefore = times[index] - times[index - 1];
    const spanAfter = times[index + 1] - times[index];
    const w1 = 2 * spanAfter + spanBefore;
    const w2 = spanAfter + 2 * spanBefore;
    return (w1 + w2) / (w1 / before + w2 / after);
  });

  const headAt = (time: number): number => {
    const last = times.length - 1;
    if (time <= times[0]) return xs[0];
    if (time >= times[last]) return xs[last];
    let low = 0;
    let high = last;
    while (high - low > 1) {
      const middle = (low + high) >> 1;
      if (times[middle] <= time) low = middle;
      else high = middle;
    }
    const span = times[high] - times[low];
    const u = (time - times[low]) / span;
    const u2 = u * u;
    const u3 = u2 * u;
    return xs[low] * (2 * u3 - 3 * u2 + 1)
      + span * slopes[low] * (u3 - 2 * u2 + u)
      + xs[high] * (3 * u2 - 2 * u3)
      + span * slopes[high] * (u3 - u2);
  };

  return {
    at(time) {
      const head = headAt(time);
      let lead = leadPx;
      let index = 0;
      while (index < lastWord && begin[index + 1] <= time) index += 1;
      if (index < lastWord) {
        const nextBegin = begin[index + 1];
        const hold = smooth((nextBegin - end[index] - LEGATO_GAP_MS) / (HOLD_GAP_MS - LEGATO_GAP_MS));
        if (hold > 0) {
          const room = Math.max(0, words[index + 1].left - head);
          const held = Math.min(leadPx, room);
          const lean = leadPx * smooth((time - (nextBegin - PRE_WIPE_MS)) / PRE_WIPE_MS);
          lead += (Math.max(held, lean) - leadPx) * hold;
        }
      }
      return { head, lead, trail: trailPx };
    },
  };
}

/** A line-synced lyric has no word times; this pace keeps its light believable. */
const MS_PER_CHARACTER = 105;

/**
 * Splits a line that only has one timed block into words that share its time by
 * length, so the light follows the reading order when the text wraps.
 */
export function sweepableWords(line: KaraokeLine): KaraokeWord[] {
  if (line.words.length !== 1) return line.words;
  const [block] = line.words;
  const texts = block.text.trim().split(/\s+/);
  if (texts.length < 2) return line.words;
  const total = texts.reduce((sum, text) => sum + text.length + 1, 0);
  const duration = Math.min(block.end - block.begin, total * MS_PER_CHARACTER);
  let used = 0;
  return texts.map((text, index) => {
    const begin = block.begin + duration * used / total;
    used += text.length + 1;
    return {
      ...block,
      id: `${block.id}-${index}`,
      text,
      begin,
      end: block.begin + duration * used / total,
      part: false,
    };
  });
}
