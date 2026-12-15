import type { GeneratedLyrics, GeneratedLyricsLine, GeneratedLyricsWord } from './karaokeDesktop';
import { detectLyricsRowsLanguages, transcriptionLanguageFromText } from './lyricsLanguage';
import { hyphenate, markParenthesisedAsBacking, type WordRef } from './lyricsTimingEdit';

/** Zeroes are input placeholders only. The desktop never persists an untimed draft. */
export function musicDraft(text: string, language: string, source = 'Texto manual'): GeneratedLyrics {
  const rows = text.split(/\r?\n/).map(row => row.trim()).filter(Boolean);
  const detected = language === 'auto' ? transcriptionLanguageFromText(rows) : language;
  const languages = detectLyricsRowsLanguages(rows);
  const lines = rows.map((row, index) => {
    const lang = detected === 'es' || detected === 'en' ? detected : languages[index];
    const tokens: string[] = [];
    let prefix = '';
    for (const part of row.split(/\s+/)) {
      // Keep isolated punctuation visible without assigning a CTC word to it.
      if (/[\p{L}\p{N}]/u.test(part)) {
        tokens.push(prefix + part);
        prefix = '';
      } else if (!tokens.length || /^(?:\(|\[)/u.test(part)) {
        prefix += part;
      } else {
        tokens[tokens.length - 1] += part;
      }
    }
    if (tokens.length && prefix) tokens[tokens.length - 1] += prefix;
    return {
      text: row, language: lang, startMs: 0, endMs: 0,
      words: tokens.map(token => {
        // Spelling proposals only. The aligner must find acoustic support for every cut.
        const pieces = lang ? hyphenate(token, lang) : [];
        const syllables = pieces.length > 1
          ? pieces.map(text => ({ text, startMs: 0, endMs: 0, phones: [] })) : [];
        return { text: token, startMs: 0, endMs: 0, confidence: 0, syllables };
      }),
    };
  }).filter(line => line.words.length);
  return { language, textSource: source, model: 'known-text', lines: markParenthesisedAsBacking(lines) };
}

export function reviewReason(word: GeneratedLyricsWord): string {
  switch (word.timingReview) {
    case 'disagreement': return `Los modelos difieren en ${word.timingDeltaMs} ms`;
    case 'repeat': return `Frase repetida · Diferencia de ${word.timingDeltaMs} ms`;
    case 'duration': return 'Duración poco habitual';
    case 'backing': return 'Verifica la entrada del coro';
    default: return '';
  }
}

export function confirmTiming(lines: GeneratedLyricsLine[], ref: WordRef): GeneratedLyricsLine[] {
  const line = lines[ref.line];
  if (!line?.words[ref.word]?.timingReview) return lines;
  const words = line.words.slice();
  words[ref.word] = { ...words[ref.word], timingReview: undefined };
  const updated = lines.slice();
  updated[ref.line] = { ...line, words };
  return updated;
}
