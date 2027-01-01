/**
 * Turns a downloaded word-synced letter (lrc.red, LRCLIB, …) into the shape
 * the local timing editor works on, so a letter someone else timed — often
 * by an alignment model — can be corrected by hand and saved as the track's
 * local letter. This is the inverse of `generatedLyricsCandidate`.
 *
 * Pure on purpose: no Tauri, no DOM, so it runs under `node --test`.
 */

import type { CanonicalLyricsDraft, EngineLine, EngineSyllable, LyricsCandidate } from '../library/lyricsSources';
import type {
  GeneratedLyrics,
  GeneratedLyricsLine,
  GeneratedLyricsSyllable,
  GeneratedLyricsWord,
} from './karaokeDesktop';

/** Engine syllables put a word together: `part` or no whitespace means the next piece continues it. */
function groupWords(syllables: EngineSyllable[] | undefined, background: boolean): GeneratedLyricsWord[] {
  const words: GeneratedLyricsWord[] = [];
  let pieces: GeneratedLyricsSyllable[] = [];

  const flush = () => {
    if (!pieces.length) return;
    const text = pieces.map(piece => piece.text).join('');
    const startMs = pieces[0].startMs;
    const endMs = Math.max(startMs + 30, pieces.at(-1)!.endMs);
    const word: GeneratedLyricsWord = { text, startMs, endMs, confidence: 1 };
    if (pieces.length > 1) {
      // Kept exactly as the source split it; see `generatedWordDisplayParts`.
      word.syllables = pieces;
      word.syllabic = true;
    }
    if (background) word.background = true;
    words.push(word);
    pieces = [];
  };

  const list = (syllables ?? []).filter(syllable => typeof syllable.timestamp === 'number');
  list.forEach((syllable, index) => {
    const raw = syllable.text ?? '';
    const text = raw.trim();
    const startMs = Math.max(0, Math.round(syllable.timestamp!));
    const endMs = Math.max(startMs + 30, Math.round(syllable.endtime ?? list[index + 1]?.timestamp ?? startMs + 300));
    // A leading space is a word boundary before this piece.
    if (/^\s/.test(raw)) flush();
    if (text) pieces.push({ text, startMs, endMs, phones: [] });
    const next = list[index + 1];
    const continues = !!syllable.part && !/\s$/.test(raw) && !!next && !/^\s/.test(next.text ?? '');
    if (!continues) flush();
  });
  flush();

  // Sources do not always clamp; the editor expects syllables inside their word.
  for (const word of words) {
    if (!word.syllables) continue;
    const clamped = word.syllables.map(piece => ({
      ...piece,
      startMs: Math.max(word.startMs, piece.startMs),
      endMs: Math.min(word.endMs, piece.endMs),
    }));
    if (clamped.every(piece => piece.endMs > piece.startMs)) {
      word.syllables = clamped;
    } else {
      // Overlapping or inverted pieces: keep the word, fill it as one.
      delete word.syllables;
      delete word.syllabic;
    }
  }
  return words;
}

function wrapBacking(text: string): string {
  return /^\(.*\)$/.test(text) ? text : `(${text})`;
}

function lineFrom(line: EngineLine): GeneratedLyricsLine | null {
  const lead = groupWords(line.text, false);
  // A line that is only a backing vocal reads as its own lead.
  const backing = groupWords(line.backgroundText, lead.length > 0);
  const words = [...lead, ...backing];
  if (!words.length) return null;

  const leadText = (lead.length ? lead : words).map(word => word.text).join(' ');
  const backingText = lead.length && backing.length ? backing.map(word => word.text).join(' ') : '';
  const first = Math.min(...words.map(word => word.startMs));
  const last = Math.max(...words.map(word => word.endMs));
  const startMs = typeof line.timestamp === 'number' ? Math.min(Math.round(line.timestamp), first) : first;
  const endMs = typeof line.endtime === 'number' ? Math.max(Math.round(line.endtime), last) : last;

  return {
    text: backingText ? `${leadText} ${wrapBacking(backingText)}` : leadText,
    startMs,
    endMs,
    language: null,
    words,
  };
}

const SPANISH_HINTS = /[ñ¿¡áéíóú]|\b(que|de|la|el|y|en|los|las|por|con|para|una?|mi|tu|te|me|no|yo|es|lo)\b/gi;
const ENGLISH_HINTS = /\b(the|and|you|i'm|my|me|to|of|in|it|is|that|your|we|love|don't|can't|oh)\b/gi;

/** Two-letter code for LRCLIB's `language`; good enough for the two languages the app aligns. */
export function guessLyricsLanguage(lines: GeneratedLyricsLine[]): string {
  const text = lines.map(line => line.text).join(' ');
  const spanish = text.match(SPANISH_HINTS)?.length ?? 0;
  const english = text.match(ENGLISH_HINTS)?.length ?? 0;
  return spanish >= english ? 'es' : 'en';
}

export function candidateIsEditable(candidate: { syncKind: string; lines: EngineLine[] }): boolean {
  return candidate.syncKind === 'word' && candidate.lines.some(line => line.isWordSynced && line.text?.length);
}

/** Null when the candidate has no word timings to edit. */
export function candidateToGeneratedLyrics(
  candidate: { source: string; syncKind: string; lines: EngineLine[] },
): GeneratedLyrics | null {
  if (!candidateIsEditable(candidate)) return null;
  const lines = candidate.lines
    .map(lineFrom)
    .filter((line): line is GeneratedLyricsLine => !!line)
    .sort((left, right) => left.startMs - right.startMs);
  if (!lines.length) return null;
  return {
    language: guessLyricsLanguage(lines),
    model: 'manual',
    alignment: 'imported',
    textSource: candidate.source,
    textMatch: null,
    lines,
  };
}

/** TTML marks a duet line as having backing vocals, while its text still holds the lead. */
export function isBackingOnly(line: EngineLine): boolean {
  return !!line.background && !line.backgroundText?.some(part => part.text?.trim());
}

function lineText(line: EngineLine): string {
  return (line.text ?? []).map(part => part.text ?? '').join('').trim();
}

function removeRepeatedParentheticalEcho(value: string): string {
  const match = value.match(/^(.*?)\s+\(([^()]*)\)\s*$/);
  if (!match) return value;
  const normalize = (text: string) => text
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9ñ]+/g, ' ')
    .trim();
  const main = normalize(match[1]);
  const echo = normalize(match[2]);
  return echo && main.endsWith(echo) ? match[1].trim() : value;
}

function splitDisplayPhrase(value: string): string[] {
  const words = value.split(/\s+/).filter(Boolean);
  if (words.length <= 8 && value.length <= 52) return [value];
  const minimum = Math.max(2, Math.min(4, words.length - 3));
  const maximum = Math.max(minimum, Math.min(words.length - 3, 8));
  const target = Math.min(7, Math.ceil(words.length / 2));
  const preferred: number[] = [];
  for (let index = minimum; index <= maximum; index += 1) {
    const previous = words[index - 1];
    const next = words[index]?.toLowerCase().replace(/[^a-záéíóúüñ]/g, '');
    if (/[,:;.!?…]$/.test(previous) || ['pero', 'porque', 'aunque', 'cuando', 'mientras'].includes(next)) {
      preferred.push(index);
    }
  }
  const splitAt = (preferred.length ? preferred : Array.from(
    { length: maximum - minimum + 1 },
    (_, index) => minimum + index,
  )).reduce((best, index) => (
    Math.abs(index - target) < Math.abs(best - target) ? index : best
  ));
  return [words.slice(0, splitAt).join(' '), ...splitDisplayPhrase(words.slice(splitAt).join(' '))];
}

export function canonicalPhrases(candidate: LyricsCandidate): CanonicalLyricsDraft['phrases'] {
  return candidate.lines
    .filter(line => !isBackingOnly(line))
    .flatMap(line => {
      const text = lineText(line)
        .replace(/^\s*[[(](?:verse|verso|chorus|coro|bridge|puente|intro|outro|estribillo)[^\])]*[\])]\s*$/i, '')
        .trim();
      if (!text || /^\s*\([^()]+\)\s*$/.test(text)) return [];
      const pieces = splitDisplayPhrase(removeRepeatedParentheticalEcho(text));
      const startMs = line.timestamp ?? 0;
      const endMs = line.endtime ?? 0;
      if (startMs <= 0 || endMs <= startMs) return pieces.map(piece => ({ text: piece }));
      const weights = pieces.map(piece => Math.max(1, piece.replace(/\s+/g, '').length));
      const total = weights.reduce((sum, weight) => sum + weight, 0);
      let cursor = startMs;
      return pieces.map((piece, index) => {
        const pieceEnd = index === pieces.length - 1
          ? endMs
          : Math.round(cursor + (endMs - startMs) * weights[index] / total);
        const phrase = { text: piece, startMs: cursor, endMs: pieceEnd };
        cursor = pieceEnd;
        return phrase;
      });
    });
}

/** Offer recovery only when the same source reproduces the old draft verbatim. */
export function missingLeadLines(draft: GeneratedLyrics, candidates: LyricsCandidate[]) {
  if (draft.alignment !== 'music-ctc-sylla-v1' || !draft.textSource) return null;
  const source = candidates.find(c => c.source === draft.textSource);
  if (!source?.lines.some(line => line.background && !isBackingOnly(line))) return null;
  const previous = canonicalPhrases({ ...source, lines: source.lines.filter(line => !line.background) });
  if (previous.length !== draft.lines.length ||
      previous.some((row, i) => row.text !== draft.lines[i].text)) return null;
  const full = canonicalPhrases(source);
  if (full.length <= previous.length) return null;
  return { count: full.length - previous.length, text: full.map(row => row.text).join('\n') };
}
