/**
 * StaySound's icon language. Source of truth for web/Tauri; the Android port
 * (modules/player-chrome/.../StayIcons.kt) is pinned to it by a golden fixture
 * (scripts/tests/stay-icons-golden-cases.ts → StayIconsGoldenTest). Change both together.
 *
 * "Corte": every icon is built from the S logo's construction, not its motion. Solid and upright,
 * slabs like the S's bars, ends sliced on the logo's 40° cut where a cut says something. Only the S
 * itself leans. 24-unit grid. Each icon has one silhouette of its own so none reads as another.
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

const W = 2.4;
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
  'sync', 'spinner', 'undo', 'redo',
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
  'play-pause': 'morph',
  drag: 'still', error: 'still', alert: 'still', warning: 'still', info: 'still', spinner: 'still',
  keyboard: 'still', phone: 'still', folder: 'still', github: 'still', font: 'still',
};
export const roleOf = (kind: StayIconKind): StayIconRole => ROLES[kind] ?? 'action';
/** Kinds that play their flourish once per tap. State, morph and still icons never do. */
export const ANIMATED = new Set<string>(KINDS.filter(kind => roleOf(kind) === 'action'));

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

/** Play splits into two quads (a trapezoid and a degenerate tip) so it morphs vertex-for-vertex into pause. */
const PLAY_QUADS = [6, 4.2, 13, 8.1, 13, 15.9, 6, 19.8, 13, 8.1, 20.2, 12, 20.2, 12, 13, 15.9];
const PAUSE_QUADS = [5.2, 4.4, 10.2, 4.4, 10.2, 19.6, 5.2, 19.6, 13.8, 4.4, 18.8, 4.4, 18.8, 19.6, 13.8, 19.6];
const SLIDER_KNOB = [8, 16];
const EQ_KNOB = [14, 8, 12.4];
const PLAYING = [7, 14.6, 10.4];
const COLUMNS = [11, 16.4, 8.2];
const AURORA = [1, 0.72, 0.45];
const PLAYLIST_HEADS = [21.4, 15.8, 10.6];

export function drawStayIcon(pen: IconPen, kind: StayIconKind, press = 0, flourish = 1, state = 0): void {
  const p = press;
  const f = flourish;
  const s = state;
  pen.save();
  // Every icon gives a little under the finger; still marks don't.
  const squash = roleOf(kind) === 'still' ? 0 : p;
  pen.scale(1 - 0.08 * squash, 1 - 0.08 * squash, 12, 12);
  switch (kind) {
    case 'back': pen.scale(-1, 1, 12, 12); chevron(pen, p, f); break;
    case 'forward': chevron(pen, p, f); break;
    case 'down': {
      const y = 1 * p + 2.4 * hop(f, 0, 0.4) - 0.6 * hop(f, 0.4, 0.25);
      pen.begin(); pen.moveTo(5, 9 + y); pen.lineTo(12, 16 + y); pen.lineTo(19, 9 + y); pen.stroke(2.6);
    } break;
    case 'close': case 'add': {
      pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 12, 12);
      pen.begin();
      if (kind === 'close') { pen.moveTo(6, 6); pen.lineTo(18, 18); pen.moveTo(18, 6); pen.lineTo(6, 18); }
      else { pen.moveTo(12, 4.2); pen.lineTo(12, 19.8); pen.moveTo(4.2, 12); pen.lineTo(19.8, 12); }
      pen.stroke(2.6);
    } break;
    case 'more': case 'more-vertical':
      if (kind === 'more-vertical') pen.rotate(90, 12, 12);
      // A wave runs through the dots: each squashes, jumps and lands in turn.
      for (let i = 0; i <= 2; i++) {
        const jump = hop(f, 0.08 + i * 0.1, 0.32); const land = hop(f, 0.32 + i * 0.1, 0.16);
        const y = -3.6 * jump; const sq = 0.3 * land - 0.18 * jump;
        pen.begin(); pen.roundRect(5 + i * 7 - 2.3 * (1 + sq), 12 + y - 2.3 * (1 - sq), 5 + i * 7 + 2.3 * (1 + sq), 12 + y + 2.3 * (1 - sq), 2.3 * (1 - Math.abs(sq)));
        pen.fill();
      } break;
    case 'check': {
      pen.begin(); pen.moveTo(4.6, 12.8); pen.lineTo(9.8, 18); pen.lineTo(19.8, 6.4);
      pen.strokeTrim(2.7, outCubic(seg(f, 0, 0.45)));
    } break;
    case 'check-circle': case 'circle': {
      // Ticking a box: the disc fills in and its check draws on, and both stay.
      pen.begin(); pen.circle(12, 12, 9.2);
      if (s > 0) pen.fill(0.24 * clamp01(s));
      pen.stroke(W);
      if (kind === 'check-circle') {
        pen.begin(); pen.moveTo(7.6, 12.4); pen.lineTo(10.8, 15.6); pen.lineTo(16.6, 8.8);
        pen.strokeTrim(2.6, clamp01(s));
      }
    } break;
    case 'search': {
      // The lens sweeps a small circle, the way an eye scans a page, and settles.
      const dx = 1.6 * wobble(f, 0, 0.75) - 0.6 * p; const dy = -1.2 * hop(f, 0, 0.5);
      lens(pen, 10.4 + dx, 10.4 + dy, 6.2, 0);
    } break;
    case 'settings': {
      for (let i = 0; i <= 1; i++) {
        const y = i === 0 ? 7.2 : 16.8;
        pen.begin(); pen.roundRect(2.4, y - 1.2, 21.6, y + 1.2, 1.2); pen.fill(0.45);
        const x = SLIDER_KNOB[i] + 3 * wobble(f, i * 0.12, 0.7) * (i === 0 ? 1 : -1);
        pen.begin(); pen.circle(x, y, 3.4); pen.fill();
      }
    } break;
    case 'equalizer': {
      for (let i = 0; i <= 2; i++) {
        const x = 6 + i * 6;
        pen.begin(); pen.roundRect(x - 1.1, 3.4, x + 1.1, 20.6, 1.1); pen.fill(0.45);
        const y = EQ_KNOB[i] + 3 * wobble(f, i * 0.1, 0.7) * (i === 1 ? 1 : -1);
        pen.begin(); pen.circle(x, y, 2.9); pen.fill();
      }
    } break;
    case 'refresh': {
      pen.rotate(360 * outCubic(seg(f, 0, 0.7)) - 360 + 30 * p, 12, 12);
      pen.begin(); pen.arc(12, 12, 7.4, -50, 272); pen.stroke(2.6);
      arrowOnCircle(pen, 12, 12, 7.4, 230, 1.1);
    } break;
    case 'sync': {
      // Two half-loops chasing each other; the pair turns half a lap on release.
      pen.rotate(180 * outCubic(seg(f, 0, 0.7)) - 180 + 24 * p, 12, 12);
      for (const start of [200, 20]) {
        pen.begin(); pen.arc(12, 12, 7.2, start, 118); pen.stroke(2.5);
        arrowOnCircle(pen, 12, 12, 7.2, start + 124, 0.95);
      }
    } break;
    case 'spinner': {
      pen.begin(); pen.arc(12, 12, 8.2, -90, 270); pen.stroke(2.5);
      pen.begin(); pen.circle(20.2, 12, 1.6); pen.fill();
    } break;
    case 'download': {
      // Lifts, then drops hard onto its slab, which squashes under the landing and springs back.
      const drop = 1.2 * p + 4.2 * windup(f, 0, 0.42);
      const land = hop(f, 0.3, 0.3);
      const stretch = 1 + 0.25 * Math.max(0, windup(f, 0, 0.42));
      pen.begin(); pen.roundRect(10.4, 11.2 + drop - 8.4 * stretch, 13.6, 11.2 + drop, 0.8); pen.fill();
      wedge(pen, 5.8 - land, 10.2 + drop, 18.2 + land, 10.2 + drop, 12, 17 + drop - 0.8 * land);
      slab(pen, 3 - 1.6 * land, 21 + 1.6 * land, 18.6 + 1.1 * land, 2.8 - 0.9 * land, true, true); pen.fill();
    } break;
    case 'heart': {
      // Loved: it swells past full, beats once on the way and settles filled, a size larger; it stays.
      const t = clamp01(s); const mid = between(s);
      const beat = 0.92 + 0.08 * s + 0.16 * mid;
      pen.rotate(-8 * mid, 12, 20.4);
      pen.scale(beat, beat, 12, 12.4);
      pen.begin(); heart(pen);
      if (t > 0) pen.fill(t);
      pen.stroke(W);
    } break;
    case 'trash': {
      const lift = hop(f, 0, 0.5);
      pen.save(); pen.translate(0, -2.2 * lift); pen.rotate(-14 * lift, 4, 6.4);
      pen.begin(); pen.roundRect(3.6, 5.2, 20.4, 7.6, 1.2); pen.fill();
      pen.begin(); pen.roundRect(9.4, 2.6, 14.6, 5.6, 1); pen.fill();
      pen.restore();
      pen.begin(); pen.moveTo(5.6, 9.2); pen.lineTo(18.4, 9.2); pen.lineTo(17.2, 19.8); pen.quadTo(17, 21.4, 15.4, 21.4);
      pen.lineTo(8.6, 21.4); pen.quadTo(7, 21.4, 6.8, 19.8); pen.close(); pen.fill();
    } break;
    case 'drag': {
      pen.begin(); pen.roundRect(4.4, 7.6, 19.6, 10.2, 1.3); pen.roundRect(4.4, 13.8, 19.6, 16.4, 1.3); pen.fill();
    } break;
    case 'queue': {
      // "This one, then these": the wedge kicks forward and the rows cascade up behind it.
      const kick = 3 * windup(f, 0, 0.4) - 0.8 * p;
      wedge(pen, 2.6 + kick, 4, 2.6 + kick, 11.4, 9.6 + kick * 1.25, 7.7);
      const rows = [[12, 6.1, 9.3, 1], [2.4, 13, 16.2, 0.55], [2.4, 18.6, 21.8, 0.55]];
      rows.forEach(([x0, y0, y1, o], i) => {
        const up = hop(f, 0.12 + i * 0.09, 0.36); const dx = i === 0 ? 1.6 * hop(f, 0.08, 0.3) : 0;
        pen.begin(); pen.roundRect(x0 + dx, y0 - 2 * up, 21.6, y1 - 2 * up, 1.6); pen.fill(o + (1 - o) * up);
      });
    } break;
    case 'playlist': case 'playlist-add': {
      // The S's slabs, cut on the logo's angle, with the record they belong to.
      const rows = kind === 'playlist' ? 3 : 2;
      for (let i = 0; i < rows; i++) {
        const head = PLAYLIST_HEADS[i] + 1.6 * wobble(f, i * 0.09, 0.6) - 1.2 * p;
        slab(pen, 2.4, head, 4.6 + i * 5.8, 3.2, false, true); pen.fill();
      }
      if (kind === 'playlist') disc(pen, 17.6, 17.6, 3.9, 360 * outCubic(seg(f, 0.1, 0.7)));
      else {
        pen.save(); pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 17.6, 17.6);
        pen.begin(); pen.moveTo(17.6, 13.4); pen.lineTo(17.6, 21.8); pen.moveTo(13.4, 17.6); pen.lineTo(21.8, 17.6);
        pen.stroke(2.6); pen.restore();
      }
    } break;
    case 'lyrics': {
      // The karaoke line: the sung part is lit and ends on a slice; a tap sings the line through and
      // the next lines light up after it, then the verse settles back.
      const sweep = 14.4 + 4.4 * hop(f, 0, 0.55) - 0.8 * p;
      pen.begin(); pen.roundRect(2.4, 4.2, 21.6, 9.6, 2.7); pen.fill(0.35);
      pen.begin(); pen.moveTo(5.1, 4.2); pen.lineTo(sweep, 4.2); pen.lineTo(sweep - 4.5, 9.6); pen.lineTo(5.1, 9.6);
      pen.arc(5.1, 6.9, 2.7, 90, 180); pen.close(); pen.fill();
      const second = hop(f, 0.25, 0.4); const third = hop(f, 0.4, 0.4);
      pen.begin(); pen.roundRect(2.4, 12.8 - 0.8 * second, 17.2 + 1.6 * second, 15.8 - 0.8 * second, 1.5); pen.fill(0.35 + 0.65 * second);
      pen.begin(); pen.roundRect(2.4, 18.4 - 0.8 * third, 12.4 + 1.6 * third, 21.4 - 0.8 * third, 1.5); pen.fill(0.35 + 0.65 * third);
    } break;
    case 'disc': {
      pen.begin(); pen.circle(12, 12, 8.4); pen.stroke(2.6);
      pen.begin(); pen.circle(12, 12, 2.6); pen.fill();
      pen.begin(); pen.arc(12, 12, 5.4, 205 + 720 * outCubic(seg(f, 0, 0.85)), 70); pen.stroke(1.8, 0.65);
    } break;
    case 'artist': {
      const bob = -1.6 * hop(f, 0, 0.34) + 0.5 * hop(f, 0.34, 0.2);
      pen.begin(); pen.circle(12, 7.6 + bob, 4.2); pen.fill();
      pen.begin(); pen.moveTo(3.8, 21); pen.cubicTo(4.4, 16, 7.8, 13.6, 12, 13.6);
      pen.cubicTo(16.2, 13.6, 19.6, 16, 20.2, 21); pen.close(); pen.solid(1.6);
    } break;
    case 'music': {
      const air = hop(f, 0, 0.42); const land = hop(f, 0.42, 0.2);
      pen.translate(0, -3 * air);
      pen.scale(1 + 0.08 * land, 1 - 0.12 * land, 12, 20.4);
      pen.begin(); pen.roundRect(13, 3.4, 15.6, 17.6, 1); pen.fill();
      slab(pen, 13, 20.2, 3.4, 3.6, false, true); pen.fill();
      pen.begin(); pen.circle(10.4, 17.6, 4); pen.fill();
    } break;
    case 'mic': {
      // Recording: the capsule fills, and stays filled while the mic is live.
      pen.begin(); pen.roundRect(8.6, 2.6, 15.4, 14.2, 3.4); pen.fill(0.25 + 0.75 * clamp01(s)); pen.stroke(W);
      pen.begin(); pen.moveTo(5.4, 10.8); pen.quadTo(5.4, 17.8, 12, 17.8); pen.quadTo(18.6, 17.8, 18.6, 10.8); pen.stroke(W);
      pen.begin(); pen.roundRect(10.8, 17.4, 13.2, 21.6, 0.8); pen.fill();
      slab(pen, 7.6, 16.4, 19.8, 2.2, true, true); pen.fill();
    } break;
    case 'edit': {
      pen.rotate(-12 * wobble(f, 0, 0.7), 5, 19);
      pen.begin(); pen.moveTo(15, 3.8); pen.lineTo(20.2, 9); pen.lineTo(9.4, 19.8); pen.lineTo(4.2, 19.8);
      pen.lineTo(4.2, 14.6); pen.close(); pen.solid(1.4);
      slab(pen, 4.2, 20, 21, 1.8, false, true); pen.fill(0.5);
    } break;
    case 'playing': {
      // The now-playing bars stand up while the track plays and lie low when it pauses.
      for (let i = 0; i <= 2; i++) {
        const x = 4.2 + i * 5.8;
        const h = mix(3.2, PLAYING[i], clamp01(s)) * (1 + 0.25 * wobble(f, i * 0.08, 0.6));
        pen.begin(); pen.roundRect(x, 20.4 - h, x + 3.6, 20.4, 1.2); pen.fill();
      }
    } break;
    case 'columns': {
      for (let i = 0; i <= 2; i++) {
        const x = 4.2 + i * 5.8;
        const h = COLUMNS[i] * (1 + 0.25 * wobble(f, i * 0.08, 0.6));
        pen.begin(); pen.roundRect(x, 20.4 - h, x + 3.6, 20.4, 1.2); pen.fill(0.55 + 0.45 * (i % 2));
      }
    } break;
    case 'play': case 'pause': {
      const go = windup(f, 0, 0.4);
      pen.translate(-p + 2 * go, 0);
      pen.scale(1 + 0.1 * Math.max(0, go), 1 - 0.08 * Math.max(0, go), 12, 12);
      pen.begin();
      if (kind === 'play') { pen.moveTo(6, 4.2); pen.lineTo(20.2, 12); pen.lineTo(6, 19.8); pen.close(); pen.solid(2.4); }
      else { pen.roundRect(5.2, 4.4, 10.2, 19.6, 1.4); pen.roundRect(13.8, 4.4, 18.8, 19.6, 1.4); pen.fill(); }
    } break;
    case 'play-pause': {
      // The wedge splits into two slabs (state 0 = play, 1 = pause); the host's spring may overshoot.
      pen.save();
      // Elastic on the way: it squashes wide mid-morph and springs back to size.
      const mid = between(s);
      pen.scale((1 - 0.08 * p) * (1 + 0.12 * mid), (1 - 0.08 * p) * (1 - 0.1 * mid), 12, 12);
      for (let half = 0; half <= 1; half++) {
        pen.begin();
        for (let corner = 0; corner <= 3; corner++) {
          const i = half * 8 + corner * 2;
          const x = mix(PLAY_QUADS[i], PAUSE_QUADS[i], s);
          const y = mix(PLAY_QUADS[i + 1], PAUSE_QUADS[i + 1], s);
          if (corner === 0) pen.moveTo(x, y); else pen.lineTo(x, y);
        }
        pen.close(); pen.solid(2.4);
      }
      pen.restore();
    } break;
    case 'next': case 'previous': {
      if (kind === 'previous') pen.scale(-1, 1, 12, 12);
      // Skip: the wedge winds back, then runs out through the bar stretched long, the bar takes the
      // hit, and a fresh wedge slides in behind. At f = 0 only the leaving wedge shows, at rest only
      // the arriving one: both poses match.
      const run = seg(f, 0.08, 0.36);
      const out = 6.4 * outCubic(run) - 1.6 * hop(f, 0, 0.12) - 1.2 * p;
      const stretch = 1 + 0.32 * hop(f, 0.08, 0.36);
      const leaving = 1 - seg(f, 0.12, 0.3);
      if (leaving > 0.01) wedge(pen, 3.8 + out, 5 + 1.4 * (stretch - 1), 3.8 + out, 19 - 1.4 * (stretch - 1), 3.8 + out + 10.8 * stretch, 12, leaving);
      const arriving = seg(f, 0.34, 0.2);
      if (arriving > 0.01) {
        const x = -7 * (1 - outBack(seg(f, 0.34, 0.5))) - 1.2 * p;
        wedge(pen, 3.8 + x, 5, 3.8 + x, 19, 14.6 + x, 12, arriving);
      }
      const hit = hop(f, 0.2, 0.3);
      pen.begin(); pen.roundRect(16.2 + 1.2 * hit, 4.6 - 1.4 * hit, 19.8 + 1.2 * hit, 19.4 + 1.4 * hit, 1.2); pen.fill();
    } break;
    case 'seek-back': case 'seek-forward': {
      // Ten seconds either way: a loop that kicks round with the digits riding inside.
      // Only the loop mirrors for seek-back; the digits must still read "10".
      pen.save();
      if (kind === 'seek-back') pen.scale(-1, 1, 12, 12);
      pen.rotate(-26 * p + 30 * wobble(f, 0, 0.7), 12, 12);
      pen.begin(); pen.arc(12, 12, 8.4, -5, 290); pen.stroke(2.4);
      arrowOnCircle(pen, 12, 12, 8.4, 291, 1);
      pen.restore();
      pen.begin(); pen.roundRect(8, 9, 10.2, 15.2, 0.8); pen.fill();
      pen.begin(); pen.circle(14.2, 12.1, 2.35); pen.stroke(2);
    } break;
    case 'shuffle': {
      // Off: two lanes run straight, in order. On: they cross, and stay crossed while it's on.
      // While switching the lanes bow out and the arrowheads overshoot forward.
      const mid = between(s);
      for (let lane = 0; lane <= 1; lane++) {
        const from = lane === 0 ? 17 : 7; const to = mix(from, lane === 0 ? 7 : 17, s);
        const bow = (lane === 0 ? 3 : -3) * mid; const head = 17.6 + 1.4 * mid;
        pen.begin(); pen.moveTo(2.6, from); pen.cubicTo(9.4, from + bow, 11, to + bow, head, to); pen.stroke(2.8);
        wedge(pen, head - 0.2, to - 3.4, head - 0.2, to + 3.4, head + 4.2, to);
      }
    } break;
    case 'repeat': case 'repeat-one': {
      // Off: the loop stands open. On: its arrow runs on round and closes the gap, and holds there;
      // the whole loop swings round on the way.
      const t = clamp01(s);
      pen.save(); pen.rotate(60 * between(s), 12, 12);
      pen.begin();
      const from = 0.22; const to = from + mix(0.7, 0.9, t);
      for (let i = 0; i <= LOOP_SAMPLES; i++) {
        const [x, y] = loopPoint(from + ((to - from) * i) / LOOP_SAMPLES)[0];
        if (i === 0) pen.moveTo(x, y); else pen.lineTo(x, y);
      }
      pen.stroke(2.6);
      const [[hx, hy], angle] = loopPoint(to);
      pen.save(); pen.translate(hx, hy); pen.rotate(angle, 0, 0);
      pen.begin(); pen.moveTo(-1.4, -3.4); pen.lineTo(3.4, 0); pen.lineTo(-1.4, 3.4); pen.close(); pen.solid(1.4);
      pen.restore();
      pen.restore();
      if (kind === 'repeat-one') { pen.begin(); pen.roundRect(10.8, 9.2, 13.2, 14.8, 0.9); pen.fill(); }
    } break;
    case 'github':
      pen.scale(0.9, 0.9, 12, 12);
      pen.begin(); pen.svgPath(GITHUB_MARK); pen.fill();
      break;
    case 'undo': case 'redo': {
      if (kind === 'redo') pen.scale(-1, 1, 12, 12);
      const dash = -1.8 * hop(f, 0, 0.4) + 1.2 * p;
      pen.begin(); pen.moveTo(7.4 + dash, 9.4); pen.lineTo(14.6, 9.4); pen.cubicTo(18.2, 9.4, 20.4, 11.8, 20.4, 14.9);
      pen.cubicTo(20.4, 18.1, 18.1, 20.4, 14.6, 20.4); pen.lineTo(10.6, 20.4); pen.stroke(2.5);
      wedge(pen, 8.8 + dash, 5, 8.8 + dash, 13.8, 3 + dash, 9.4);
    } break;
    case 'error': case 'alert': case 'info': case 'warning': {
      if (kind === 'error') { pen.begin(); pen.circle(12, 12, 9.2); pen.stroke(W); }
      if (kind === 'warning') {
        pen.begin(); pen.moveTo(12, 3.6); pen.lineTo(21.2, 19.8); pen.lineTo(2.8, 19.8); pen.close(); pen.stroke(W);
      }
      const [top, bottom, dot] = kind === 'info' ? [10.6, 17.4, 6.8] : kind === 'warning' ? [9.4, 14.2, 17]
        : kind === 'error' ? [6.8, 13.2, 16.8] : [5, 14, 18.6];
      pen.begin(); pen.roundRect(10.8, top, 13.2, bottom, 1.1); pen.fill();
      pen.begin(); pen.circle(12, dot, 1.45); pen.fill();
    } break;
    case 'share': {
      const launch = -3 * hop(f, 0, 0.4) + 1.2 * p;
      pen.begin(); pen.moveTo(4.8, 12.4); pen.lineTo(4.8, 18.6); pen.quadTo(4.8, 20.8, 7, 20.8);
      pen.lineTo(17, 20.8); pen.quadTo(19.2, 20.8, 19.2, 18.6); pen.lineTo(19.2, 12.4); pen.stroke(W);
      pen.begin(); pen.roundRect(10.6, 7 + launch, 13.4, 15.6, 0.8); pen.fill();
      wedge(pen, 7.4, 8.8 + launch, 16.6, 8.8 + launch, 12, 2.8 + launch);
    } break;
    case 'layers': {
      for (let i = 0; i <= 2; i++) {
        const y = 4.6 + i * 5.4 - 1.2 * hop(f, i * 0.1, 0.35);
        slab(pen, 3 + i * 1.4, 21 - (2 - i) * 1.4, y, 3.8, true, true); pen.fill(i === 2 ? 1 : 0.45 + i * 0.25);
      }
    } break;
    case 'font': {
      pen.begin(); pen.moveTo(4.6, 20); pen.lineTo(12, 4); pen.lineTo(19.4, 20); pen.moveTo(7.8, 14.4); pen.lineTo(16.2, 14.4);
      pen.stroke(2.6);
    } break;
    case 'keyboard': {
      pen.begin(); pen.roundRect(2.6, 6.2, 21.4, 17.8, 2.4); pen.stroke(W);
      for (let i = 0; i <= 3; i++) { const x = 5.9 + i * 3.6; pen.begin(); pen.roundRect(x, 8.9, x + 2, 10.9, 0.6); pen.fill(); }
      pen.begin(); pen.roundRect(8, 13.2, 16, 15, 0.9); pen.fill();
    } break;
    case 'phone': {
      pen.begin(); pen.roundRect(6.8, 2.6, 17.2, 21.4, 2.6); pen.stroke(W);
      pen.begin(); pen.roundRect(10.4, 17.2, 13.6, 18.6, 0.7); pen.fill();
    } break;
    case 'folder': {
      pen.begin(); pen.moveTo(3.2, 7); pen.quadTo(3.2, 5.2, 5, 5.2); pen.lineTo(9.2, 5.2); pen.lineTo(11.2, 7.6);
      pen.lineTo(19, 7.6); pen.quadTo(20.8, 7.6, 20.8, 9.4); pen.lineTo(20.8, 17.4); pen.quadTo(20.8, 19.2, 19, 19.2);
      pen.lineTo(5, 19.2); pen.quadTo(3.2, 19.2, 3.2, 17.4); pen.close(); pen.fill();
    } break;
    case 'volume': case 'volume-mute': {
      speaker(pen);
      if (kind === 'volume-mute') {
        pen.save(); pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 17.6, 12);
        pen.begin(); pen.moveTo(15, 9.4); pen.lineTo(20.2, 14.6); pen.moveTo(20.2, 9.4); pen.lineTo(15, 14.6); pen.stroke(2.5);
        pen.restore();
      } else {
        // state is the level: the near wave shows from 0, the far one fades in past half.
        for (let i = 0; i <= 1; i++) {
          const level = i === 0 ? Math.min(1, s * 3) : Math.max(0, s * 2 - 1);
          if (level <= 0.01) continue;
          pen.begin(); pen.arc(11.4, 12, i === 0 ? 4.4 : 7.8, -48, 96); pen.stroke(2.4, level);
        }
      }
    } break;
    case 'tab-home': {
      // The S. At rest it stands back, a size smaller and upright-ish. Selected it lunges into the
      // logo's full stride (stretching on the way) and a cut slab slides in under it like a floor;
      // both hold for as long as you're on Inicio.
      const t = s; const mid = between(s);
      pen.save();
      pen.translate(12 + 0.8 * t - 0.6 * p + 1.4 * mid, 12 - 0.6 * t);
      pen.skewX(Math.tan(((12 * (1 - t) - 10 * mid + 8 * p) * Math.PI) / 180));
      const k = mix(0.86, 1, t) * (1 - 0.06 * p);
      pen.scale(k * (1 + 0.14 * mid), k * (1 - 0.1 * mid), 0, 0);
      pen.scale(S_SCALE, S_SCALE, 0, 0);
      pen.translate(-503, -511);
      pen.begin(); pen.svgPath(S_MARK); pen.fill();
      pen.restore();
      const floor = clamp01(t * 1.3 - 0.3);
      if (floor > 0.01) { slab(pen, 12 - 7 * floor, 12 + 6 * floor, 19.6, 2.2, true, true); pen.fill(0.55 * floor); }
    } break;
    case 'tab-library': {
      // A record in its sleeve. At rest it barely peeks out. Open, it spins out the side (the sleeve
      // kicks back as it lets go) and stays out, turning to a stop.
      const t = s; const mid = between(s);
      disc(pen, 13.4 + 5 * t - 0.8 * p, 12.2 - 0.8 * mid, 5.2, 160 * t + 120 * mid);
      pen.save(); pen.rotate(-7 * mid - 3 * t, 3.2, 18.8);
      pen.begin(); pen.roundRect(3.2, 5.6, 16.6, 18.8, 2.2); pen.fill();
      pen.restore();
    } break;
    case 'tab-search': {
      // The lens. Selected it swoops in, tilts, and a glint lights its glass; held while you search.
      const t = s; const mid = between(s);
      pen.save(); pen.rotate(-12 * t - 10 * mid, 19.6, 19.6);
      const cx = 10.4 - 0.4 * p - 1.2 * mid; const cy = 10.4 - 0.4 * p - 1.2 * mid;
      const r = 6.2 + 0.4 * t + 0.8 * mid;
      lens(pen, cx, cy, r, 0.24 * clamp01(t));
      const glint = clamp01(t * 1.5 - 0.5);
      if (glint > 0.01) { pen.begin(); pen.arc(cx, cy, r - 2.6, 200, 60 * glint); pen.stroke(1.8); }
      pen.restore();
    } break;
    case 'tab-playlists': {
      // The slabs and their record. Selected, the slabs whip out in turn past their length and the
      // record hops onto the list and turns, "playing"; they hold there.
      const t = s; const mid = between(s);
      for (let i = 0; i <= 2; i++) {
        const reach = clamp01(t * 1.4 - i * 0.2);
        const head = PLAYLIST_HEADS[i] - 2.4 + 2.4 * reach + 1.8 * between(reach) - 1.2 * p;
        slab(pen, 2.4, head, 4.6 + i * 5.8, 3.2, false, true); pen.fill();
      }
      disc(pen, 17.6, 17.6 - 2.6 * mid, 3.9, 150 * t + 90 * mid);
    } break;
    case 'stardust': {
      const tw = 1 + 0.3 * hop(f, 0, 0.35); const tw2 = 1 + 0.5 * hop(f, 0.18, 0.35);
      star(pen, 10.4, 13, 7.8 * tw); pen.fill();
      star(pen, 18.6, 5.2, 3.4 * tw2); pen.fill(0.7);
    } break;
    case 'aurora': case 'silk': case 'caustics': {
      const phase = 3 * wobble(f, 0, 0.8);
      if (kind === 'aurora') {
        for (let i = 0; i <= 2; i++) {
          const y = 6.4 + i * 5.6; const sh = phase * (1 - i * 0.3);
          pen.begin(); pen.moveTo(3, y + 1.6); pen.cubicTo(8 + sh, y - 3, 13 + sh, y + 4.4, 21, y - 0.6);
          pen.stroke(2.5, AURORA[i]);
        }
      } else if (kind === 'silk') {
        for (let i = 0; i <= 1; i++) {
          const y = 9 + i * 6;
          pen.begin(); pen.moveTo(3, y); pen.cubicTo(8 + phase, y - 5, 12 - phase, y + 5, 21, y - 1.8);
          pen.stroke(i === 0 ? 2.6 : 2, i === 0 ? 1 : 0.6);
        }
      } else {
        pen.begin(); pen.moveTo(2.4, 12); pen.cubicTo(5.4, 4.6 + phase, 8.6, 4.6 + phase, 12, 12);
        pen.cubicTo(15.4, 19.4 - phase, 18.6, 19.4 - phase, 21.6, 12); pen.stroke(2.6);
      }
    } break;
    case 'neon': {
      const flick = 1 - 0.6 * hop(f, 0.05, 0.12) + 0.4 * hop(f, 0.2, 0.2);
      pen.begin(); pen.moveTo(3, 15.4); pen.lineTo(7.6, 8.4); pen.lineTo(12.2, 15.4); pen.lineTo(16.8, 8.4); pen.lineTo(21, 13);
      pen.stroke(5.8, 0.18 * flick); pen.stroke(2.6, Math.min(1, flick));
    } break;
    case 'ember': {
      const flick = hop(f, 0, 0.3) - 0.5 * hop(f, 0.3, 0.3);
      pen.scale(1 - 0.06 * flick, 1 + 0.14 * flick, 12, 20.5);
      pen.begin(); pen.moveTo(12, 3); pen.cubicTo(16.2, 7.8, 18.6, 11, 18.6, 14.4);
      pen.cubicTo(18.6, 18, 15.6, 20.8, 12, 20.8); pen.cubicTo(8.4, 20.8, 5.4, 18, 5.4, 14.4);
      pen.cubicTo(5.4, 11.6, 7.2, 9.6, 8.8, 8.2); pen.cubicTo(9.2, 10.6, 10.4, 11.6, 11.6, 12);
      pen.cubicTo(10.8, 9, 11, 6, 12, 3); pen.close(); pen.fill();
    } break;
    case 'refraction': {
      pen.rotate(8 * wobble(f, 0, 0.7), 12, 12);
      pen.begin(); pen.moveTo(4.6, 9.2); pen.lineTo(8.8, 4.4); pen.lineTo(15.2, 4.4); pen.lineTo(19.4, 9.2);
      pen.lineTo(12, 20.2); pen.close(); pen.fill(0.3); pen.stroke(W);
      pen.begin(); pen.moveTo(4.6, 9.2); pen.lineTo(19.4, 9.2); pen.moveTo(12, 9.2); pen.lineTo(12, 20.2); pen.stroke(1.6, 0.6);
    } break;
  }
  pen.restore();
}

const S_SCALE = 21 / 610;
const LOOP_SAMPLES = 72;

/** A chevron: winds back, dashes forward stretched thin, then recoils a touch before settling. */
function chevron(pen: IconPen, p: number, f: number) {
  const go = windup(f, 0, 0.45);
  const x = -1.2 * p + 3.4 * go - 0.7 * hop(f, 0.45, 0.25);
  const reach = 1.6 * Math.max(0, go);
  pen.begin(); pen.moveTo(9 + x - reach, 4.8 + reach * 0.6); pen.lineTo(16.2 + x, 12); pen.lineTo(9 + x - reach, 19.2 - reach * 0.6);
  pen.stroke(2.7);
}
/** The lens: a heavy ring (washed by `glass`) and its handle. */
function lens(pen: IconPen, cx: number, cy: number, r: number, glass: number) {
  pen.begin(); pen.circle(cx, cy, r);
  if (glass > 0) pen.fill(glass);
  pen.stroke(3);
  const hx = cx + (r + 1) * DIAGONAL; const hy = cy + (r + 1) * DIAGONAL;
  pen.begin(); pen.moveTo(hx, hy); pen.lineTo(hx + 4.4, hy + 4.4); pen.stroke(3.6);
}
/** One of the S's bars from x0 to x1: ends sliced on the logo's 40° cut, like its terminals. */
function slab(pen: IconPen, x0: number, x1: number, y: number, h: number, cutLeft: boolean, cutRight: boolean) {
  const k = h * CUT;
  pen.begin(); pen.moveTo(x0 + (cutLeft ? k : 0), y); pen.lineTo(x1, y);
  pen.lineTo(x1 - (cutRight ? k : 0), y + h); pen.lineTo(x0, y + h); pen.close();
}
/** A record: a ring with its label, and a groove mark at `turn` degrees so it visibly spins. */
function disc(pen: IconPen, cx: number, cy: number, r: number, turn: number) {
  pen.begin(); pen.circle(cx, cy, r); pen.stroke(2.5);
  pen.begin(); pen.circle(cx, cy, 1.3); pen.fill();
  pen.begin(); pen.arc(cx, cy, r * 0.55, 200 + turn, 60); pen.stroke(1.2, 0.7);
}
function wedge(pen: IconPen, ax: number, ay: number, bx: number, by: number, tipX: number, tipY: number, opacity = 1) {
  pen.begin(); pen.moveTo(ax, ay); pen.lineTo(tipX, tipY); pen.lineTo(bx, by); pen.close(); pen.solid(1.8, opacity);
}
/** An arrowhead sitting on a circle at `angle`, pointing along the clockwise tangent. */
function arrowOnCircle(pen: IconPen, cx: number, cy: number, r: number, angle: number, size: number) {
  const a = (angle * Math.PI) / 180; const c = Math.cos(a); const s = Math.sin(a);
  const ex = cx + r * c; const ey = cy + r * s;
  wedge(pen, ex - 2.9 * size * c, ey - 2.9 * size * s, ex + 2.9 * size * c, ey + 2.9 * size * s, ex - 3.4 * size * s, ey + 3.4 * size * c);
}
function speaker(pen: IconPen) {
  pen.begin(); pen.moveTo(3.2, 9.2); pen.lineTo(6.8, 9.2); pen.lineTo(11.6, 4.8); pen.lineTo(11.6, 19.2);
  pen.lineTo(6.8, 14.8); pen.lineTo(3.2, 14.8); pen.close(); pen.solid(1.8);
}
function heart(pen: IconPen) {
  pen.moveTo(12, 20.4);
  pen.cubicTo(5.2, 15.6, 2.6, 12.2, 2.6, 8.7); pen.cubicTo(2.6, 5.7, 4.9, 3.6, 7.6, 3.6);
  pen.cubicTo(9.5, 3.6, 11, 4.7, 12, 6.3); pen.cubicTo(13, 4.7, 14.5, 3.6, 16.4, 3.6);
  pen.cubicTo(19.1, 3.6, 21.4, 5.7, 21.4, 8.7); pen.cubicTo(21.4, 12.2, 18.8, 15.6, 12, 20.4); pen.close();
}
function star(pen: IconPen, x: number, y: number, r: number) {
  pen.begin(); pen.moveTo(x, y - r);
  pen.quadTo(x + r * 0.16, y - r * 0.16, x + r, y); pen.quadTo(x + r * 0.16, y + r * 0.16, x, y + r);
  pen.quadTo(x - r * 0.16, y + r * 0.16, x - r, y); pen.quadTo(x - r * 0.16, y - r * 0.16, x, y - r); pen.close();
}

/** The repeat loop (a rounded rect) walked clockwise from its top-left straight: point and tangent angle at u (laps). */
function loopPoint(u: number): [[number, number], number] {
  const x0 = 3.6; const y0 = 6.6; const x1 = 20.4; const y1 = 17.4; const r = 4.6;
  const w = x1 - x0 - 2 * r; const h = y1 - y0 - 2 * r; const q = (Math.PI * r) / 2;
  const total = 2 * w + 2 * h + 4 * q;
  let d = (((u % 1) + 1) % 1) * total;
  const parts: Array<[kind: 'line' | 'arc', length: number, ox: number, oy: number, angle: number]> = [
    ['line', w, x0 + r, y0, 0], ['arc', q, x1 - r, y0 + r, -90], ['line', h, x1, y0 + r, 90], ['arc', q, x1 - r, y1 - r, 0],
    ['line', w, x1 - r, y1, 180], ['arc', q, x0 + r, y1 - r, 90], ['line', h, x0, y1 - r, 270], ['arc', q, x0 + r, y0 + r, 180],
  ];
  for (const [kind, length, ox, oy, angle] of parts) {
    if (d <= length) {
      if (kind === 'arc') {
        const theta = ((angle + (90 * d) / length) * Math.PI) / 180;
        return [[ox + r * Math.cos(theta), oy + r * Math.sin(theta)], angle + (90 * d) / length + 90];
      }
      const rad = (angle * Math.PI) / 180;
      return [[ox + d * Math.cos(rad), oy + d * Math.sin(rad)], angle];
    }
    d -= length;
  }
  return [[x0 + r, y0], 0];
}
