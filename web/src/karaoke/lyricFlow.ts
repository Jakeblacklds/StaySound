/**
 * Which lines are on stage at a given moment, and in which role.
 *
 * A line takes the lead a little before it is sung: right after the previous
 * one when there is a breath between them, so the singer can read ahead, or
 * at the very last moment when they run into each other. Long silences belong
 * to the world behind, with no lyric at all.
 */
import type { KaraokeLine } from './karaokeLyrics';

export type LyricRole =
  /** Being sung, or next in line and already in the singer's place. */
  | 'lead'
  /** Another voice still finishing its line above the lead. */
  | 'echo'
  /** Sung, on its way out. */
  | 'leaving'
  /** The one after the lead, small. */
  | 'next'
  /** Laid out but not shown yet, so it can arrive without a hitch. */
  | 'waiting';

export interface LyricFlow {
  /** Index of the line in the lead; -1 before the first one arrives. */
  lead: number;
  /** The lead has been sung and nothing follows for a while. */
  resting: boolean;
  /** The world has the screen: an intro, a break or the end of the song. */
  solo: 'intro' | 'break' | 'outro' | null;
  /** How much of that silence has gone by, 0..1. */
  soloProgress: number;
}

/** A silence at least this long is a scene of its own. */
const BREAK_MS = 6_000;
/** How early a line comes back after one of those. */
const RETURN_MS = 2_000;
/** Time a finished line stays before the next one takes its place. */
const HOLD_MS = 320;
/** Two lines sung without a breath still need a moment to change places. */
const MIN_LEAD_MS = 110;
/** A sung line lingers this long when nothing replaces it. */
const LINGER_MS = 900;
/** Voices overlapping by less than this are just loose timing. */
const OVERLAP_MS = 350;

/** The moment each line takes the lead. */
export function leadTimes(lines: readonly KaraokeLine[]): number[] {
  const times: number[] = [];
  lines.forEach((line, index) => {
    const previousEnd = index ? lines[index - 1].end : 0;
    const gap = line.begin - previousEnd;
    let time = line.begin - MIN_LEAD_MS;
    if (gap >= BREAK_MS) time = line.begin - RETURN_MS;
    else if (!index) time = -Infinity;
    else if (gap > MIN_LEAD_MS) time = Math.min(time, previousEnd + Math.min(HOLD_MS, gap * 0.5));
    times.push(index ? Math.max(time, times[index - 1] + 1) : time);
  });
  return times;
}

export function lyricFlowAt(
  lines: readonly KaraokeLine[],
  leads: readonly number[],
  time: number,
  duration: number,
): LyricFlow {
  let lead = -1;
  let low = 0;
  let high = leads.length - 1;
  while (low <= high) {
    const middle = (low + high) >> 1;
    if (leads[middle] <= time) {
      lead = middle;
      low = middle + 1;
    } else high = middle - 1;
  }
  const from = lead < 0 ? 0 : lines[lead].end + LINGER_MS;
  const until = lead + 1 < lines.length ? leads[lead + 1] : duration;
  const resting = lead < 0 || time >= from;
  const nextBegin = lines[lead + 1]?.begin ?? Infinity;
  const silence = nextBegin - (lead < 0 ? 0 : lines[lead].end);
  const isSolo = lines.length > 0 && resting && silence >= BREAK_MS;
  const progress = Number.isFinite(until) && until > from ? (time - from) / (until - from) : 0;
  return {
    lead,
    resting: isSolo,
    solo: !isSolo ? null : lead < 0 ? 'intro' : lead + 1 < lines.length ? 'break' : 'outro',
    soloProgress: Math.max(0, Math.min(1, progress)),
  };
}

/** The lines worth keeping on stage, and what each one is doing. */
export function lyricRoles(
  lines: readonly KaraokeLine[],
  flow: LyricFlow,
  time: number,
): Array<{ index: number; role: LyricRole }> {
  const roles: Array<{ index: number; role: LyricRole }> = [];
  const { lead, resting } = flow;
  const add = (index: number, role: LyricRole) => {
    if (index >= 0 && index < lines.length) roles.push({ index, role });
  };
  const overlaps = lead > 0
    && lines[lead - 1].end > time
    && lines[lead - 1].end - lines[lead].begin > OVERLAP_MS;
  add(lead - 1, overlaps && !resting ? 'echo' : 'leaving');
  add(lead, resting ? 'leaving' : 'lead');
  add(lead + 1, resting || (lead >= 0 && lines[lead + 1]?.begin - lines[lead].end >= BREAK_MS) ? 'waiting' : 'next');
  add(lead + 2, 'waiting');
  return roles;
}
