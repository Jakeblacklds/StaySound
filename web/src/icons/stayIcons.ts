/**
 * StaySound's icon language. Source of truth for web/Tauri; the Android port
 * (modules/player-chrome/.../StayIcons.kt) is pinned to it by a golden fixture
 * (scripts/tests/stay-icons-golden-cases.ts → StayIconsGoldenTest). Change both together.
 *
 * At 24 units the main stroke is 2. Short secondary marks are optically lighter.
 * The track lines echo the angled ends of the S.
 * Negative space separates overlapping forms even on top of album artwork.
 *
 * How an icon moves depends on what it is ({@link ROLES}):
 *  - "state": its pose follows `state` (selected tab, shuffle on, loved) and holds while it lasts;
 *    the host springs `state`, so turning on overshoots a little and turning off returns home;
 *  - "action": a tap plays `flourish` 0→1 once and it completes, resting where it started;
 *  - "morph": `state` turns one icon into another (play ↔ pause);
 *  - "still": status marks and decorations never move.
 * `press` gives under the finger for everything interactive and swings past rest on release.
 */

/** Drawing surface. Transforms pre-concatenate like Canvas; shape calls append to one current path. */
export interface IconPen {
  save(): void;
  restore(): void;
  translate(x: number, y: number): void;
  rotate(degrees: number, px: number, py: number): void;
  scale(sx: number, sy: number, px: number, py: number): void;
  skewX(k: number): void;
  begin(): void;
  moveTo(x: number, y: number): void;
  lineTo(x: number, y: number): void;
  quadTo(x1: number, y1: number, x: number, y: number): void;
  cubicTo(x1: number, y1: number, x2: number, y2: number, x: number, y: number): void;
  /** Appends an arc of the circle (cx, cy, r); clockwise for positive sweep (degrees, y down). */
  arc(cx: number, cy: number, r: number, start: number, sweep: number): void;
  circle(cx: number, cy: number, r: number): void;
  roundRect(left: number, top: number, right: number, bottom: number, radius: number): void;
  /** Appends SVG path data (used for the S mark, authored in its own 1024 space). */
  svgPath(d: string): void;
  close(): void;
  stroke(width: number, opacity?: number): void;
  fill(opacity?: number): void;
  /** Fill plus a round-joined stroke, which softens hard polygon corners. */
  solid(round?: number, opacity?: number): void;
  /** Strokes the leading `end` fraction (0..1) of the current path. */
  strokeTrim(width: number, end: number): void;
}

const W = 2;
/** Run per unit of height of the logo's terminal cut (its ends are sliced at 40°). */
export const CUT = 1.19175;
const DIAGONAL = 0.70710677;

/** GitHub's mark, in its own 24-unit box. */
export const GITHUB_MARK =
  'M12 .297c-6.63 0-12 5.373-12 12 0 5.303 3.438 9.8 8.205 11.385.6.113.82-.258.82-.577 0-.285-.01-1.04-.015-2.04-3.338.724-4.042-1.61-4.042-1.61C4.422 18.07 3.633 17.7 3.633 17.7c-1.087-.744.084-.729.084-.729 1.205.084 1.838 1.236 1.838 1.236 1.07 1.835 2.809 1.305 3.495.998.108-.776.417-1.305.76-1.605-2.665-.3-5.466-1.332-5.466-5.93 0-1.31.465-2.38 1.235-3.22-.135-.303-.54-1.523.105-3.176 0 0 1.005-.322 3.3 1.23.96-.267 1.98-.399 3-.405 1.02.006 2.04.138 3 .405 2.28-1.552 3.285-1.23 3.285-1.23.645 1.653.24 2.873.12 3.176.765.84 1.23 1.91 1.23 3.22 0 4.61-2.805 5.625-5.475 5.92.42.36.81 1.096.81 2.22 0 1.606-.015 2.896-.015 3.286 0 .315.21.69.825.57C20.565 22.092 24 17.592 24 12.297c0-6.627-5.373-12-12-12';

/** assets/images/icon.png traced in its 1024 space, centred on (503, 511). */
export const S_MARK =
  'M198 510C250 508 280 500 300 490C380 440 430 340 580 320L808 320L715 400C700 412 680 418 660 418'
  + 'L515 418C470 418 452 448 458 470C462 486 478 493 495 493L690 493C715 495 722 515 715 535'
  + 'C700 570 650 640 560 680C520 698 470 702 430 702L232 702L365 592L490 592C540 592 568 565 572 540'
  + 'C574 522 560 512 540 512L198 512Z';

// ── beats ───────────────────────────────────────────────────────────────────────────────
/** Local 0..1 progress of a beat that starts at `start` and lasts `duration` of the flourish. */
export const seg = (f: number, start: number, duration: number) => Math.min(1, Math.max(0, (f - start) / duration));
/** One arc up and back down; zero outside its beat. */
export function hop(f: number, start: number, duration: number) {
  const u = seg(f, start, duration);
  return u <= 0 || u >= 1 ? 0 : Math.sin(Math.PI * u);
}
/** A decaying one-and-a-half swing; zero outside its beat. */
export function wobble(f: number, start: number, duration: number) {
  const u = seg(f, start, duration);
  return u <= 0 || u >= 1 ? 0 : Math.exp(-4.2 * u) * Math.sin(2 * Math.PI * 1.6 * u);
}
const outCubic = (u: number) => 1 - (1 - u) ** 3;
const inOut = (u: number) => (u < 0.5 ? 4 * u * u * u : 1 - (-2 * u + 2) ** 3 / 2);
function outBack(u: number) { const c = 1.7; const v = u - 1; return 1 + (c + 1) * v * v * v + c * v * v; }
const mix = (a: number, b: number, t: number) => a + (b - a) * t;
const clamp01 = (v: number) => Math.min(1, Math.max(0, v));
/** 0 at both ends of a state change and 1 halfway: motion that only exists while an icon changes pose. */
const between = (s: number) => { const t = clamp01(s); return 4 * t * (1 - t); };
/** Pulls back before it goes: a dip below zero, then the hop. Zero outside its beat. */
const windup = (f: number, start: number, duration: number) => hop(f, start + duration * 0.3, duration * 0.7) - 0.35 * hop(f, start, duration * 0.3);

// ── catalogue ───────────────────────────────────────────────────────────────────────────
const ALIASES: Record<string, string> = {
  'chevron-down': 'down', 'chevron-right': 'forward', 'arrow-left': 'back',
  'dots-horizontal': 'more', 'dots-vertical': 'more-vertical',
  'heart-outline': 'heart', 'trash-can-outline': 'trash',
  'playlist-play': 'queue', 'playlist-music': 'lyrics', 'playlist-plus': 'playlist-add',
  'layers-outline': 'layers', 'format-font': 'font', magnify: 'search',
  'account-music': 'artist', person: 'artist', album: 'disc', 'music-note': 'music',
  'share-variant': 'share', 'star-four-points': 'stardust', cricket: 'neon',
  candle: 'ember', water: 'silk', blur: 'aurora', 'spotlight-beam': 'columns',
  'sine-wave': 'caustics', 'diamond-stone': 'refraction',
  'circle-outline': 'circle', done: 'check', success: 'check', 'skip-next': 'next',
  'skip-previous': 'previous', 'repeat-once': 'repeat-one',
};

export const KINDS = [
  'back', 'forward', 'down', 'close', 'add', 'more', 'more-vertical', 'check', 'search',
  'settings', 'refresh', 'download', 'heart', 'trash', 'drag', 'queue', 'lyrics', 'playlist',
  'playlist-add', 'disc', 'artist', 'music', 'edit', 'playing', 'play', 'pause', 'shuffle',
  'next', 'previous', 'error', 'alert', 'warning', 'info', 'equalizer', 'share', 'layers',
  'check-circle', 'circle', 'font', 'stardust', 'aurora', 'neon', 'ember', 'silk', 'columns',
  'caustics', 'refraction',
  // Dock, transport and desktop-only kinds.
  'tab-home', 'tab-library', 'tab-search', 'tab-playlists', 'play-pause', 'repeat', 'repeat-one',
  'volume', 'volume-mute', 'mic', 'seek-back', 'seek-forward', 'keyboard', 'phone', 'folder',
  'sync', 'spinner', 'undo', 'redo', 'history', 'fullscreen',
  // The one mark that is not ours: it has to be recognised, so it keeps its own shape.
  'github',
] as const;
export type StayIconKind = (typeof KINDS)[number];
export type StayIconRole = 'state' | 'action' | 'morph' | 'still';

/** What each icon's motion means. Kinds not listed are actions. */
export const ROLES: Partial<Record<StayIconKind, StayIconRole>> = {
  // Held poses: a tab while its screen is open, a toggle while it is on.
  'tab-home': 'state', 'tab-library': 'state', 'tab-search': 'state', 'tab-playlists': 'state',
  heart: 'state', shuffle: 'state', repeat: 'state', 'repeat-one': 'state', 'check-circle': 'state',
  circle: 'state', mic: 'state', volume: 'state', playing: 'state',
  'play-pause': 'morph', fullscreen: 'morph',
  drag: 'still', error: 'still', alert: 'still', warning: 'still', info: 'still', spinner: 'still',
  keyboard: 'still', phone: 'still', folder: 'still', github: 'still', font: 'still',
};
// These actions also appear in selectors. A plain action keeps state zero and its tap motion.
export const SELECTABLE_ACTIONS = new Set<StayIconKind>([
  'lyrics', 'queue', 'settings', 'download', 'music', 'artist', 'disc', 'add',
  'stardust', 'aurora', 'neon', 'ember', 'silk', 'columns', 'caustics', 'refraction',
]);
export const roleOf = (kind: StayIconKind): StayIconRole => ROLES[kind] ?? 'action';
/** Kinds that play their flourish once per tap. State, morph and still icons never do. */
export const ANIMATED = new Set<string>(KINDS.filter(kind => roleOf(kind) === 'action'));
/**
 * State icons that also play an arrival when they take their pose (a tab whose screen opens):
 * the host runs flourish 0→1 over ARRIVAL_MS and starts the state spring ARRIVAL_DELAY_MS later,
 * so the anticipation reads before the pose. Arrival beats are 0 at both ends of the flourish.
 */
export const ARRIVES = new Set<string>(['tab-home', 'tab-library', 'tab-search', 'tab-playlists']);
export const ARRIVAL_MS = 900;
export const ARRIVAL_DELAY_MS = 110;

const KIND_SET = new Set<string>(KINDS);
export function resolveIcon(name: string): StayIconKind | null {
  const kind = ALIASES[name] ?? name;
  return KIND_SET.has(kind) ? (kind as StayIconKind) : null;
}
/**
 * The state an icon shows when nobody drives it: a heart named "heart" is filled, and a shuffle
 * or repeat used as a plain button (play shuffled) shows its "on" pose so it reads at a glance.
 */
export function stateOf(name: string) {
  return name === 'heart' || name === 'check-circle' || name === 'shuffle' || name === 'repeat'
    || name === 'repeat-one' || name === 'repeat-once' || name === 'volume' ? 1 : 0;
}

const EQ_KNOB = [14.5, 8, 12];
const PLAYING = [8, 15, 11, 6];
const AURORA = [1, 0.8, 0.6];
const COLUMNS = [10, 16, 12];
const PLAYLIST_HEADS = [20.8, 12.6, 9.7];

export function drawStayIcon(pen: IconPen, kind: StayIconKind, press = 0, flourish = 1, state = 0): void {
  const p = press;
  const f = flourish;
  const s = state;
  pen.save();
  // Every interactive icon gives subtly under the finger; still marks don't.
  const squash = roleOf(kind) === 'still' ? 0 : p;
  pen.scale(1 - 0.07 * squash, 1 - 0.07 * squash, 12, 12);
  // Let the spring overshoot the silhouette, but keep fills and stroke trims within 0..1.
  const active = clamp01(s);
  if (SELECTABLE_ACTIONS.has(kind) && s !== 0) {
    const lift = between(s);
    const size = 1 + 0.04 * active + 0.06 * lift + 0.35 * (s - active);
    pen.translate(0, -0.85 * lift);
    pen.scale(size, size - 0.065 * lift, 12, 12);
  }
  switch (kind) {
    case 'back': pen.scale(-1, 1, 12, 12); chevron(pen, p, f); break;
    case 'forward': chevron(pen, p, f); break;
    case 'down': {
      const y = 0.8 * p + 2.0 * hop(f, 0, 0.4) - 0.5 * hop(f, 0.4, 0.25);
      pen.begin(); pen.moveTo(5.4, 9 + y); pen.lineTo(12, 15 + y); pen.lineTo(18.6, 9 + y); pen.stroke(2.1);
    } break;
    case 'close': case 'add': {
      if (kind === 'add') pen.rotate(45 * s, 12, 12);
      pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 12, 12);
      pen.begin();
      if (kind === 'close') { pen.moveTo(5.8, 5.8); pen.lineTo(18.2, 18.2); pen.moveTo(18.2, 5.8); pen.lineTo(5.8, 18.2); }
      else { pen.moveTo(12, 4); pen.lineTo(12, 20); pen.moveTo(4, 12); pen.lineTo(20, 12); }
      pen.stroke(2.1);
    } break;
    case 'more': case 'more-vertical':
      if (kind === 'more-vertical') pen.rotate(90, 12, 12);
      // A refined wave runs through three crisp dots: each hops and settles softly.
      for (let i = 0; i <= 2; i++) {
        const jump = hop(f, 0.08 + i * 0.1, 0.32); const land = hop(f, 0.32 + i * 0.1, 0.16);
        const y = -2.8 * jump; const sq = 0.22 * land - 0.14 * jump;
        const cx = 5 + i * 7; const r = 1.8;
        pen.begin();
        pen.roundRect(cx - r * (1 + sq), 12 + y - r * (1 - sq), cx + r * (1 + sq), 12 + y + r * (1 - sq), r * (1 - Math.abs(sq)));
        pen.fill();
      } break;
    case 'check': {
      pen.begin(); pen.moveTo(4, 12.2); pen.lineTo(9.5, 17.5); pen.lineTo(20, 6.5);
      pen.strokeTrim(2.25, outCubic(seg(f, 0, 0.45)));
    } break;
    case 'check-circle': case 'circle': {
      const pulse = 1 + 0.09 * between(s) + 0.32 * (s - active);
      pen.scale(pulse, pulse, 12, 12);
      pen.rotate(-14 * between(s), 12, 12);
      pen.begin(); pen.circle(12, 12, 9);
      if (s > 0) pen.fill(0.3 * active);
      pen.stroke(W);
      if (kind === 'check-circle') {
        pen.begin(); pen.moveTo(7.8, 12.2); pen.lineTo(10.7, 15); pen.lineTo(16.5, 9);
        pen.strokeTrim(2.45, active);
      } else if (s > 0) {
        pen.begin(); pen.circle(12, 12, 4.6 * s); pen.fill();
      }
    } break;
    case 'search': case 'tab-search': {
      const tab = kind === 'tab-search';
      const t = tab ? clamp01(s) : 0;
      const sweep = hop(f, 0.12, 0.5);
      const scan = wobble(f, 0.28, 0.7);
      pen.translate(0.95 * scan - 0.45 * p, -0.8 * sweep);
      pen.rotate(-9 * sweep + 6 * scan, 12, 12);
      const r = 6.9 + 0.35 * t;
      if (tab) twinkle(pen, 10.5, 10.5, 4.35, s);
      pen.begin(); pen.circle(10.5, 10.5, r);
      if (t > 0) pen.fill(0.22 * t);
      pen.stroke(W + 0.3 * t);
      const joint = 10.5 + r * DIAGONAL;
      pen.begin(); pen.moveTo(joint, joint); pen.lineTo(20.4, 20.4); pen.stroke(2.65);
      const glint = sweep * (1 - t);
      if (glint > 0) {
        pen.begin(); pen.arc(10.5, 10.5, r - 3.1, 197 + 50 * sweep, 53); pen.stroke(1.75, glint);
      }
    } break;
    case 'settings': {
      // Six scallops with a circular bore. Rotate about the bore on release.
      pen.rotate(32 * windup(f, 0, 0.72) - 9 * p, 12, 12);
      pen.begin(); pen.moveTo(10.8, 2.6); pen.lineTo(13.2, 2.6);
      pen.cubicTo(15.2, 2.6, 14.5, 5.5, 17.8, 5.1);
      pen.quadTo(19.1, 4.9, 19.8, 6.1); pen.lineTo(21, 8.2);
      pen.cubicTo(22, 9.9, 18.7, 10.5, 20.7, 13.4);
      pen.quadTo(21.7, 14.6, 21, 15.8); pen.lineTo(19.8, 17.9);
      pen.cubicTo(18.8, 19.6, 16.2, 17.3, 14.8, 20.3);
      pen.quadTo(14.3, 21.4, 13.2, 21.4); pen.lineTo(10.8, 21.4);
      pen.quadTo(9.7, 21.4, 9.2, 20.3);
      pen.cubicTo(7.8, 17.3, 5.2, 19.6, 4.2, 17.9); pen.lineTo(3, 15.8);
      pen.quadTo(2.3, 14.6, 3.3, 13.4);
      pen.cubicTo(5.3, 10.5, 2, 9.9, 3, 8.2); pen.lineTo(4.2, 6.1);
      pen.quadTo(4.9, 4.9, 6.2, 5.1);
      pen.cubicTo(9.5, 5.5, 8.8, 2.6, 10.8, 2.6); pen.close(); pen.stroke(W);
      pen.begin(); pen.circle(12, 12, 3.35); pen.stroke(W);
      if (active > 0) pen.fill(active);
    } break;
    case 'equalizer': {
      for (let i = 0; i <= 2; i++) {
        const x = 5 + i * 7;
        const y = EQ_KNOB[i] + 2.6 * wobble(f, i * 0.1, 0.68);
        pen.begin(); pen.moveTo(x, 4); pen.lineTo(x, y - 3.5);
        pen.moveTo(x, y + 3.5); pen.lineTo(x, 20); pen.stroke(1.85);
        pen.begin(); pen.roundRect(x - 2.65, y - 1.55, x + 2.65, y + 1.55, 1.2); pen.fill();
      }
    } break;
    case 'refresh': case 'sync': {
      const sync = kind === 'sync';
      const turn = sync ? 180 : 360;
      pen.rotate(turn * (outCubic(seg(f, 0, 0.7)) - 1) + 22 * p, 12, 12);
      const start = sync ? 174 : 14;
      for (let i = 0; i <= 1; i++) {
        pen.begin(); pen.arc(12, 12, 8, start, 324 - start); pen.stroke(W);
        pen.begin(); pen.moveTo(14.3, 7.4); pen.lineTo(18.8, 7.4); pen.lineTo(18.8, 2.9); pen.stroke(W);
        if (!sync) break;
        pen.rotate(180, 12, 12);
      }
    } break;
    case 'spinner': {
      for (let i = 0; i <= 7; i++) {
        pen.begin(); pen.moveTo(12, 3); pen.lineTo(12, 6.4); pen.stroke(2.35, 1 - 0.11 * i);
        pen.rotate(-45, 12, 12);
      }
    } break;
    case 'download': case 'share': {
      const up = kind === 'share';
      const dir = up ? -1 : 1;
      if (!up) twinkle(pen, 19.4, 5, 3.45, s);
      const toss = dir * (0.6 * p + 1.9 * windup(f, 0, 0.44));
      const land = hop(f, 0.3, 0.28);
      pen.save(); pen.translate(0, toss);
      if (up) pen.scale(1, -1, 12, 9);
      pen.begin(); pen.moveTo(12, 3); pen.lineTo(12, 15);
      pen.moveTo(7.4, 10.6); pen.lineTo(12, 15); pen.lineTo(16.6, 10.6); pen.stroke(2.15);
      pen.restore();
      pen.translate(0, dir * 0.65 * land);
      const rim = up ? 11.5 : 15;
      pen.begin(); pen.moveTo(3.5, rim); pen.lineTo(3.5, 16.5);
      pen.quadTo(3.5, 20.5, 7.5, 20.5); pen.lineTo(16.5, 20.5);
      pen.quadTo(20.5, 20.5, 20.5, 16.5); pen.lineTo(20.5, rim); pen.stroke(W);
    } break;
    case 'heart': {
      // Loved: swells cleanly with a subtle beat and settles filled; stays filled while loved.
      const t = clamp01(s); const mid = between(s);
      const beat = 0.94 + 0.06 * s + 0.12 * mid;
      pen.rotate(-5 * mid, 12, 20.0);
      pen.scale(beat, beat, 12, 12.2);
      pen.begin(); heart(pen); pen.stroke(W);
      if (t > 0) {
        // Opposite winding cuts a glint through the heart, even over a moving cover.
        sparkPath(pen, 15.9, 9.1, 3.35 * t);
        pen.fill(t);
      }
    } break;
    case 'trash': {
      const lift = hop(f, 0, 0.48);
      pen.save(); pen.translate(0, -lift); pen.rotate(-12 * lift, 5, 6);
      pen.begin(); pen.moveTo(3.5, 6); pen.lineTo(20.5, 6);
      pen.moveTo(9, 6); pen.quadTo(9, 3, 11, 3); pen.lineTo(13, 3);
      pen.quadTo(15, 3, 15, 6); pen.stroke(W);
      pen.restore();
      pen.begin(); pen.moveTo(5.2, 6); pen.lineTo(6, 17.4);
      pen.quadTo(6.25, 21, 9.8, 21); pen.lineTo(14.2, 21);
      pen.quadTo(17.75, 21, 18, 17.4); pen.lineTo(18.8, 6); pen.stroke(W);
      pen.begin(); pen.moveTo(10, 10.4); pen.lineTo(10.2, 16.5);
      pen.moveTo(14, 10.4); pen.lineTo(13.8, 16.5); pen.stroke(1.75);
    } break;
    case 'drag': {
      pen.begin(); pen.moveTo(5, 9.5); pen.lineTo(19, 9.5);
      pen.moveTo(5, 14.5); pen.lineTo(19, 14.5); pen.stroke(W);
    } break;
    case 'queue': {
      // The play head gives way to a three-bar meter as the queue opens.
      if (active < 1) {
        pen.save(); pen.translate(1.1 * windup(f, 0, 0.42), 0);
        pen.scale(1 - active, 1 - active, 5.2, 6.6);
        pen.begin(); pen.moveTo(3, 3.6); pen.lineTo(8.2, 6.6); pen.lineTo(3, 9.6); pen.close(); pen.solid(1.6);
        pen.restore();
      }
      if (s > 0) {
        for (let i = 0; i <= 2; i++) {
          const x = 2.8 + i * 2.95;
          const h = (1.65 + 1.7 * (i % 2) + 0.25 * i) * seg(s, i * 0.16, 0.68);
          pen.begin(); pen.moveTo(x, 6.4 - h); pen.lineTo(x, 6.4 + h); pen.stroke(1.9, active);
        }
      }
      twinkle(pen, 20, 18.6, 3.15, s);
      for (let i = 0; i <= 2; i++) {
        const y = 6.6 + 6 * i - 0.85 * hop(f, 0.14 + 0.09 * i, 0.36);
        const x = i === 0 ? 12 : 3.3;
        const end = i === 2 ? 15.6 - 1.6 * active : 20.6;
        pen.begin(); pen.moveTo(x, y); pen.lineTo(end - p, y); pen.stroke(2.2);
      }
    } break;
    case 'playlist': case 'playlist-add': case 'tab-playlists': {
      const tab = kind === 'tab-playlists';
      const t = tab ? clamp01(s) : 1;
      if (tab) twinkle(pen, 9.85, 20.45, 2.65, s);
      const pull = hop(f, 0, 0.28);
      for (let i = 0; i <= 2; i++) {
        const reach = clamp01(t * 1.4 - i * 0.2);
        const head = PLAYLIST_HEADS[i] - 1.6 * (1 - reach) - 0.6 * p - pull + 1.45 * hop(f, 0.14 + i * 0.07, 0.36);
        trackLine(pen, 2.5, head, 4.9 + i * 5.8, 2.2 + 0.45 * t);
      }
      if (kind === 'playlist-add') {
        pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 17.2, 15.6);
        pen.begin(); pen.moveTo(17.2, 11.6); pen.lineTo(17.2, 19.6);
        pen.moveTo(13.2, 15.6); pen.lineTo(21.2, 15.6); pen.stroke(2.2);
      } else {
        const jump = windup(f, 0.08, 0.54);
        pen.translate(0, -1.35 * jump);
        pen.rotate(-12 * wobble(f, 0.2, 0.74), 16, 18);
        pen.begin(); pen.moveTo(17.5, 18); pen.lineTo(17.5, 10);
        pen.cubicTo(17.5, 8.7, 18.5, 8.4, 19.3, 9);
        pen.quadTo(22.5, 10.5, 22, 13.8); pen.lineTo(19.7, 12.35);
        pen.lineTo(19.7, 18); pen.close(); pen.fill();
        notehead(pen, 16.25, 18.25);
      }
    } break;
    case 'lyrics': {
      // Pivot at the grip. The two halves of the grille roll slightly on the beat.
      twinkle(pen, 18.25, 18, 4.05, s);
      twinkle(pen, 4.35, 6.4, 2.65, s * active);
      pen.translate(15.55 - 1.8 * s, 8.4 - 1.05 * active);
      pen.rotate(43 - 14 * s - 6 * between(s), 0, 0);
      pen.rotate(8 * wobble(f, 0, 0.76) - 3 * p, 0, 13);
      pen.save();
      pen.rotate(-13 * wobble(f, 0.06, 0.74), 0, 0);
      pen.begin(); pen.arc(0, 0, 5.6, 188, 164);
      pen.quadTo(0, 0.85, -5.546, -0.78); pen.close(); pen.fill();
      pen.begin(); pen.arc(0, 0, 5.6, 8, 164);
      pen.quadTo(0, 2.45, 5.546, 0.78); pen.close(); pen.fill();
      pen.restore();

      // The collar follows the grille. Reverse the switch contour to leave a clear slot.
      pen.begin(); pen.moveTo(-2.92, 6.43); pen.quadTo(0, 7.78, 2.92, 6.43);
      pen.quadTo(3.46, 6.18, 3.36, 6.8); pen.lineTo(1.83, 15.55);
      pen.quadTo(1.6, 16.9, 0.5, 16.9); pen.lineTo(-0.5, 16.9);
      pen.quadTo(-1.6, 16.9, -1.83, 15.55); pen.lineTo(-3.36, 6.8);
      pen.quadTo(-3.46, 6.18, -2.92, 6.43); pen.close();
      pen.moveTo(-0.8, 9.5); pen.lineTo(-0.8, 11);
      pen.cubicTo(-0.8, 12.1, 0.8, 12.1, 0.8, 11); pen.lineTo(0.8, 9.5);
      pen.cubicTo(0.8, 8.4, -0.8, 8.4, -0.8, 9.5); pen.close(); pen.fill();
    } break;
    case 'disc': {
      const turn = 720 * outCubic(seg(f, 0, 0.85));
      pen.begin(); pen.circle(12, 12, 9.2); pen.stroke(W);
      if (active > 0) pen.fill(0.28 * active);
      pen.begin(); pen.circle(12, 12, 2.25); pen.stroke(2.15);
      for (let i = 0; i <= 1; i++) {
        pen.begin(); pen.arc(12, 12, 5.85, 186 + turn + 180 * i, 58); pen.stroke(1.7);
      }
    } break;
    case 'artist': {
      const bob = -1.15 * hop(f, 0, 0.34) + 0.4 * hop(f, 0.34, 0.2);
      pen.begin(); pen.circle(12, 7.25 + bob, 4.2); pen.stroke(W);
      if (active > 0) pen.fill(active);
      pen.begin(); pen.moveTo(4, 20.5);
      pen.cubicTo(4.3, 16.5, 7.8, 14.8, 12, 14.8);
      pen.cubicTo(16.2, 14.8, 19.7, 16.5, 20, 20.5); pen.stroke(W);
    } break;
    case 'music': {
      twinkle(pen, 3.65, 7.5, 3.05, s);
      const air = hop(f, 0, 0.42); const land = hop(f, 0.42, 0.2);
      pen.translate(0, -1.8 * air); pen.rotate(-5 * air + 3 * land, 12, 18);
      pen.scale(1 + 0.06 * land, 1 - 0.1 * land, 12, 19.6);
      pen.begin(); pen.moveTo(7.8, 18.4); pen.lineTo(7.8, 6.9);
      pen.quadTo(7.8, 5.3, 9.4, 5); pen.lineTo(18.9, 3);
      pen.quadTo(20.6, 2.65, 20.6, 4.3); pen.lineTo(20.6, 16.1);
      pen.lineTo(18.4, 16.1); pen.lineTo(18.4, 7.1);
      pen.lineTo(10, 8.9); pen.lineTo(10, 18.4); pen.close(); pen.fill();
      notehead(pen, 6.55, 18.5); notehead(pen, 17.15, 16.2);
    } break;
    case 'mic': {
      twinkle(pen, 20.2, 5.3, 2.85, s);
      pen.rotate(-7 * between(s), 12, 20);
      pen.begin(); pen.roundRect(8.75, 2.5, 15.25, 13.1, 3.25);
      if (s > 0) pen.fill(clamp01(s));
      pen.stroke(W);
      pen.begin(); pen.moveTo(5.1, 10); pen.cubicTo(5.1, 14.3, 8, 16.9, 12, 16.9);
      pen.cubicTo(16, 16.9, 18.9, 14.3, 18.9, 10);
      pen.moveTo(12, 17); pen.lineTo(12, 21); pen.moveTo(9, 21); pen.lineTo(15, 21); pen.stroke(W);
    } break;
    case 'edit': {
      pen.rotate(-10 * wobble(f, 0, 0.68), 4, 20);
      pen.begin(); pen.moveTo(3, 21); pen.lineTo(4.4, 15.4); pen.lineTo(15.7, 4.1);
      pen.quadTo(17.8, 2, 19.9, 4.1); pen.quadTo(22, 6.2, 19.9, 8.3);
      pen.lineTo(8.6, 19.6); pen.close(); pen.moveTo(13.4, 6.4); pen.lineTo(17.6, 10.6); pen.stroke(W);
    } break;
    case 'playing': {
      for (let i = 0; i <= 3; i++) {
        const x = 4.5 + i * 5;
        const h = mix(3, PLAYING[i], seg(s, 0.09 * i, 0.73)) + 4 * hop(s, 0.09 * i, 0.69);
        pen.begin(); pen.roundRect(x - 1.45, 12 - h / 2, x + 1.45, 12 + h / 2, 1.45); pen.fill();
      }
    } break;
    case 'columns': {
      twinkle(pen, 5.35, 5.55, 3.05, s);
      for (let i = 0; i <= 2; i++) {
        const x = 4 + i * 6;
        const h = COLUMNS[i] * (1 + 0.14 * wobble(f, i * 0.08, 0.6));
        pen.begin(); pen.roundRect(x, 20 - h, x + 4, 20, 1.5); pen.fill(0.64 + 0.36 * (i % 2));
      }
    } break;
    case 'play': case 'pause': case 'play-pause': {
      // Build both halves in one path so the split never leaves a hairline.
      const morph = kind === 'play-pause';
      const t = morph ? clamp01(s) : Number(kind === 'pause');
      const go = morph ? 0 : windup(f, 0, 0.4);
      const stretch = between(t) + Math.max(0, go);
      pen.translate(-0.65 * p + 1.45 * go, 0);
      pen.translate(0, -1.05 * between(t));
      pen.scale(1 + 0.1 * stretch, 1 - 0.08 * stretch, 12, 12);
      const left = mix(7, 6.8, t);
      const split = mix(12.75, 8.8, t);
      const right = mix(12.75, 15.2, t);
      const tip = mix(18.5, 17.2, t);
      const shoulder = mix(8.75, 5.5, t);
      const nose = mix(12, 5.5, t);
      pen.begin(); pen.moveTo(left, 5.5); pen.lineTo(split, shoulder);
      pen.lineTo(split, 24 - shoulder); pen.lineTo(left, 18.5); pen.close();
      pen.moveTo(right, shoulder); pen.lineTo(tip, nose);
      pen.lineTo(tip, 24 - nose); pen.lineTo(right, 24 - shoulder); pen.close();
      pen.solid(2.65);
    } break;
    case 'next': case 'previous': {
      if (kind === 'previous') pen.scale(-1, 1, 12, 12);
      // Pure-fill rounded wedge eliminates double-alpha halo artifacts during the dash/fade.
      const run = seg(f, 0.08, 0.36);
      const out = 5.6 * outCubic(run) - 1.3 * hop(f, 0, 0.12) - 1.0 * p;
      const stretch = 1 + 0.24 * hop(f, 0.08, 0.36);
      const leaving = 1 - seg(f, 0.12, 0.28);
      if (leaving > 0.01) {
        wedge(pen, 4 + out, 4.6 + 1.1 * (stretch - 1), 4 + out, 19.4 - 1.1 * (stretch - 1), 4 + out + 11.3 * stretch, 12, leaving, 2.25);
      }
      const arriving = seg(f, 0.34, 0.2);
      if (arriving > 0.01) {
        const x = -6.2 * (1 - outBack(seg(f, 0.34, 0.5))) - 1.0 * p;
        wedge(pen, 4 + x, 4.6, 4 + x, 19.4, 15.3 + x, 12, arriving, 2.25);
      }
      const hit = hop(f, 0.2, 0.3);
      pen.begin(); pen.roundRect(16.7 + 0.9 * hit, 5 - 0.8 * hit, 20 + 0.9 * hit, 19 + 0.8 * hit, 1.5); pen.fill();
    } break;
    case 'fullscreen': {
      // Four corners that open to the edges and fold through themselves to come back.
      const elbow = mix(7, 3.2, s) + 0.5 * p * (1 - 2 * active);
      const arm = mix(2.8, 7.4, s);
      pen.begin();
      for (const x of [-1, 1]) for (const y of [-1, 1]) {
        pen.moveTo(12 + x * arm, 12 + y * elbow);
        pen.lineTo(12 + x * elbow, 12 + y * elbow);
        pen.lineTo(12 + x * elbow, 12 + y * arm);
      }
      pen.stroke(W);
    } break;
    case 'seek-back': case 'seek-forward': {
      // Mirror the loop only. The digits keep their reading direction.
      pen.save();
      if (kind === 'seek-back') pen.scale(-1, 1, 12, 12);
      pen.rotate(-22 * p + 26 * wobble(f, 0, 0.7), 12, 12);
      pen.begin(); pen.arc(12, 12.7, 8.65, -18, 288); pen.stroke(W);
      arrow(pen, 12.4, 4.05, 2.45, W);
      pen.restore();
      pen.begin(); pen.moveTo(7.5, 11.1); pen.lineTo(9.2, 9.9); pen.lineTo(9.2, 15.7); pen.stroke(1.65);
      pen.begin(); pen.roundRect(12.1, 9.8, 16.1, 15.8, 2); pen.stroke(1.65);
    } break;
    case 'shuffle': {
      // Both states cross. Break the descending lane where it passes under the other one.
      const t = clamp01(s);
      pen.rotate(-9 * between(s), 12, 12);
      twinkle(pen, 3.8, 12, 3.05, s);
      const dx = 0.6 * t + 0.8 * between(t);
      const weight = W + 0.25 * t;
      pen.begin(); pen.moveTo(3, 17.5);
      pen.cubicTo(10, 17.5, 10.5, 6.5, 17.5, 6.5); pen.lineTo(19.8 + dx, 6.5);
      pen.moveTo(3, 6.5); pen.quadTo(6, 6.5, 8.1, 9.2);
      pen.moveTo(12.5, 14.8); pen.quadTo(14.6, 17.5, 17.5, 17.5);
      pen.lineTo(19.8 + dx, 17.5); pen.stroke(weight);
      for (let i = 0; i <= 1; i++) {
        arrow(pen, 20.2 + dx, 6.5 + 11 * i, 2.85, weight);
      }
    } break;
    case 'repeat': case 'repeat-one': {
      const t = clamp01(s);
      const weight = W + 0.15 * t;
      pen.save(); pen.rotate(16 * between(t), 12, 12);
      for (let i = 0; i <= 1; i++) {
        pen.begin(); pen.moveTo(3, 13 + 1.2 * t); pen.lineTo(3, 11);
        pen.quadTo(3, 6, 8, 6); pen.lineTo(17.6, 6); pen.stroke(weight);
        arrow(pen, 17.9, 6, 2.65, weight);
        pen.rotate(180, 12, 12);
      }
      pen.restore();
      if (kind === 'repeat') twinkle(pen, 12, 12, 3.35, s);
      if (kind === 'repeat-one') {
        const zoom = 0.8 + 0.27 * s + 0.15 * between(s);
        pen.scale(zoom, zoom, 12, 12);
        pen.begin(); pen.moveTo(10.8, 10.9); pen.lineTo(12.45, 9.75); pen.lineTo(12.45, 14.25); pen.stroke(1.7);
      }
    } break;
    case 'github':
      pen.scale(0.88, 0.88, 12, 12);
      pen.begin(); pen.svgPath(GITHUB_MARK); pen.fill();
      break;
    case 'history': {
      pen.begin(); pen.arc(12, 12, 8.8, 199, 307); pen.stroke(W);
      pen.begin(); pen.moveTo(3.2, 4.9); pen.lineTo(3.2, 9.4); pen.lineTo(7.7, 9.4); pen.stroke(W);
      pen.rotate(-360 * outCubic(seg(f, 0, 0.75)) + 360, 12, 12);
      pen.begin(); pen.moveTo(12, 7.6); pen.lineTo(12, 12); pen.lineTo(15.4, 14.3); pen.stroke(W);
    } break;
    case 'undo': case 'redo': {
      if (kind === 'redo') pen.scale(-1, 1, 12, 12);
      const dash = -1.5 * hop(f, 0, 0.4) + 1.0 * p;
      pen.begin(); pen.moveTo(3.9 + dash, 8.5); pen.lineTo(14.4, 8.5); pen.cubicTo(18.6, 8.5, 20.8, 10.5, 20.8, 14);
      pen.cubicTo(20.8, 17.5, 18.6, 19.5, 14.4, 19.5); pen.lineTo(8.7, 19.5); pen.stroke(W);
      pen.begin(); pen.moveTo(7.6 + dash, 4.5); pen.lineTo(3.6 + dash, 8.5); pen.lineTo(7.6 + dash, 12.5); pen.stroke(W);
    } break;
    case 'error': case 'alert': case 'info': case 'warning': {
      if (kind === 'error' || kind === 'info') {
        pen.begin(); pen.circle(12, 12, 9); pen.stroke(W);
      }
      if (kind === 'warning') {
        pen.begin(); pen.moveTo(10.1, 5); pen.quadTo(12, 1.5, 13.9, 5);
        pen.lineTo(21, 17.3); pen.quadTo(22.8, 20.5, 19, 20.5);
        pen.lineTo(5, 20.5); pen.quadTo(1.2, 20.5, 3, 17.3); pen.close(); pen.stroke(W);
      }
      if (kind === 'info') pen.rotate(180, 12, 12);
      if (kind === 'alert') pen.scale(1.18, 1.45, 12, 12);
      const warn = kind === 'warning';
      const top = warn ? 9.5 : 7.5;
      const bottom = warn ? 13.1 : 12.7;
      const dot = warn ? 16.7 : 16.5;
      pen.begin(); pen.moveTo(12, top); pen.lineTo(12, bottom); pen.stroke(2.1);
      pen.begin(); pen.circle(12, dot, 1.2); pen.fill();
    } break;
    case 'layers': {
      // The planes lift in sequence, keeping a clear gap between the edges.
      const y = 7.3 - 0.95 * hop(f, 0, 0.36);
      pen.begin(); pen.moveTo(3, y); pen.lineTo(12, y - 4.3);
      pen.lineTo(21, y); pen.lineTo(12, y + 4.3); pen.close(); pen.stroke(W);
      for (let i = 0; i <= 1; i++) {
        const row = 12 + 4.6 * i - 0.85 * hop(f, 0.1 + 0.1 * i, 0.36);
        pen.begin(); pen.moveTo(3, row); pen.lineTo(12, row + 4.3); pen.lineTo(21, row);
        pen.stroke(W, 0.86 - 0.22 * i);
      }
    } break;
    case 'font': {
      pen.begin(); pen.moveTo(4.9, 19.6); pen.lineTo(12, 4.4); pen.lineTo(19.0, 19.6); pen.moveTo(7.5, 14.2); pen.lineTo(16.5, 14.2);
      pen.stroke(2.1);
    } break;
    case 'keyboard': {
      pen.begin(); pen.roundRect(2.2, 5, 21.8, 19, 3.2); pen.fill(0.1); pen.stroke(W);
      for (let i = 0; i <= 3; i++) { const x = 5 + i * 4; pen.begin(); pen.roundRect(x, 8.9, x + 2, 10.9, 0.7); pen.fill(); }
      pen.begin(); pen.roundRect(7, 13.4, 17, 15.4, 1); pen.fill();
    } break;
    case 'phone': {
      pen.begin(); pen.roundRect(6, 2.5, 18, 21.5, 3.3); pen.fill(0.1); pen.stroke(W);
      pen.begin(); pen.moveTo(10.2, 17.8); pen.lineTo(13.8, 17.8); pen.stroke(1.9);
    } break;
    case 'folder': {
      pen.begin(); pen.moveTo(2.5, 8); pen.quadTo(2.5, 4.5, 6, 4.5);
      pen.lineTo(8.6, 4.5); pen.quadTo(9.8, 4.5, 10.8, 5.6); pen.lineTo(12.1, 7);
      pen.lineTo(18, 7); pen.quadTo(21.5, 7, 21.5, 10.5); pen.lineTo(21.5, 16);
      pen.quadTo(21.5, 20, 17.5, 20); pen.lineTo(6.5, 20); pen.quadTo(2.5, 20, 2.5, 16);
      pen.close(); pen.stroke(W);
      pen.begin(); pen.moveTo(3, 10.7); pen.lineTo(21, 10.7); pen.stroke(1.7);
    } break;
    case 'volume': case 'volume-mute': {
      speaker(pen);
      if (kind === 'volume-mute') {
        pen.save(); pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 18.1, 12);
        pen.begin(); pen.moveTo(15.7, 9.6); pen.lineTo(20.5, 14.4); pen.moveTo(20.5, 9.6); pen.lineTo(15.7, 14.4); pen.stroke(W);
        pen.restore();
      } else {
        // state is the level: the near wave shows from 0, the far one fades in past half.
        for (let i = 0; i <= 1; i++) {
          const level = i === 0 ? Math.min(1, s * 3) : clamp01(s * 2 - 1);
          if (level <= 0.01) continue;
          pen.begin(); pen.arc(11.2, 12, i === 0 ? 5.3 : 9.2, -42 * level, 84 * level); pen.stroke(W, level);
        }
      }
    } break;
    case 'tab-home': {
      // The S itself. Held: full size, standing on a Corte floor. Arriving (f): it crouches,
      // springs up leaning into its own lean while its shadow shrinks, lands with a squash that
      // spreads the floor, and sways once before it stands still.
      const t = s; const mid = between(s);
      const crouch = hop(f, 0, 0.26); const stretch = hop(f, 0.12, 0.22);
      const air = hop(f, 0.12, 0.46); const land = hop(f, 0.52, 0.2); const sway = wobble(f, 0.62, 0.38);
      pen.save();
      pen.translate(12 + 0.4 * mid, 12 - 0.9 * t + 0.9 * crouch - 2.6 * air);
      pen.rotate(-7 * hop(f, 0.14, 0.42) + 3 * sway, 0, 6.2);
      pen.scale(1 + 0.1 * crouch - 0.07 * stretch + 0.09 * land, 1 - 0.13 * crouch + 0.12 * stretch - 0.11 * land, 0, 6.2);
      const k = mix(0.95, 1.03, t) * (1 - 0.05 * p);
      pen.scale(k * (1 + 0.08 * mid), k * (1 - 0.06 * mid), 0, 0);
      pen.scale(S_SCALE, S_SCALE, 0, 0);
      pen.translate(-503, -511);
      pen.begin(); pen.svgPath(S_MARK); pen.fill();
      pen.restore();
      twinkle(pen, 4.7, 5.15, 3.05, t);
      const floor = clamp01(t * 1.35 - 0.35);
      const spread = floor * (1 - 0.42 * air + 0.24 * land);
      if (floor > 0.01 && spread > 0.16) {
        slab(pen, 12 - 5.4 * spread, 12 + 5.0 * spread, 19.8, 1.65, true, true, 0.8);
        pen.fill(floor * (0.55 - 0.25 * air + 0.3 * land));
      }
    } break;
    case 'tab-library': {
      // Two record spines and an LP sliding off the shelf.
      const tuck = hop(f, 0, 0.29);
      const roll = hop(f, 0.14, 0.48);
      const rock = wobble(f, 0.31, 0.67);
      const t = clamp01(s);
      const cx = 16.1 + 0.35 * t - 0.45 * tuck + 0.45 * roll;
      const cy = 13.6 - t - 1.65 * roll;
      pen.begin(); pen.moveTo(3, 4); pen.lineTo(3, 19.8); pen.stroke(2.2);
      pen.save(); pen.rotate(-5 * tuck + 4 * rock - 5 * t, 7, 19.8);
      pen.begin(); pen.moveTo(7, 5.8); pen.lineTo(7, 19.8); pen.stroke(2.2); pen.restore();
      pen.begin(); pen.circle(cx, cy, 5.45); pen.stroke(W);
      if (t > 0) pen.fill(0.24 * t);
      pen.begin(); pen.circle(cx, cy, 1.45 + 0.2 * t); pen.fill();
      twinkle(pen, 11.75, 4.1, 2.7, s);
      const light = Math.max(t, roll);
      if (light > 0) {
        pen.begin(); pen.arc(cx, cy, 3.2, 195 + 360 * inOut(seg(f, 0.1, 0.8)), 62); pen.stroke(1.25, light);
      }
    } break;
    case 'stardust': {
      pen.rotate(12 * s, 12, 12);
      star(pen, 10, 12.7, 7.9 + 1.45 * hop(f, 0, 0.35)); pen.fill();
      star(pen, 18.6, 5.1, 3.35 + 0.95 * hop(f, 0.18, 0.35)); pen.fill();
      pen.begin(); pen.circle(18.7, 18.7, 1.5 + 0.55 * hop(f, 0.31, 0.38)); pen.fill();
    } break;
    case 'aurora': case 'silk': case 'caustics': {
      const phase = 2.6 * wobble(f, 0, 0.78);
      if (kind === 'caustics') twinkle(pen, 17.8, 6.15, 3.4, s);
      if (kind === 'aurora' || kind === 'silk') pen.rotate(-12 * s, 12, 12);
      if (kind === 'aurora') {
        for (let i = 0; i <= 2; i++) {
          const y = 6.6 + i * 5.4; const sh = phase * (1 - i * 0.3);
          pen.begin(); pen.moveTo(3.2, y + 1.5); pen.cubicTo(8.2 + sh, y - 2.8, 13.2 + sh, y + 4.0, 20.8, y - 0.6);
          pen.stroke(2.15, AURORA[i]);
        }
      } else if (kind === 'silk') {
        // A ribbon folding back on itself.
        pen.begin(); pen.moveTo(3, 10.3); pen.cubicTo(6 + phase, 3, 21, 2.9, 17, 8.6);
        pen.cubicTo(14, 12.4, 5, 12, 5, 16.6); pen.cubicTo(5, 20.9, 17 - phase, 19.3, 21, 12.8);
        pen.stroke(2.15);
      } else {
        pen.begin(); pen.moveTo(2.5, 12); pen.cubicTo(5.8, 3 + phase, 8.7, 3 + phase, 12, 12);
        pen.cubicTo(15.3, 21 - phase, 18.2, 21 - phase, 21.5, 12); pen.stroke(2.1);
      }
    } break;
    case 'neon': {
      const flick = 1 - 0.55 * hop(f, 0.05, 0.12) + 0.35 * hop(f, 0.2, 0.2);
      pen.begin(); pen.moveTo(3, 13); pen.lineTo(7, 13); pen.lineTo(10, 5); pen.lineTo(14, 19); pen.lineTo(17, 11); pen.lineTo(21, 11);
      pen.stroke(4.8 + 1.2 * active, (0.18 + 0.16 * active) * flick); pen.stroke(2.15, Math.min(1, flick));
    } break;
    case 'ember': {
      twinkle(pen, 19.65, 5.25, 2.75, s);
      const flick = hop(f, 0, 0.3) - 0.5 * hop(f, 0.3, 0.3);
      pen.scale(1 - 0.05 * flick, 1 + 0.12 * flick, 12, 20.2);
      pen.begin(); pen.moveTo(10.6, 2.4);
      pen.cubicTo(11.7, 8, 4.6, 10, 4.6, 15);
      pen.cubicTo(4.6, 18.5, 7.5, 21.4, 12, 21.4);
      pen.cubicTo(17.5, 21.4, 21, 16.6, 18.6, 10.6);
      pen.quadTo(17.8, 12.5, 16.1, 13.1);
      pen.cubicTo(17.7, 8.1, 14.9, 4, 10.6, 2.4); pen.close();
      // Opposite winding punches the smaller flame through the silhouette.
      pen.moveTo(12, 19.2); pen.cubicTo(10.5, 19.2, 9.4, 18.2, 9.4, 16.7);
      pen.quadTo(9.4, 14.8, 12.6, 11.5);
      pen.cubicTo(12.2, 14.5, 14.6, 15.1, 14.6, 16.8);
      pen.quadTo(14.6, 19.2, 12, 19.2); pen.close(); pen.fill();
    } break;
    case 'refraction': {
      twinkle(pen, 20.25, 4, 2.7, s);
      pen.rotate(7 * wobble(f, 0, 0.7), 12, 12);
      pen.begin(); pen.moveTo(2.8, 9.4); pen.lineTo(7.2, 4); pen.lineTo(16.8, 4); pen.lineTo(21.2, 9.4);
      pen.lineTo(12, 19.8); pen.close(); pen.fill(0.2 + 0.24 * active); pen.stroke(2.0);
      pen.begin();
      pen.moveTo(2.8, 9.4); pen.lineTo(21.2, 9.4);
      pen.moveTo(7.2, 4); pen.lineTo(12, 9.4); pen.lineTo(16.8, 4);
      pen.moveTo(12, 9.4); pen.lineTo(12, 19.8);
      pen.stroke(1.4, 0.58);
    } break;
  }
  pen.restore();
}

// A four-point glint opens from its centre and tucks back into the glyph on release.
function twinkle(pen: IconPen, x: number, y: number, r: number, state: number) {
  if (state <= 0) return;
  const t = clamp01(state);
  const size = r * (t + 0.45 * between(t) + 1.35 * (state - t));
  pen.save(); pen.rotate(-55 * (1 - t), x, y);
  pen.begin(); sparkPath(pen, x, y, size); pen.fill(t);
  pen.restore();
}

function sparkPath(pen: IconPen, x: number, y: number, r: number) {
  const c = 0.24 * r;
  pen.moveTo(x, y - r);
  pen.quadTo(x + c, y - c, x + r, y); pen.quadTo(x + c, y + c, x, y + r);
  pen.quadTo(x - c, y + c, x - r, y); pen.quadTo(x - c, y - c, x, y - r); pen.close();
}

const S_SCALE = 20.2 / 610;

/** A chevron: winds back, dashes forward stretched thin, then recoils softly before settling. */
function chevron(pen: IconPen, p: number, f: number) {
  const go = windup(f, 0, 0.45);
  const x = -0.9 * p + 2.8 * go - 0.55 * hop(f, 0.45, 0.25);
  const reach = 1.2 * Math.max(0, go);
  pen.begin(); pen.moveTo(9 + x - reach, 5.4 + reach * 0.5); pen.lineTo(15 + x, 12); pen.lineTo(9 + x - reach, 18.6 - reach * 0.5);
  pen.stroke(2.1);
}

function arrow(pen: IconPen, x: number, y: number, r: number, weight: number) {
  pen.begin(); pen.moveTo(x - r, y - r); pen.lineTo(x, y); pen.lineTo(x - r, y + r); pen.stroke(weight);
}

/** A rounded lead-in and a cut following the S terminal. */
function trackLine(pen: IconPen, x: number, end: number, y: number, h: number) {
  const r = h / 2;
  pen.begin(); pen.arc(x + r, y, r, 90, 180);
  pen.lineTo(end, y - r); pen.lineTo(end - CUT * h, y + r); pen.close(); pen.fill();
}

/** One of the S's bars from x0 to x1, with optional bevelled ends on StaySound's angle. */
function slab(pen: IconPen, x0: number, x1: number, y: number, h: number, cutLeft: boolean, cutRight: boolean, ratio = CUT) {
  const k = h * ratio;
  pen.begin(); pen.moveTo(x0 + (cutLeft ? k : 0), y); pen.lineTo(x1, y);
  pen.lineTo(x1 - (cutRight ? k : 0), y + h); pen.lineTo(x0, y + h); pen.close();
}

/** Pure-fill polygon with smooth quadratic corner fillets (zero double-alpha stroke halo). */
function roundedPoly(pen: IconPen, pts: Array<[number, number]>, r: number, opacity = 1) {
  const n = pts.length;
  pen.begin();
  for (let i = 0; i < n; i++) {
    const [px, py] = pts[(i - 1 + n) % n];
    const [cx, cy] = pts[i];
    const [nx, ny] = pts[(i + 1) % n];
    const d1 = Math.hypot(px - cx, py - cy);
    const d2 = Math.hypot(nx - cx, ny - cy);
    const c = Math.min(r, d1 * 0.45, d2 * 0.45);
    const ax = cx + ((px - cx) / d1) * c; const ay = cy + ((py - cy) / d1) * c;
    const bx = cx + ((nx - cx) / d2) * c; const by = cy + ((ny - cy) / d2) * c;
    if (i === 0) pen.moveTo(ax, ay); else pen.lineTo(ax, ay);
    pen.quadTo(cx, cy, bx, by);
  }
  pen.close(); pen.fill(opacity);
}

function wedge(pen: IconPen, ax: number, ay: number, bx: number, by: number, tipX: number, tipY: number, opacity = 1, radius = 1.25) {
  roundedPoly(pen, [[ax, ay], [tipX, tipY], [bx, by]], radius, opacity);
}

function speaker(pen: IconPen) {
  pen.begin(); pen.moveTo(3.8, 8.3); pen.lineTo(6.2, 8.3); pen.lineTo(10.6, 4.6);
  pen.quadTo(12, 3.5, 12, 5.4); pen.lineTo(12, 18.6);
  pen.quadTo(12, 20.5, 10.6, 19.4); pen.lineTo(6.2, 15.7); pen.lineTo(3.8, 15.7);
  pen.quadTo(2.1, 15.7, 2.1, 14); pen.lineTo(2.1, 10); pen.quadTo(2.1, 8.3, 3.8, 8.3);
  pen.close(); pen.fill();
}

function notehead(pen: IconPen, cx: number, cy: number) {
  pen.save(); pen.translate(cx, cy); pen.rotate(-18, 0, 0); pen.scale(1, 0.78, 0, 0);
  pen.begin(); pen.circle(0, 0, 3.52); pen.fill(); pen.restore();
}

function heart(pen: IconPen) {
  pen.moveTo(12, 6.6);
  pen.cubicTo(8.8, 2, 2.6, 4, 2.6, 9.3);
  pen.cubicTo(2.6, 13.9, 7.4, 17.8, 11.1, 20);
  pen.quadTo(12, 20.55, 12.9, 20);
  pen.cubicTo(16.6, 17.8, 21.4, 13.9, 21.4, 9.3);
  pen.cubicTo(21.4, 4, 15.2, 2, 12, 6.6); pen.close();
}

function star(pen: IconPen, x: number, y: number, r: number) {
  pen.begin(); pen.moveTo(x, y - r);
  pen.quadTo(x + r * 0.16, y - r * 0.16, x + r, y); pen.quadTo(x + r * 0.16, y + r * 0.16, x, y + r);
  pen.quadTo(x - r * 0.16, y + r * 0.16, x - r, y); pen.quadTo(x - r * 0.16, y - r * 0.16, x, y - r); pen.close();
}
