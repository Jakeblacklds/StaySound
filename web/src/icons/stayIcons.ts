/**
 * StaySound's icon language. Source of truth for web/Tauri; the Android port
 * (modules/player-chrome/.../StayIcons.kt) is pinned to it by a golden fixture
 * (scripts/tests/stay-icons-golden-cases.ts → StayIconsGoldenTest). Change both together.
 *
 * "Corte": built on a disciplined 24-unit optical grid with a unified 2.1u stroke weight,
 * pure-fill rounded geometry (zero alpha-halo artifacts), and StaySound's 40° angled cut
 * used selectively where a bevel adds voice. Only the S logo leans.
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

const W = 2.1;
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

/**
 * Play splits into two quads (a trapezoid and a degenerate tip) so it morphs vertex-for-vertex
 * into pause. Coordinates are inset by 0.75 (half of solid(1.5)) so the final visual bounds match
 * crisp 4.2u pause bars with a generous 4.0u center gap.
 */
const PLAY_QUADS = [
  6.95, 5.55, 12.8, 8.775, 12.8, 15.225, 6.95, 18.45,
  12.8, 8.775, 18.65, 12, 18.65, 12, 12.8, 15.225,
];
const PAUSE_QUADS = [
  6.55, 5.55, 9.25, 5.55, 9.25, 18.45, 6.55, 18.45,
  14.75, 5.55, 17.45, 5.55, 17.45, 18.45, 14.75, 18.45,
];
const SLIDER_KNOB = [8.2, 15.8];
const EQ_KNOB = [14.4, 8.4, 12.8];
const PLAYING = [6.6, 13.8, 9.8];
const COLUMNS = [10.4, 15.4, 7.6];
const AURORA = [1, 0.72, 0.45];
const PLAYLIST_HEADS = [20.8, 15.4, 10.6];

export function drawStayIcon(pen: IconPen, kind: StayIconKind, press = 0, flourish = 1, state = 0): void {
  const p = press;
  const f = flourish;
  const s = state;
  pen.save();
  // Every interactive icon gives subtly under the finger; still marks don't.
  const squash = roleOf(kind) === 'still' ? 0 : p;
  pen.scale(1 - 0.07 * squash, 1 - 0.07 * squash, 12, 12);
  switch (kind) {
    case 'back': pen.scale(-1, 1, 12, 12); chevron(pen, p, f); break;
    case 'forward': chevron(pen, p, f); break;
    case 'down': {
      const y = 0.8 * p + 2.0 * hop(f, 0, 0.4) - 0.5 * hop(f, 0.4, 0.25);
      pen.begin(); pen.moveTo(5.8, 9.2 + y); pen.lineTo(12, 15.4 + y); pen.lineTo(18.2, 9.2 + y); pen.stroke(2.2);
    } break;
    case 'close': case 'add': {
      pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 12, 12);
      pen.begin();
      if (kind === 'close') { pen.moveTo(6.4, 6.4); pen.lineTo(17.6, 17.6); pen.moveTo(17.6, 6.4); pen.lineTo(6.4, 17.6); }
      else { pen.moveTo(12, 4.8); pen.lineTo(12, 19.2); pen.moveTo(4.8, 12); pen.lineTo(19.2, 12); }
      pen.stroke(2.2);
    } break;
    case 'more': case 'more-vertical':
      if (kind === 'more-vertical') pen.rotate(90, 12, 12);
      // A refined wave runs through three crisp dots: each hops and settles softly.
      for (let i = 0; i <= 2; i++) {
        const jump = hop(f, 0.08 + i * 0.1, 0.32); const land = hop(f, 0.32 + i * 0.1, 0.16);
        const y = -2.8 * jump; const sq = 0.22 * land - 0.14 * jump;
        const cx = 5.5 + i * 6.5; const r = 1.75;
        pen.begin();
        pen.roundRect(cx - r * (1 + sq), 12 + y - r * (1 - sq), cx + r * (1 + sq), 12 + y + r * (1 - sq), r * (1 - Math.abs(sq)));
        pen.fill();
      } break;
    case 'check': {
      pen.begin(); pen.moveTo(5.0, 12.6); pen.lineTo(9.8, 17.4); pen.lineTo(19.2, 6.8);
      pen.strokeTrim(2.25, outCubic(seg(f, 0, 0.45)));
    } break;
    case 'check-circle': case 'circle': {
      // Ticking a box: the disc softly fills and its check draws on, and both stay.
      pen.begin(); pen.circle(12, 12, 8.9);
      if (s > 0) pen.fill(0.2 * clamp01(s));
      pen.stroke(W);
      if (kind === 'check-circle') {
        pen.begin(); pen.moveTo(8.0, 12.3); pen.lineTo(10.8, 15.1); pen.lineTo(16.2, 9.1);
        pen.strokeTrim(2.15, clamp01(s));
      }
    } break;
    case 'search': {
      // The lens sweeps gently like an eye scanning, then settles home.
      const dx = 1.2 * wobble(f, 0, 0.72) - 0.5 * p; const dy = -0.9 * hop(f, 0, 0.48);
      lens(pen, 10.6 + dx, 10.6 + dy, 6.1, 0);
    } break;
    case 'settings': {
      for (let i = 0; i <= 1; i++) {
        const y = i === 0 ? 7.6 : 16.4;
        pen.begin(); pen.moveTo(3.4, y); pen.lineTo(20.6, y); pen.stroke(2.0, 0.36);
        const x = SLIDER_KNOB[i] + 2.4 * wobble(f, i * 0.12, 0.68) * (i === 0 ? 1 : -1);
        pen.begin(); pen.circle(x, y, 2.65); pen.fill();
      }
    } break;
    case 'equalizer': {
      for (let i = 0; i <= 2; i++) {
        const x = 5.4 + i * 6.6;
        pen.begin(); pen.moveTo(x, 4.0); pen.lineTo(x, 20.0); pen.stroke(2.0, 0.36);
        const y = EQ_KNOB[i] + 2.4 * wobble(f, i * 0.1, 0.68) * (i === 1 ? 1 : -1);
        pen.begin(); pen.circle(x, y, 2.2); pen.fill();
      }
    } break;
    case 'refresh': {
      pen.rotate(360 * outCubic(seg(f, 0, 0.7)) - 360 + 26 * p, 12, 12);
      pen.begin(); pen.arc(12, 12, 7.8, -50, 282); pen.stroke(W);
      chevronOnCircle(pen, 12, 12, 7.8, 232, 2.5, W);
    } break;
    case 'sync': {
      // Two half-loops chasing each other; the pair turns half a lap on release.
      pen.rotate(180 * outCubic(seg(f, 0, 0.7)) - 180 + 22 * p, 12, 12);
      for (const start of [198, 18]) {
        pen.begin(); pen.arc(12, 12, 7.6, start, 124); pen.stroke(2.05);
        chevronOnCircle(pen, 12, 12, 7.6, start + 124, 2.25, 2.05);
      }
    } break;
    case 'spinner': {
      pen.begin(); pen.arc(12, 12, 8.2, -90, 270); pen.stroke(2.15);
      pen.begin(); pen.circle(20.2, 12, 1.3); pen.fill(0.45);
    } break;
    case 'download': {
      // Lifts gently, drops cleanly into the tray (never piercing it), and the tray cushions the landing.
      const drop = 0.8 * p + 2.4 * windup(f, 0, 0.44);
      const land = hop(f, 0.3, 0.28);
      pen.begin(); pen.moveTo(12, 3.8 + drop * 0.85); pen.lineTo(12, 14.8 + drop); pen.stroke(2.15);
      pen.begin();
      pen.moveTo(7.4 - 0.5 * land, 10.6 + drop);
      pen.lineTo(12, 15.2 + drop - 0.3 * land);
      pen.lineTo(16.6 + 0.5 * land, 10.6 + drop);
      pen.stroke(2.15);
      const ty = 0.9 * land;
      pen.begin();
      pen.moveTo(4.4 - 0.6 * land, 15.4 + ty);
      pen.lineTo(4.4 - 0.6 * land, 18.0 + ty);
      pen.quadTo(4.4 - 0.6 * land, 19.8 + ty, 6.2, 19.8 + ty);
      pen.lineTo(17.8, 19.8 + ty);
      pen.quadTo(19.6 + 0.6 * land, 19.8 + ty, 19.6 + 0.6 * land, 18.0 + ty);
      pen.lineTo(19.6 + 0.6 * land, 15.4 + ty);
      pen.stroke(2.15);
    } break;
    case 'heart': {
      // Loved: swells cleanly with a subtle beat and settles filled; stays filled while loved.
      const t = clamp01(s); const mid = between(s);
      const beat = 0.94 + 0.06 * s + 0.12 * mid;
      pen.rotate(-5 * mid, 12, 20.0);
      pen.scale(beat, beat, 12, 12.2);
      pen.begin(); heart(pen);
      if (t > 0) pen.fill(t);
      pen.stroke(W);
    } break;
    case 'trash': {
      const lift = hop(f, 0, 0.48);
      pen.save(); pen.translate(0, -1.8 * lift); pen.rotate(-15 * lift, 4.4, 6.8);
      // Contoured lid bar + arched handle.
      pen.begin(); pen.moveTo(4.2, 6.8); pen.lineTo(19.8, 6.8); pen.stroke(2.1);
      pen.begin();
      pen.moveTo(8.8, 6.8); pen.lineTo(9.3, 4.6); pen.quadTo(9.6, 3.6, 10.6, 3.6);
      pen.lineTo(13.4, 3.6); pen.quadTo(14.4, 3.6, 14.7, 4.6); pen.lineTo(15.2, 6.8);
      pen.stroke(1.95);
      pen.restore();
      // Tapered architectural body with subtle duotone fill and twin ribs.
      pen.begin();
      pen.moveTo(6.0, 6.8); pen.lineTo(7.0, 18.8); pen.quadTo(7.15, 20.4, 8.75, 20.4);
      pen.lineTo(15.25, 20.4); pen.quadTo(16.85, 20.4, 17.0, 18.8); pen.lineTo(18.0, 6.8);
      pen.fill(0.14);
      pen.stroke(2.05);
      pen.begin(); pen.moveTo(10.1, 10.4); pen.lineTo(10.4, 16.6); pen.moveTo(13.9, 10.4); pen.lineTo(13.6, 16.6);
      pen.stroke(1.65, 0.65);
    } break;
    case 'drag': {
      pen.begin(); pen.moveTo(5.0, 9.2); pen.lineTo(19.0, 9.2); pen.moveTo(5.0, 14.8); pen.lineTo(19.0, 14.8); pen.stroke(2.1);
    } break;
    case 'queue': {
      // "This one, then these": each song a disc, the playing one holed and lit, the next ones stepping up.
      const pulse = hop(f, 0, 0.35);
      pen.begin(); pen.circle(6, 5.8, 2.25 + 0.35 * pulse - 0.2 * p); pen.stroke(2.3);
      pen.begin(); pen.roundRect(11.4, 4.6, 21 - 0.6 * p, 7.0, 1.2); pen.fill();
      QUEUE_NEXT.forEach(([y, right, o], i) => {
        const up = hop(f, 0.3 + i * 0.1, 0.38); const lift = 0.9 * up;
        pen.begin(); pen.circle(6, y - lift, 2.2); pen.fill(o + (1 - o) * up);
        pen.begin(); pen.roundRect(11.4, y - 1.2 - lift, right - 0.6 * p, y + 1.2 - lift, 1.2); pen.fill(o + (1 - o) * up);
      });
    } break;
    case 'playlist': case 'playlist-add': {
      // Sleek Corte-bevelled track bars with crisp vinyl badge or + sign.
      const rows = 3;
      for (let i = 0; i < rows; i++) {
        const head = PLAYLIST_HEADS[i] + 1.2 * wobble(f, i * 0.09, 0.58) - 0.9 * p;
        const cutR = i < 2;
        if (cutR) {
          slab(pen, 2.8, head, 5.0 + i * 5.2, 2.2, false, true, 0.72); pen.fill();
        } else {
          pen.begin(); pen.roundRect(2.8, 5.0 + i * 5.2, head, 5.0 + i * 5.2 + 2.2, 1.1); pen.fill();
        }
      }
      if (kind === 'playlist') {
        miniDisc(pen, 17.2, 16.8, 4.0, 360 * outCubic(seg(f, 0.1, 0.7)));
      } else {
        pen.save(); pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 17.4, 16.8);
        pen.begin(); pen.moveTo(17.4, 13.4); pen.lineTo(17.4, 20.2); pen.moveTo(14.0, 16.8); pen.lineTo(20.8, 16.8);
        pen.stroke(2.15); pen.restore();
      }
    } break;
    case 'lyrics': {
      // A karaoke mic held mid-song: its grille lit by the words' angled sweep, which runs across it on a tap.
      const tilt = 38 + 7 * wobble(f, 0.05, 0.75) - 3 * p;
      pen.save(); pen.rotate(tilt, 12, 12);
      const lit = 0.6 + 4.6 * hop(f, 0, 0.55) - 0.8 * p;
      pen.begin(); pen.circle(12, 6.4, 4.7); pen.fill(0.32);
      micSweep(pen, 12, 6.4, 4.7, lit);
      pen.begin(); pen.roundRect(9.3, 11.3, 14.7, 13.4, 0.7); pen.fill();
      pen.begin(); pen.moveTo(9.9, 14.1); pen.lineTo(14.1, 14.1); pen.lineTo(13.1, 21.4); pen.quadTo(12, 22.6, 10.9, 21.4); pen.close(); pen.fill();
      pen.restore();
    } break;
    case 'disc': {
      const turn = 720 * outCubic(seg(f, 0, 0.85));
      pen.begin(); pen.circle(12, 12, 8.8); pen.fill(0.12); pen.stroke(W);
      pen.begin(); pen.circle(12, 12, 2.5); pen.stroke(1.85);
      // Twin opposite sheen arcs so the disc reads unmistakably as spinning vinyl/CD.
      pen.begin(); pen.arc(12, 12, 5.6, 205 + turn, 54); pen.stroke(1.5, 0.65);
      pen.begin(); pen.arc(12, 12, 5.6, 25 + turn, 54); pen.stroke(1.5, 0.4);
    } break;
    case 'artist': {
      const bob = -1.4 * hop(f, 0, 0.34) + 0.4 * hop(f, 0.34, 0.2);
      pen.begin(); pen.circle(12, 7.4 + bob, 3.7); pen.fill();
      // Smooth modern shoulder arch with clean rounded bottom ends.
      pen.begin();
      pen.moveTo(4.4, 19.2);
      pen.cubicTo(4.6, 15.2, 7.8, 13.4, 12, 13.4);
      pen.cubicTo(16.2, 13.4, 19.4, 15.2, 19.6, 19.2);
      pen.quadTo(19.6, 20.6, 18.0, 20.6);
      pen.lineTo(6.0, 20.6);
      pen.quadTo(4.4, 20.6, 4.4, 19.2);
      pen.close(); pen.fill();
    } break;
    case 'music': {
      // Sculpted beamed eighth-note with StaySound's sloped top beam and tilted oval noteheads.
      const air = hop(f, 0, 0.42); const land = hop(f, 0.42, 0.2);
      pen.translate(0, -2.4 * air);
      pen.rotate(-5 * air + 3 * land, 12, 18);
      pen.scale(1 + 0.06 * land, 1 - 0.1 * land, 12, 19.6);
      // Sloped beam connecting the two stems.
      roundedPoly(pen, [[8.4, 5.8], [19.8, 3.8], [19.8, 6.4], [8.4, 8.4]], 0.85, 1);
      // Stems.
      pen.begin(); pen.moveTo(9.4, 7.0); pen.lineTo(9.4, 17.4); pen.moveTo(18.8, 5.2); pen.lineTo(18.8, 15.6); pen.stroke(2.0);
      // Tilted oval noteheads.
      notehead(pen, 6.8, 17.8);
      notehead(pen, 16.2, 16.0);
    } break;
    case 'mic': {
      // Recording: the capsule fills cleanly while live; distinct cradle, stem and base.
      pen.begin(); pen.roundRect(9.0, 3.0, 15.0, 13.2, 3.0); pen.fill(0.18 + 0.82 * clamp01(s)); pen.stroke(2.0);
      pen.begin(); pen.moveTo(5.8, 10.6); pen.cubicTo(5.8, 14.6, 8.4, 16.8, 12, 16.8); pen.cubicTo(15.6, 16.8, 18.2, 14.6, 18.2, 10.6); pen.stroke(2.0);
      pen.begin(); pen.moveTo(12, 16.8); pen.lineTo(12, 20.4); pen.stroke(2.0);
      pen.begin(); pen.moveTo(8.6, 20.4); pen.lineTo(15.4, 20.4); pen.stroke(2.1);
    } break;
    case 'edit': {
      pen.save();
      pen.rotate(-10 * wobble(f, 0, 0.68), 5.2, 18.8);
      // Sleek architectural pencil with inner ferrule cut.
      pen.begin();
      pen.moveTo(15.8, 4.0); pen.lineTo(20.0, 8.2); pen.lineTo(9.2, 19.0);
      pen.lineTo(4.4, 20.0); pen.lineTo(5.4, 15.2); pen.close();
      pen.fill(0.14); pen.stroke(2.0);
      pen.begin(); pen.moveTo(13.6, 6.2); pen.lineTo(17.8, 10.4); pen.stroke(1.7);
      pen.restore();
      pen.begin(); pen.moveTo(13.2, 20.0); pen.lineTo(20.0, 20.0); pen.stroke(2.0, 0.45);
    } break;
    case 'playing': {
      // The now-playing bars stand up while the track plays and rest low when paused.
      for (let i = 0; i <= 2; i++) {
        const x = 4.9 + i * 5.7;
        const h = mix(2.8, PLAYING[i], clamp01(s)) * (1 + 0.22 * wobble(f, i * 0.08, 0.6));
        pen.begin(); pen.roundRect(x, 20.0 - h, x + 2.8, 20.0, 1.4); pen.fill();
      }
    } break;
    case 'columns': {
      for (let i = 0; i <= 2; i++) {
        const x = 4.9 + i * 5.7;
        const h = COLUMNS[i] * (1 + 0.22 * wobble(f, i * 0.08, 0.6));
        pen.begin(); pen.roundRect(x, 20.0 - h, x + 2.8, 20.0, 1.4); pen.fill(0.55 + 0.45 * (i % 2));
      }
    } break;
    case 'play': case 'pause': {
      const go = windup(f, 0, 0.4);
      pen.translate(-0.8 * p + 1.6 * go, 0);
      pen.scale(1 + 0.08 * Math.max(0, go), 1 - 0.06 * Math.max(0, go), 12, 12);
      if (kind === 'play') {
        wedge(pen, 6.2, 4.8, 6.2, 19.2, 19.4, 12, 1, 1.5);
      } else {
        pen.begin(); pen.roundRect(5.8, 4.8, 10.0, 19.2, 1.5); pen.roundRect(14.0, 4.8, 18.2, 19.2, 1.5); pen.fill();
      }
    } break;
    case 'play-pause': {
      // The wedge splits into two crisp pause bars (state 0 = play, 1 = pause); spring may overshoot.
      pen.save();
      const mid = between(s);
      pen.scale((1 - 0.07 * p) * (1 + 0.08 * mid), (1 - 0.07 * p) * (1 - 0.06 * mid), 12, 12);
      for (let half = 0; half <= 1; half++) {
        pen.begin();
        for (let corner = 0; corner <= 3; corner++) {
          const i = half * 8 + corner * 2;
          const x = mix(PLAY_QUADS[i], PAUSE_QUADS[i], s);
          const y = mix(PLAY_QUADS[i + 1], PAUSE_QUADS[i + 1], s);
          if (corner === 0) pen.moveTo(x, y); else pen.lineTo(x, y);
        }
        pen.close(); pen.solid(1.5);
      }
      pen.restore();
    } break;
    case 'next': case 'previous': {
      if (kind === 'previous') pen.scale(-1, 1, 12, 12);
      // Pure-fill rounded wedge eliminates double-alpha halo artifacts during the dash/fade.
      const run = seg(f, 0.08, 0.36);
      const out = 5.6 * outCubic(run) - 1.3 * hop(f, 0, 0.12) - 1.0 * p;
      const stretch = 1 + 0.24 * hop(f, 0.08, 0.36);
      const leaving = 1 - seg(f, 0.12, 0.28);
      if (leaving > 0.01) {
        wedge(pen, 4.4 + out, 5.6 + 1.1 * (stretch - 1), 4.4 + out, 18.4 - 1.1 * (stretch - 1), 4.4 + out + 10.2 * stretch, 12, leaving, 1.35);
      }
      const arriving = seg(f, 0.34, 0.2);
      if (arriving > 0.01) {
        const x = -6.2 * (1 - outBack(seg(f, 0.34, 0.5))) - 1.0 * p;
        wedge(pen, 4.4 + x, 5.6, 4.4 + x, 18.4, 14.6 + x, 12, arriving, 1.35);
      }
      const hit = hop(f, 0.2, 0.3);
      pen.begin(); pen.roundRect(16.4 + 0.9 * hit, 5.6 - 0.8 * hit, 19.0 + 0.9 * hit, 18.4 + 0.8 * hit, 1.2); pen.fill();
    } break;
    case 'seek-back': case 'seek-forward': {
      // Ten seconds either way: clean outer loop + sharp typographic "10" with generous air.
      pen.save();
      if (kind === 'seek-back') pen.scale(-1, 1, 12, 12);
      pen.rotate(-22 * p + 26 * wobble(f, 0, 0.7), 12, 12);
      pen.begin(); pen.arc(12, 12, 8.6, -12, 282); pen.stroke(2.0);
      chevronOnCircle(pen, 12, 12, 8.6, 270, 2.2, 2.0);
      pen.restore();
      // Typographic "1" with subtle top flag + sleek oval "0".
      pen.begin(); pen.moveTo(8.1, 10.6); pen.lineTo(9.4, 9.5); pen.lineTo(9.4, 14.9); pen.stroke(1.65);
      pen.begin(); pen.roundRect(11.9, 9.5, 15.7, 14.9, 1.9); pen.stroke(1.65);
    } break;
    case 'shuffle': {
      // Symmetric S-curves with crisp open chevrons; horizontal lead/trail separates the heads as they cross.
      const mid = between(s);
      for (let lane = 0; lane <= 1; lane++) {
        const from = lane === 0 ? 16.8 : 7.2; const to = mix(from, lane === 0 ? 7.2 : 16.8, s);
        const bow = (lane === 0 ? 2.0 : -2.0) * mid; const head = 19.0 + (lane === 0 ? 1.3 : -0.9) * mid;
        pen.begin(); pen.moveTo(3.2, from); pen.cubicTo(9.8, from + bow, 12.2, to + bow, head, to); pen.stroke(2.15);
        pen.begin(); pen.moveTo(head - 2.6, to - 2.6); pen.lineTo(head + 0.4, to); pen.lineTo(head - 2.6, to + 2.6); pen.stroke(2.15);
      }
    } break;
    case 'repeat': case 'repeat-one': {
      // Clean stadium loop with horizontal top arrowhead; closes smoothly when on, with ample room for "1".
      const t = clamp01(s);
      pen.save(); pen.rotate(20 * between(s), 12, 12);
      pen.begin();
      const from = 0.25; const to = from + mix(0.77, 0.89, t);
      for (let i = 0; i <= LOOP_SAMPLES; i++) {
        const [x, y] = loopPoint(from + ((to - from) * i) / LOOP_SAMPLES)[0];
        if (i === 0) pen.moveTo(x, y); else pen.lineTo(x, y);
      }
      pen.stroke(W);
      const [[hx, hy], angle] = loopPoint(to);
      pen.save(); pen.translate(hx, hy); pen.rotate(angle, 0, 0);
      pen.begin(); pen.moveTo(-2.2, -2.2); pen.lineTo(0.6, 0); pen.lineTo(-2.2, 2.2); pen.stroke(W);
      pen.restore();
      pen.restore();
      if (kind === 'repeat-one') {
        pen.begin(); pen.moveTo(10.7, 11.2); pen.lineTo(12.2, 10.0); pen.lineTo(12.2, 15.0); pen.stroke(1.85);
      }
    } break;
    case 'github':
      pen.scale(0.88, 0.88, 12, 12);
      pen.begin(); pen.svgPath(GITHUB_MARK); pen.fill();
      break;
    case 'undo': case 'redo': {
      if (kind === 'redo') pen.scale(-1, 1, 12, 12);
      const dash = -1.5 * hop(f, 0, 0.4) + 1.0 * p;
      pen.begin(); pen.moveTo(5.0 + dash, 9.2); pen.lineTo(14.4, 9.2); pen.cubicTo(18.0, 9.2, 20.0, 11.4, 20.0, 14.5);
      pen.cubicTo(20.0, 17.6, 18.0, 19.8, 14.4, 19.8); pen.lineTo(10.0, 19.8); pen.stroke(W);
      pen.begin(); pen.moveTo(8.2 + dash, 5.8); pen.lineTo(4.6 + dash, 9.2); pen.lineTo(8.2 + dash, 12.6); pen.stroke(W);
    } break;
    case 'error': case 'alert': case 'info': case 'warning': {
      if (kind === 'error') { pen.begin(); pen.circle(12, 12, 8.9); pen.stroke(W); }
      if (kind === 'warning') {
        pen.begin(); pen.moveTo(12, 3.8); pen.lineTo(20.8, 19.4); pen.lineTo(3.2, 19.4); pen.close(); pen.stroke(W);
      }
      const [top, bottom, dot] = kind === 'info' ? [11.0, 16.8, 7.2] : kind === 'warning' ? [9.8, 14.0, 16.8]
        : kind === 'error' ? [7.4, 13.0, 16.4] : [5.2, 13.8, 18.2];
      pen.begin(); pen.moveTo(12, top); pen.lineTo(12, bottom); pen.stroke(2.15);
      pen.begin(); pen.circle(12, dot, 1.3); pen.fill();
    } break;
    case 'share': {
      const launch = -2.4 * hop(f, 0, 0.42) + 0.9 * p;
      pen.begin(); pen.moveTo(4.6, 12.8); pen.lineTo(4.6, 18.0); pen.quadTo(4.6, 20.0, 6.6, 20.0);
      pen.lineTo(17.4, 20.0); pen.quadTo(19.4, 20.0, 19.4, 18.0); pen.lineTo(19.4, 12.8); pen.stroke(2.15);
      pen.begin(); pen.moveTo(12, 4.4 + launch); pen.lineTo(12, 14.8 + launch * 0.85); pen.stroke(2.15);
      pen.begin(); pen.moveTo(7.6, 8.6 + launch); pen.lineTo(12, 4.2 + launch); pen.lineTo(16.4, 8.6 + launch); pen.stroke(2.15);
    } break;
    case 'layers': {
      // Iconic stacked isometric planes that lift cleanly in cascade on tap.
      const l0 = -1.2 * hop(f, 0, 0.36);
      const l1 = -1.0 * hop(f, 0.1, 0.36);
      const l2 = -0.8 * hop(f, 0.2, 0.36);
      // Top solid plane.
      roundedPoly(pen, [[12, 3.6 + l0], [20.4, 8.2 + l0], [12, 12.8 + l0], [3.6, 8.2 + l0]], 0.9, 1);
      // Middle plane chevron.
      pen.begin(); pen.moveTo(3.8, 12.4 + l1); pen.lineTo(12, 16.8 + l1); pen.lineTo(20.2, 12.4 + l1); pen.stroke(2.05, 0.72);
      // Bottom plane chevron.
      pen.begin(); pen.moveTo(3.8, 16.4 + l2); pen.lineTo(12, 20.6 + l2); pen.lineTo(20.2, 16.4 + l2); pen.stroke(2.05, 0.42);
    } break;
    case 'font': {
      pen.begin(); pen.moveTo(5.0, 19.6); pen.lineTo(12, 4.4); pen.lineTo(19.0, 19.6); pen.moveTo(7.8, 14.2); pen.lineTo(16.2, 14.2);
      pen.stroke(2.2);
    } break;
    case 'keyboard': {
      pen.begin(); pen.roundRect(2.8, 6.2, 21.2, 17.8, 2.4); pen.fill(0.1); pen.stroke(W);
      for (let i = 0; i <= 3; i++) { const x = 6.1 + i * 3.5; pen.begin(); pen.roundRect(x, 9.1, x + 1.8, 10.9, 0.6); pen.fill(); }
      pen.begin(); pen.roundRect(7.8, 13.4, 16.2, 15.0, 0.8); pen.fill();
    } break;
    case 'phone': {
      pen.begin(); pen.roundRect(6.8, 2.8, 17.2, 21.2, 2.6); pen.fill(0.1); pen.stroke(W);
      pen.begin(); pen.moveTo(10.2, 17.8); pen.lineTo(13.8, 17.8); pen.stroke(1.9);
    } break;
    case 'folder': {
      pen.begin(); pen.moveTo(3.2, 7.2); pen.quadTo(3.2, 5.2, 5.2, 5.2); pen.lineTo(9.4, 5.2); pen.lineTo(11.4, 7.6);
      pen.lineTo(18.8, 7.6); pen.quadTo(20.8, 7.6, 20.8, 9.6); pen.lineTo(20.8, 17.2); pen.quadTo(20.8, 19.2, 18.8, 19.2);
      pen.lineTo(5.2, 19.2); pen.quadTo(3.2, 19.2, 3.2, 17.2); pen.close(); pen.fill(0.18); pen.stroke(W);
    } break;
    case 'volume': case 'volume-mute': {
      speaker(pen);
      if (kind === 'volume-mute') {
        pen.save(); pen.rotate(90 * outBack(seg(f, 0, 0.55)) - 90, 17.6, 12);
        pen.begin(); pen.moveTo(15.2, 9.6); pen.lineTo(20.0, 14.4); pen.moveTo(20.0, 9.6); pen.lineTo(15.2, 14.4); pen.stroke(W);
        pen.restore();
      } else {
        // state is the level: the near wave shows from 0, the far one fades in past half.
        for (let i = 0; i <= 1; i++) {
          const level = i === 0 ? Math.min(1, s * 3) : Math.max(0, s * 2 - 1);
          if (level <= 0.01) continue;
          pen.begin(); pen.arc(11.2, 12, i === 0 ? 4.0 : 7.3, -46, 92); pen.stroke(2.05, level);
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
      const k = mix(0.88, 1.0, t) * (1 - 0.05 * p);
      pen.scale(k * (1 + 0.08 * mid), k * (1 - 0.06 * mid), 0, 0);
      pen.scale(S_SCALE, S_SCALE, 0, 0);
      pen.translate(-503, -511);
      pen.begin(); pen.svgPath(S_MARK); pen.fill();
      pen.restore();
      const floor = clamp01(t * 1.35 - 0.35);
      const spread = floor * (1 - 0.42 * air + 0.24 * land);
      if (floor > 0.01 && spread > 0.12) {
        slab(pen, 12 - 5.4 * spread, 12 + 5.0 * spread, 19.8, 1.65, true, true, 0.8);
        pen.fill(floor * (0.55 - 0.25 * air + 0.3 * land));
      }
    } break;
    case 'tab-library': {
      // The jacket and its record. Held: the record has slid out and turned. Arriving (f): the
      // record tucks in, shoots out past its mark with a light running over its grooves, and the
      // whole jacket rocks on its foot as it comes back.
      const t = s; const mid = between(s);
      const tuck = hop(f, 0, 0.3); const shoot = hop(f, 0.16, 0.42); const rock = wobble(f, 0.3, 0.7);
      pen.save(); pen.rotate(3 * tuck - 4 * rock, 8.4, 18);
      const recoil = -0.6 * mid;
      const clipX = 15.1 + recoil;
      const cx = 14.8 + 2.0 * t - 0.6 * p - 1.6 * tuck + 1.2 * shoot;
      const cy = 12.0 - 0.3 * mid - 0.5 * shoot;
      const r = 5.3;
      clippedVinyl(pen, cx, cy, r, clipX, 160 * t + 90 * mid, clamp01(t));
      const shine = hop(f, 0.2, 0.5);
      if (shine > 0.01 && cx > clipX + 1) {
        const gr = r * 0.62;
        const gHalf = (Math.acos(Math.min(0.95, Math.max(-0.95, (clipX - cx) / gr))) * 180) / Math.PI;
        const a0 = -gHalf + 6 + (2 * gHalf - 34) * seg(f, 0.2, 0.5);
        pen.begin(); pen.arc(cx, cy, gr, a0, 22); pen.stroke(1.4, 0.95 * shine);
      }
      pen.save(); pen.translate(recoil, 0);
      pen.begin(); pen.roundRect(2.4, 6.0, 14.4, 18.0, 2.0); pen.fill(0.14 + 0.18 * clamp01(t)); pen.stroke(2.0);
      pen.begin(); pen.moveTo(5.4, 6.4); pen.lineTo(5.4, 17.6); pen.stroke(1.4, 0.42);
      pen.restore();
      pen.restore();
    } break;
    case 'tab-search': {
      // The lens. Held: tilted into focus with tinted glass and a glint. Arriving (f): it cocks
      // back, swings forward, a shine crosses the glass and a focus ring opens out while it
      // scans left and right before settling.
      const t = s; const mid = between(s);
      const cock = hop(f, 0, 0.28); const swing = hop(f, 0.12, 0.5); const scan = wobble(f, 0.36, 0.64);
      pen.save(); pen.rotate(-8 * t - 7 * mid + 12 * cock - 10 * swing, 19.2, 19.2);
      const cx = 10.6 - 0.35 * p - 0.7 * mid - 0.6 * swing + 1.5 * scan;
      const cy = 10.6 - 0.35 * p - 0.7 * mid - 0.6 * swing;
      const r = 6.1 + 0.3 * t + 0.45 * mid - 0.5 * cock + 0.35 * swing;
      lens(pen, cx, cy, r, 0.18 * clamp01(t));
      const glint = clamp01(t * 1.5 - 0.5);
      if (glint > 0.01) { pen.begin(); pen.arc(cx, cy, r - 2.3, 204, 56 * glint); pen.stroke(1.5, 0.78 * glint); }
      const shine = hop(f, 0.2, 0.42);
      if (shine > 0.01) { pen.begin(); pen.arc(cx, cy, r - 2.3, 150 + 150 * seg(f, 0.2, 0.42), 34); pen.stroke(1.5, 0.9 * shine); }
      const ping = seg(f, 0.34, 0.46);
      const ring = 0.45 * (1 - ping) * Math.min(1, ping * 6);
      if (ring > 0.01) { pen.begin(); pen.circle(cx, cy, r + 0.4 + 3.2 * outCubic(ping)); pen.stroke(0.4 + 1.3 * (1 - ping), ring); }
      pen.restore();
    } break;
    case 'tab-playlists': {
      // Corte track bars and a disc. Held: the bars reach out and the disc has turned. Arriving
      // (f): the bars pull in and fire out one after another; the disc hops, spins and bounces.
      const t = s; const mid = between(s);
      const pull = hop(f, 0, 0.28);
      for (let i = 0; i <= 2; i++) {
        const reach = clamp01(t * 1.4 - i * 0.2);
        const head = PLAYLIST_HEADS[i] - 1.8 + 1.8 * reach + 1.2 * between(reach) - 0.8 * p
          - 1.4 * pull + 1.8 * hop(f, 0.14 + i * 0.07, 0.36);
        if (i < 2) {
          slab(pen, 2.8, head, 5.0 + i * 5.2, 2.2, false, true, 0.72); pen.fill();
        } else {
          pen.begin(); pen.roundRect(2.8, 5.0 + i * 5.2, head, 5.0 + i * 5.2 + 2.2, 1.1); pen.fill();
        }
      }
      const spin = (360 * inOut(seg(f, 0.1, 0.8))) % 360;
      miniDisc(pen, 17.2, 16.8 - 1.8 * mid - 3.2 * hop(f, 0.1, 0.34) - 0.9 * hop(f, 0.44, 0.16), 4.0, 150 * t + 90 * mid + spin);
    } break;
    case 'stardust': {
      const tw = 1 + 0.24 * hop(f, 0, 0.35); const tw2 = 1 + 0.4 * hop(f, 0.18, 0.35);
      star(pen, 10.2, 13.0, 7.6 * tw); pen.fill();
      star(pen, 18.4, 5.4, 3.2 * tw2); pen.fill(0.72);
    } break;
    case 'aurora': case 'silk': case 'caustics': {
      const phase = 2.6 * wobble(f, 0, 0.78);
      if (kind === 'aurora') {
        for (let i = 0; i <= 2; i++) {
          const y = 6.6 + i * 5.4; const sh = phase * (1 - i * 0.3);
          pen.begin(); pen.moveTo(3.2, y + 1.5); pen.cubicTo(8.2 + sh, y - 2.8, 13.2 + sh, y + 4.0, 20.8, y - 0.6);
          pen.stroke(2.15, AURORA[i]);
        }
      } else if (kind === 'silk') {
        for (let i = 0; i <= 1; i++) {
          const y = 9.2 + i * 5.6;
          pen.begin(); pen.moveTo(3.2, y); pen.cubicTo(8.2 + phase, y - 4.6, 12.2 - phase, y + 4.6, 20.8, y - 1.6);
          pen.stroke(i === 0 ? 2.2 : 1.8, i === 0 ? 1 : 0.6);
        }
      } else {
        pen.begin(); pen.moveTo(2.8, 12); pen.cubicTo(5.6, 5.0 + phase, 8.8, 5.0 + phase, 12, 12);
        pen.cubicTo(15.2, 19.0 - phase, 18.4, 19.0 - phase, 21.2, 12); pen.stroke(2.2);
      }
    } break;
    case 'neon': {
      const flick = 1 - 0.55 * hop(f, 0.05, 0.12) + 0.35 * hop(f, 0.2, 0.2);
      pen.begin(); pen.moveTo(3.2, 15.0); pen.lineTo(7.6, 8.6); pen.lineTo(12.0, 15.0); pen.lineTo(16.4, 8.6); pen.lineTo(20.8, 13.0);
      pen.stroke(4.8, 0.18 * flick); pen.stroke(2.15, Math.min(1, flick));
    } break;
    case 'ember': {
      const flick = hop(f, 0, 0.3) - 0.5 * hop(f, 0.3, 0.3);
      pen.scale(1 - 0.05 * flick, 1 + 0.12 * flick, 12, 20.2);
      pen.begin(); pen.moveTo(12, 3.4); pen.cubicTo(16.0, 7.8, 18.2, 11.0, 18.2, 14.3);
      pen.cubicTo(18.2, 17.8, 15.4, 20.4, 12, 20.4); pen.cubicTo(8.6, 20.4, 5.8, 17.8, 5.8, 14.3);
      pen.cubicTo(5.8, 11.6, 7.4, 9.6, 9.0, 8.4); pen.cubicTo(9.4, 10.6, 10.4, 11.5, 11.5, 11.9);
      pen.cubicTo(10.8, 9.0, 11.0, 6.2, 12, 3.4); pen.close(); pen.fill();
    } break;
    case 'refraction': {
      pen.rotate(7 * wobble(f, 0, 0.7), 12, 12);
      pen.begin(); pen.moveTo(4.6, 9.4); pen.lineTo(8.4, 4.6); pen.lineTo(15.6, 4.6); pen.lineTo(19.4, 9.4);
      pen.lineTo(12, 19.8); pen.close(); pen.fill(0.2); pen.stroke(2.0);
      pen.begin();
      pen.moveTo(4.6, 9.4); pen.lineTo(19.4, 9.4);
      pen.moveTo(8.4, 4.6); pen.lineTo(12, 9.4); pen.lineTo(15.6, 4.6);
      pen.moveTo(12, 9.4); pen.lineTo(12, 19.8);
      pen.stroke(1.4, 0.58);
    } break;
  }
  pen.restore();
}

const S_SCALE = 20.2 / 610;
const LOOP_SAMPLES = 72;

/** A chevron: winds back, dashes forward stretched thin, then recoils softly before settling. */
function chevron(pen: IconPen, p: number, f: number) {
  const go = windup(f, 0, 0.45);
  const x = -0.9 * p + 2.8 * go - 0.55 * hop(f, 0.45, 0.25);
  const reach = 1.2 * Math.max(0, go);
  pen.begin(); pen.moveTo(9.2 + x - reach, 5.4 + reach * 0.5); pen.lineTo(15.4 + x, 12); pen.lineTo(9.2 + x - reach, 18.6 - reach * 0.5);
  pen.stroke(2.2);
}

/** Sleek magnifying lens: consistent stroke ring joined seamlessly to its handle. */
function lens(pen: IconPen, cx: number, cy: number, r: number, glass: number) {
  pen.begin(); pen.circle(cx, cy, r);
  if (glass > 0) pen.fill(glass);
  pen.stroke(2.15);
  const hx = cx + r * DIAGONAL; const hy = cy + r * DIAGONAL;
  pen.begin(); pen.moveTo(hx, hy); pen.lineTo(hx + 4.4, hy + 4.4); pen.stroke(2.35);
}

/** One of the S's bars from x0 to x1, with optional bevelled ends on StaySound's angle. */
function slab(pen: IconPen, x0: number, x1: number, y: number, h: number, cutLeft: boolean, cutRight: boolean, ratio = CUT) {
  const k = h * ratio;
  pen.begin(); pen.moveTo(x0 + (cutLeft ? k : 0), y); pen.lineTo(x1, y);
  pen.lineTo(x1 - (cutRight ? k : 0), y + h); pen.lineTo(x0, y + h); pen.close();
}

/** Crisp compact vinyl badge with clear negative space at 24px (no muddy rim-groove collisions). */
/** The lit part of a mic grille: the circle left of the chord at x = cx + edge (all of it once edge reaches r). */
function micSweep(pen: IconPen, cx: number, cy: number, r: number, edge: number) {
  if (edge <= -r) return;
  pen.begin();
  if (edge >= r) { pen.circle(cx, cy, r); pen.fill(); return; }
  const half = (Math.acos(edge / r) * 180) / Math.PI;
  pen.arc(cx, cy, r, half, 360 - 2 * half); pen.close(); pen.fill();
}

/** The queue's waiting songs: centre y, bar end, resting opacity. */
const QUEUE_NEXT = [[12.2, 21, 0.6], [18.6, 18, 0.4]];

function miniDisc(pen: IconPen, cx: number, cy: number, r: number, turn: number) {
  pen.begin(); pen.circle(cx, cy, r); pen.fill(0.14); pen.stroke(1.9);
  pen.begin(); pen.circle(cx, cy, 1.25); pen.fill();
  pen.begin(); pen.arc(cx, cy, r * 0.62, 200 + turn, 56); pen.stroke(1.05, 0.65);
}

/** Vinyl disc emerging to the right of x = clipX: draws only the visible arcs so it never bleeds into the sleeve. */
function clippedVinyl(pen: IconPen, cx: number, cy: number, r: number, clipX: number, turn: number, tint: number) {
  const ratio = Math.min(0.98, Math.max(-0.98, (clipX - cx) / r));
  const half = (Math.acos(ratio) * 180) / Math.PI;
  // Subtle disc fill clipped along the vertical chord at clipX.
  pen.begin(); pen.arc(cx, cy, r, -half, 2 * half); pen.close(); pen.fill(0.12 + 0.1 * tint);
  // Crisp outer vinyl rim arc.
  pen.begin(); pen.arc(cx, cy, r, -half, 2 * half); pen.stroke(2.0);
  // Rotating specular groove sheen clamped to the visible right-hand arc.
  const gr = r * 0.62;
  const gRatio = Math.min(0.95, Math.max(-0.95, (clipX - cx) / gr));
  const gHalf = (Math.acos(gRatio) * 180) / Math.PI;
  const raw = (((turn % 360) + 360) % 360) - 180;
  const a0 = Math.max(-gHalf + 10, Math.min(gHalf - 44, -22 + raw * 0.14));
  const sweep = Math.min(44, gHalf - a0 - 6);
  if (sweep > 12) {
    pen.begin(); pen.arc(cx, cy, gr, a0, sweep); pen.stroke(1.3, 0.65);
  }
  // Center spindle label reveals cleanly once the record slides past the sleeve edge.
  if (cx > clipX + 0.4) {
    const lr = 1.25;
    const vis = clamp01((cx - (clipX + 0.4)) / 0.8);
    pen.begin(); pen.circle(cx, cy, lr); pen.fill(0.85 * vis);
  }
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

/** A crisp open chevron sitting on a circle at `angle`, optically tucked 10° into the arc curvature. */
function chevronOnCircle(pen: IconPen, cx: number, cy: number, r: number, angle: number, size: number, strokeWidth: number) {
  const a = (angle * Math.PI) / 180; const c = Math.cos(a); const s = Math.sin(a);
  const ex = cx + r * c; const ey = cy + r * s;
  pen.save(); pen.translate(ex, ey); pen.rotate(angle + 80, 0, 0);
  pen.begin(); pen.moveTo(-size, -size); pen.lineTo(0.2, 0); pen.lineTo(-size, size); pen.stroke(strokeWidth);
  pen.restore();
}

function speaker(pen: IconPen) {
  roundedPoly(pen, [[3.4, 9.2], [7.0, 9.2], [11.2, 5.4], [11.2, 18.6], [7.0, 14.8], [3.4, 14.8]], 1.05, 1);
}

function notehead(pen: IconPen, cx: number, cy: number) {
  pen.save(); pen.translate(cx, cy); pen.rotate(-20, 0, 0); pen.scale(1, 0.76, 0, 0);
  pen.begin(); pen.circle(0, 0, 2.85); pen.fill();
  pen.restore();
}

function heart(pen: IconPen) {
  pen.moveTo(12, 20.0);
  pen.cubicTo(5.6, 15.6, 3.2, 12.2, 3.2, 8.8); pen.cubicTo(3.2, 6.0, 5.3, 4.0, 7.8, 4.0);
  pen.cubicTo(9.6, 4.0, 11.0, 5.0, 12, 6.5); pen.cubicTo(13.0, 5.0, 14.4, 4.0, 16.2, 4.0);
  pen.cubicTo(18.7, 4.0, 20.8, 6.0, 20.8, 8.8); pen.cubicTo(20.8, 12.2, 18.4, 15.6, 12, 20.0); pen.close();
}

function star(pen: IconPen, x: number, y: number, r: number) {
  pen.begin(); pen.moveTo(x, y - r);
  pen.quadTo(x + r * 0.16, y - r * 0.16, x + r, y); pen.quadTo(x + r * 0.16, y + r * 0.16, x, y + r);
  pen.quadTo(x - r * 0.16, y + r * 0.16, x - r, y); pen.quadTo(x - r * 0.16, y - r * 0.16, x, y - r); pen.close();
}

/** The repeat loop (a stadium rounded rect) walked clockwise from its top-left straight: [x, y] and tangent angle at `u` laps. */
function loopPoint(u: number): [[number, number], number] {
  const x0 = 3.8; const y0 = 5.8; const x1 = 20.2; const y1 = 18.2; const r = 4.4;
  const w = x1 - x0 - 2 * r; const h = y1 - y0 - 2 * r; const q = (Math.PI * r) / 2;
  const total = 2 * w + 2 * h + 4 * q;
  let d = (((u % 1) + 1) % 1) * total;
  const parts: Array<[number, number, number, number, number]> = [
    [0, w, x0 + r, y0, 0], [1, q, x1 - r, y0 + r, -90], [0, h, x1, y0 + r, 90],
    [1, q, x1 - r, y1 - r, 0], [0, w, x1 - r, y1, 180], [1, q, x0 + r, y1 - r, 90],
    [0, h, x0, y1 - r, 270], [1, q, x0 + r, y0 + r, 180],
  ];
  for (const [arc, length, ox, oy, angle] of parts) {
    if (d <= length) {
      if (arc === 1) {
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
