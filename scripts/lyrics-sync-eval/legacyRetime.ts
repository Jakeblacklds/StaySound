import type { GeneratedLyricsLine, LocalLyricsLanguage } from '../../web/src/karaoke/karaokeDesktop';

export interface RetimedLyrics {
  lines: GeneratedLyricsLine[];
  match: number;
}

import { normalizeWord, detectLyricsRowsLanguages } from '../../web/src/karaoke/lyricsLanguage';
export { transcriptionLanguageFromText } from '../../web/src/karaoke/lyricsLanguage';

function editDistance(left: string, right: string): number {
  if (!left.length) return right.length;
  if (!right.length) return left.length;
  const row = Array.from({ length: right.length + 1 }, (_, index) => index);
  for (let i = 1; i <= left.length; i += 1) {
    let diagonal = row[0];
    row[0] = i;
    for (let j = 1; j <= right.length; j += 1) {
      const previous = row[j];
      row[j] = Math.min(
        row[j] + 1,
        row[j - 1] + 1,
        diagonal + (left[i - 1] === right[j - 1] ? 0 : 1),
      );
      diagonal = previous;
    }
  }
  return row[right.length];
}

function wordSimilarity(left: string, right: string): number {
  const a = normalizeWord(left);
  const b = normalizeWord(right);
  if (!a || !b) return 0;
  if (a === b) return 1;
  return 1 - editDistance(a, b) / Math.max(a.length, b.length);
}

function alignTokens(canonical: string[], heard: string[]): Array<number | null> {
  const rows = canonical.length + 1;
  const columns = heard.length + 1;
  const scores = new Float64Array(rows * columns);
  const trace = new Uint8Array(rows * columns);
  const at = (row: number, column: number) => row * columns + column;
  for (let row = 1; row < rows; row += 1) scores[at(row, 0)] = -1.1 * row;
  for (let column = 1; column < columns; column += 1) scores[at(0, column)] = -0.8 * column;

  for (let row = 1; row < rows; row += 1) {
    for (let column = 1; column < columns; column += 1) {
      const similarity = wordSimilarity(canonical[row - 1], heard[column - 1]);
      const tokenScore = similarity === 1 ? 3 : similarity >= 0.8 ? 1.7 : similarity >= 0.58 ? 0.35 : -1.55;
      const diagonal = scores[at(row - 1, column - 1)] + tokenScore;
      const skipCanonical = scores[at(row - 1, column)] - 1.1;
      const skipHeard = scores[at(row, column - 1)] - 0.8;
      if (diagonal >= skipCanonical && diagonal >= skipHeard) {
        scores[at(row, column)] = diagonal;
        trace[at(row, column)] = 1;
      } else if (skipCanonical >= skipHeard) {
        scores[at(row, column)] = skipCanonical;
        trace[at(row, column)] = 2;
      } else {
        scores[at(row, column)] = skipHeard;
        trace[at(row, column)] = 3;
      }
    }
  }

  const matches: Array<number | null> = Array(canonical.length).fill(null);
  let row = canonical.length;
  let column = heard.length;
  while (row > 0 || column > 0) {
    const direction = trace[at(row, column)];
    if (row > 0 && column > 0 && direction === 1) {
      if (wordSimilarity(canonical[row - 1], heard[column - 1]) >= 0.58) {
        matches[row - 1] = column - 1;
      }
      row -= 1;
      column -= 1;
    } else if (row > 0 && (direction === 2 || column === 0)) {
      row -= 1;
    } else {
      column -= 1;
    }
  }
  return matches;
}

export function buildEditedLyricsLines(lines: GeneratedLyricsLine[], text: string): RetimedLyrics {
  const editedRows = text
    .split(/\r?\n/)
    .map(row => row.trim())
    .filter(Boolean);
  if (!editedRows.length || !lines.length) return { lines: [], match: 0 };

  const heardWords = lines.flatMap(line => line.words);
  const heardWordLines = lines.flatMap((line, lineIndex) => line.words.map(() => lineIndex));
  const canonical = editedRows.flatMap((row, lineIndex) => row.split(/\s+/).filter(Boolean).map(word => ({ word, lineIndex })));
  if (!heardWords.length || !canonical.length) return { lines: [], match: 0 };
  const matches = alignTokens(canonical.map(token => token.word), heardWords.map(word => word.text));
  const similarities = matches.map((heardIndex, index) => (
    heardIndex == null ? 0 : wordSimilarity(canonical[index].word, heardWords[heardIndex].text)
  ));
  const match = similarities.reduce((sum, value) => sum + value, 0) / canonical.length;

  const timedWords = canonical.map((token, index) => {
    const heardIndex = matches[index];
    if (heardIndex != null) {
      const heard = heardWords[heardIndex];
      return { ...heard, text: token.word, syllables: [] };
    }
    let previous = index - 1;
    while (previous >= 0 && matches[previous] == null) previous -= 1;
    let following = index + 1;
    while (following < matches.length && matches[following] == null) following += 1;
    const previousIsSameLine = previous >= 0 && canonical[previous].lineIndex === token.lineIndex;
    const followingIsSameLine = following < canonical.length
      && canonical[following].lineIndex === token.lineIndex;
    let previousEnd = previous >= 0 && matches[previous] != null
      ? heardWords[matches[previous]!].endMs
      : Math.max(0, (following < matches.length && matches[following] != null
        ? heardWords[matches[following]!].startMs
        : lines[0].startMs) - (following - index) * 260);
    let followingStart = following < matches.length && matches[following] != null
      ? heardWords[matches[following]!].startMs
      : previousEnd + (following - previous) * 260;
    let interpolationStart = previous;
    let interpolationEnd = following;

    // If the missing words are at the beginning/end of a provider phrase,
    // constrain them to the Whisper phrase containing the nearest match.
    // Otherwise a mismatch such as "Y entonces" vs "Si es" can absorb the
    // whole instrumental gap before the line and MFA will align into silence.
    if (!previousIsSameLine && followingIsSameLine && matches[following] != null) {
      const canonicalLineStart = canonical.findIndex(entry => entry.lineIndex === token.lineIndex);
      const heardLine = lines[heardWordLines[matches[following]!]];
      const missingCount = following - canonicalLineStart;
      previousEnd = Math.min(
        heardLine.startMs,
        followingStart - Math.max(100, missingCount * 100),
      );
      interpolationStart = canonicalLineStart - 1;
    } else if (previousIsSameLine && !followingIsSameLine && matches[previous] != null) {
      let canonicalLineEnd = index;
      while (canonicalLineEnd < canonical.length && canonical[canonicalLineEnd].lineIndex === token.lineIndex) {
        canonicalLineEnd += 1;
      }
      const heardLine = lines[heardWordLines[matches[previous]!]];
      const missingCount = canonicalLineEnd - previous - 1;
      followingStart = Math.max(
        heardLine.endMs,
        previousEnd + Math.max(100, missingCount * 100),
      );
      interpolationEnd = canonicalLineEnd;
    }
    const position = index - interpolationStart;
    const slots = interpolationEnd - interpolationStart;
    const startMs = Math.round(previousEnd + (followingStart - previousEnd) * (position - 1) / slots);
    const endMs = Math.round(previousEnd + (followingStart - previousEnd) * position / slots);
    return {
      text: token.word,
      startMs: Math.max(0, startMs),
      endMs: Math.max(60, startMs + 60, endMs),
      confidence: 0,
      syllables: [],
    };
  });

  for (let index = 0; index < timedWords.length - 1; index += 1) {
    const current = timedWords[index];
    const next = timedWords[index + 1];
    if (current.endMs <= next.startMs) continue;
    const boundary = Math.round((current.endMs + next.startMs) / 2);
    current.endMs = Math.max(current.startMs + 40, boundary);
    next.startMs = Math.max(0, Math.min(next.endMs - 40, boundary));
  }

  const rowLanguages = detectLyricsRowsLanguages(editedRows);
  const rebuilt = editedRows.map((row, lineIndex) => {
    const words = timedWords.filter((_, wordIndex) => canonical[wordIndex].lineIndex === lineIndex);
    return {
      text: row,
      startMs: words[0].startMs,
      endMs: words.at(-1)?.endMs ?? words[0].endMs,
      language: rowLanguages[lineIndex],
      words,
    };
  });
  return { lines: rebuilt, match };
}

export function applyProviderPhraseWindows(
  lines: GeneratedLyricsLine[],
  phrases: Array<{ startMs?: number; endMs?: number }>,
): GeneratedLyricsLine[] {
  return lines.map((line, lineIndex) => {
    const phrase = phrases[lineIndex];
    const startMs = phrase?.startMs ?? 0;
    const endMs = phrase?.endMs ?? 0;
    if (startMs <= 0 || endMs <= startMs || !line.words.length) return line;
    // LRC timestamps are human-authored line cues and can trail the actual
    // vocal onset. Treat them as guard rails; a confident Whisper word may
    // correct the edge without being clipped to the provider timestamp.
    const acousticStart = Math.max(0, startMs - 1_800);
    const acousticEnd = endMs + 900;
    const weights = line.words.map(word => Math.max(1, normalizeWord(word.text).length));
    const total = weights.reduce((sum, weight) => sum + weight, 0);
    const hasConfidentLineTiming = line.words.some(word => (
      word.confidence > 0.15
      && word.endMs > acousticStart
      && word.startMs < acousticEnd
    ));
    let cursor = startMs;
    const words = line.words.map((word, wordIndex) => {
      const fallbackStart = cursor;
      const fallbackEnd = wordIndex === line.words.length - 1
        ? endMs
        : Math.round(cursor + (endMs - startMs) * weights[wordIndex] / total);
      const overlapsWindow = word.endMs > acousticStart && word.startMs < acousticEnd;
      const anchoredStart = Math.max(acousticStart, word.startMs);
      const anchoredEnd = Math.min(acousticEnd, word.endMs);
      const keepWhisperTiming = (word.confidence > 0.15 || hasConfidentLineTiming)
        && overlapsWindow
        && anchoredEnd - anchoredStart >= 40;
      const timed = {
        ...word,
        startMs: keepWhisperTiming ? anchoredStart : fallbackStart,
        endMs: keepWhisperTiming ? anchoredEnd : Math.max(fallbackStart + 40, fallbackEnd),
        syllables: [],
      };
      cursor = fallbackEnd;
      return timed;
    });
    // Words Whisper never heard at the head of a phrase were squeezed against
    // the first heard word by the text matcher. Only the provider cue knows
    // where they begin; without it the aligners never see their audio.
    const firstHeard = words.findIndex(word => word.confidence > 0);
    if (firstHeard > 0 && words[0].startMs - startMs > 300) {
      const headWeight = weights.slice(0, firstHeard).reduce((sum, weight) => sum + weight, 0);
      const span = Math.min(words[firstHeard].startMs - startMs, firstHeard * 600);
      let headCursor = startMs;
      for (let wordIndex = 0; wordIndex < firstHeard; wordIndex += 1) {
        const wordEnd = Math.round(headCursor + span * weights[wordIndex] / headWeight);
        words[wordIndex].startMs = headCursor;
        words[wordIndex].endMs = Math.max(headCursor + 40, wordEnd);
        headCursor = words[wordIndex].endMs;
      }
    }
    // Overlapping multilingual chunks can offer the right words in a slightly
    // different order. If the global token match creates a temporal inversion,
    // keep the canonical word order and redistribute only this phrase; MFA will
    // recover the acoustic boundaries from its exact transcript afterward.
    if (words.some((word, index) => index > 0 && word.startMs < words[index - 1].startMs)) {
      const phraseStart = Math.min(...words.map(word => word.startMs));
      const phraseEnd = Math.max(...words.map(word => word.endMs));
      const phraseDuration = Math.max(words.length * 40, phraseEnd - phraseStart);
      let phraseCursor = phraseStart;
      words.forEach((word, wordIndex) => {
        const wordEnd = wordIndex === words.length - 1
          ? phraseStart + phraseDuration
          : Math.round(phraseCursor + phraseDuration * weights[wordIndex] / total);
        word.startMs = phraseCursor;
        word.endMs = Math.max(phraseCursor + 40, wordEnd);
        phraseCursor = word.endMs;
      });
    }
    for (let wordIndex = 1; wordIndex < words.length; wordIndex += 1) {
      const previous = words[wordIndex - 1];
      const current = words[wordIndex];
      if (previous.endMs <= current.startMs) continue;
      const safeLow = previous.startMs + 40;
      const safeHigh = current.endMs - 40;
      if (safeLow <= safeHigh) {
        const preferred = Math.round((previous.endMs + current.startMs) / 2);
        const boundary = Math.max(safeLow, Math.min(safeHigh, preferred));
        previous.endMs = boundary;
        current.startMs = boundary;
      }
    }
    return {
      ...line,
      startMs: Math.min(startMs, ...words.map(word => word.startMs)),
      endMs: Math.max(endMs, ...words.map(word => word.endMs)),
      words,
    };
  });
}
