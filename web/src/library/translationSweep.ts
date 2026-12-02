/**
 * The translation under a sung line, swept by the voice — the web twin of
 * Android's TranslationSweep.kt (same constants, same curve).
 *
 * am-lyrics renders a translation as plain text with no timing of its own, so
 * the share of the original line sung so far (letters weighted, syllable by
 * syllable) becomes the share of the translation lit. It speeds up and slows
 * down with the singer, holds still on a breath, trails the voice slightly like
 * an echo, and its head burns white-hot while the voice moves and cools when it
 * holds a note.
 *
 * Paint is a text-clipped gradient driven by CSS variables. The container is
 * inline so the gradient runs through its wrapped rows in reading order
 * (`box-decoration-break: slice`) rather than lighting every row at once.
 */

export const ECHO_LAG_MS = 90;
const SPEED_WINDOW_MS = 120;
/** How long a sung translation takes to settle back to its resting tone. */
const SETTLE_MS = 700;
/** Share of the lyric colour a translation rests at, burns at while sung, and waits at unsung. */
const REST = 0.5;
const SUNG = 0.92;
const UNSUNG = 0.34;

export interface VoicePart {
  startMs: number;
  endMs: number;
  /** Letters and digits in the part; at least 1. */
  weight: number;
}

export interface VoiceLine {
  startMs: number;
  endMs: number;
  parts: VoicePart[];
}

const smoothStep = (value: number) => {
  const t = Math.min(1, Math.max(0, value));
  return t * t * (3 - 2 * t);
};

export function letterWeight(text: string): number {
  return Math.max(1, (text.match(/[\p{L}\p{N}]/gu) ?? []).length);
}

export function voiceProgress(line: VoiceLine, timeMs: number): number {
  const timed = line.parts.filter(part => part.endMs > part.startMs);
  if (timed.length === 0) {
    const duration = Math.max(1, line.endMs - line.startMs);
    return Math.min(1, Math.max(0, (timeMs - line.startMs) / duration));
  }
  let total = 0;
  let sung = 0;
  for (const part of line.parts) {
    total += part.weight;
    const duration = Math.max(1, part.endMs - part.startMs);
    sung += part.weight * Math.min(1, Math.max(0, (timeMs - part.startMs) / duration));
  }
  return Math.min(1, Math.max(0, sung / total));
}

/** 0 before the line, 1 once sung; the voice's progress [ECHO_LAG_MS] ago. */
export function sweepProgress(line: VoiceLine, timeMs: number): number {
  return voiceProgress(line, timeMs - ECHO_LAG_MS);
}

/** 0..1 heat of the head: the voice's pace against the line's average, faded at both ends. */
export function sweepGlow(line: VoiceLine, timeMs: number): number {
  const now = sweepProgress(line, timeMs);
  if (now <= 0 || now >= 1) return 0;
  const before = sweepProgress(line, timeMs - SPEED_WINDOW_MS);
  const duration = Math.max(1, line.endMs - line.startMs);
  const speed = ((now - before) / SPEED_WINDOW_MS) * duration;
  const moving = smoothStep(speed / 1.1);
  const edges = smoothStep(now / 0.06) * (1 - smoothStep((now - 0.9) / 0.1));
  return moving * edges;
}

/** Lit share of the lyric colour at [timeMs]: burning while sung, back to rest once settled. */
export function sweepLitShare(line: VoiceLine, timeMs: number): number {
  const settle = smoothStep((timeMs - line.endMs - ECHO_LAG_MS) / SETTLE_MS);
  return SUNG + (REST - SUNG) * settle;
}

export function sweepIsOver(line: VoiceLine, timeMs: number): boolean {
  return timeMs > line.endMs + ECHO_LAG_MS + SETTLE_MS;
}

const SWEEP_CLASS = 'ss-tr-sweep';

/**
 * Shadow-root CSS for the sweep. am-lyrics' own sheet is adopted and wins ties,
 * hence the `!important` on what it also sets; the gradient itself only moves
 * through custom properties, so nothing here freezes an animation.
 */
export const TRANSLATION_SWEEP_CSS = `
  .lyrics-line-container > .lyrics-translation-container {
    /* Inline so one gradient runs through every wrapped row in reading order. */
    display: inline !important;
    line-height: 1.5;
    --ss-tr-ink: var(--am-lyrics-highlight-color, var(--lyplus-text-primary, #e6dfd2));
  }
  .lyrics-line-container > .lyrics-translation-container.${SWEEP_CLASS} {
    opacity: 1 !important;
    transition: none !important;
    color: transparent !important;
    --ss-tr-feather: 1.6em;
    --ss-tr-head: calc(var(--ss-tr-p, 0) * (100% + var(--ss-tr-feather)) - var(--ss-tr-feather));
    background-image:
      /* White-hot band riding just inside the head, longer tail behind it. */
      linear-gradient(90deg,
        transparent calc(var(--ss-tr-head) - 1.25em),
        color-mix(in srgb, white calc(var(--ss-tr-g, 0) * 78%), transparent) calc(var(--ss-tr-head) + 0.45em),
        transparent calc(var(--ss-tr-head) + 1.05em)),
      /* The fill: lit behind the head, unsung ahead, a soft smoothstep-like edge between. */
      linear-gradient(90deg,
        color-mix(in srgb, var(--ss-tr-ink) calc(var(--ss-tr-lit, 0.92) * 100%), transparent) var(--ss-tr-head),
        color-mix(in srgb, var(--ss-tr-ink) calc((var(--ss-tr-lit, 0.92) * 0.84 + ${UNSUNG} * 0.16) * 100%), transparent) calc(var(--ss-tr-head) + 0.4em),
        color-mix(in srgb, var(--ss-tr-ink) calc((var(--ss-tr-lit, 0.92) * 0.16 + ${UNSUNG} * 0.84) * 100%), transparent) calc(var(--ss-tr-head) + 1.2em),
        color-mix(in srgb, var(--ss-tr-ink) ${UNSUNG * 100}%, transparent) calc(var(--ss-tr-head) + var(--ss-tr-feather))) !important;
    background-repeat: no-repeat !important;
    background-size: 100% 100% !important;
    -webkit-background-clip: text !important;
    background-clip: text !important;
    -webkit-box-decoration-break: slice;
    box-decoration-break: slice;
  }
  @media (prefers-reduced-motion: reduce) {
    .lyrics-line-container > .lyrics-translation-container.${SWEEP_CLASS} { --ss-tr-g: 0 !important; }
  }
`;

function readVoiceLine(line: HTMLElement): VoiceLine | null {
  const startMs = Number.parseFloat(line.dataset.startTime ?? '');
  const endMs = Number.parseFloat(line.dataset.endTime ?? '');
  if (!Number.isFinite(startMs) || !Number.isFinite(endMs)) return null;
  const parts: VoicePart[] = [];
  for (const node of line.querySelectorAll<HTMLElement>('.main-vocal-container .lyrics-syllable')) {
    const start = Number.parseFloat(node.dataset.startTime ?? '');
    const end = Number.parseFloat(node.dataset.endTime ?? '');
    if (!Number.isFinite(start) || !Number.isFinite(end)) continue;
    parts.push({ startMs: start, endMs: end, weight: letterWeight(node.textContent ?? '') });
  }
  return { startMs, endMs, parts };
}

/**
 * Drives the sweep on every translated line being sung (or settling) each
 * frame, from the element's own clock. Returns the teardown.
 */
export function installTranslationSweep(element: HTMLElement & { currentTime?: number }): () => void {
  const root = element.shadowRoot;
  if (!root) return () => undefined;
  // Lit reuses line nodes when the lyrics change, so the timing is part of the key.
  const voices = new WeakMap<HTMLElement, { key: string; voice: VoiceLine | null }>();
  const swept = new Set<HTMLElement>();
  let rafId = 0;

  const release = (container: HTMLElement) => {
    container.classList.remove(SWEEP_CLASS);
    for (const name of ['--ss-tr-p', '--ss-tr-g', '--ss-tr-lit']) container.style.removeProperty(name);
    swept.delete(container);
  };

  const frame = () => {
    rafId = window.requestAnimationFrame(frame);
    const timeMs = Number(element.currentTime ?? 0);
    const containers = new Set(swept);
    for (const container of root.querySelectorAll<HTMLElement>(
      '.lyrics-line.active > .lyrics-line-container > .lyrics-translation-container',
    )) {
      containers.add(container);
    }
    for (const container of containers) {
      const line = container.closest<HTMLElement>('.lyrics-line');
      if (!line || !container.isConnected) {
        release(container);
        continue;
      }
      const key = `${line.dataset.startTime}|${line.dataset.endTime}|${line.textContent?.length ?? 0}`;
      let cached = voices.get(line);
      if (!cached || cached.key !== key) {
        cached = { key, voice: readVoiceLine(line) };
        voices.set(line, cached);
      }
      const voice = cached.voice;
      // A seek backwards puts the line back before its start: rest until it is sung again.
      if (!voice || sweepIsOver(voice, timeMs) || timeMs < voice.startMs) {
        release(container);
        continue;
      }
      container.classList.add(SWEEP_CLASS);
      container.style.setProperty('--ss-tr-p', sweepProgress(voice, timeMs).toFixed(4));
      container.style.setProperty('--ss-tr-g', sweepGlow(voice, timeMs).toFixed(3));
      container.style.setProperty('--ss-tr-lit', sweepLitShare(voice, timeMs).toFixed(3));
      swept.add(container);
    }
  };
  rafId = window.requestAnimationFrame(frame);

  return () => {
    window.cancelAnimationFrame(rafId);
    for (const container of [...swept]) release(container);
  };
}
