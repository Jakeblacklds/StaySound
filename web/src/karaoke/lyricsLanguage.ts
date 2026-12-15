import type { LocalLyricsLanguage } from './karaokeDesktop';

export function normalizeWord(value: string): string {
  return value
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLocaleLowerCase()
    .replace(/[^a-z0-9ñ']/g, '');
}

const SPANISH_LANGUAGE_WORDS = new Set([
  'algo', 'alguien', 'anos', 'aqui', 'asi', 'aunque', 'cada', 'como', 'cuando',
  'de', 'del', 'el', 'ella', 'en', 'eres', 'esta', 'este', 'esto', 'habia',
  'hasta', 'la', 'las', 'le', 'lejos', 'lo', 'los', 'mano', 'mas', 'me', 'mi',
  'miedo', 'nadie', 'no', 'nos', 'otra', 'para', 'pero', 'por', 'porque', 'que',
  'quiero', 'si', 'siempre', 'sin', 'te', 'tengo', 'todo', 'tu', 'una', 'vez',
  'volver', 'ya', 'yo',
]);

const ENGLISH_LANGUAGE_WORDS = new Set([
  'a', 'again', 'all', 'and', 'are', 'away', 'be', 'because', 'but', 'can',
  'close', 'day', 'did', 'do', 'eyes', 'feel', 'for', 'found', 'from', 'had',
  'her', 'here', 'hold', 'i', "i'm", 'if', 'in', 'inside', 'is', 'it', 'just',
  'know', 'left', 'love', 'me', 'my', 'no', 'not', 'of', 'on', 'one', 'that',
  'the', 'there', 'this', 'till', 'to', 'trust', 'was', 'when', 'with', 'without',
  'you', 'your',
]);

function detectLyricsLineLanguage(value: string): 'en' | 'es' | null {
  const normalized = value
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLocaleLowerCase();
  const tokens = normalized.match(/[a-zñ']+/g) ?? [];
  if (!tokens.length) return null;
  let spanish = /[áéíóúüñ¿¡]/i.test(value) ? 2 : 0;
  let english = 0;
  for (const token of tokens) {
    if (SPANISH_LANGUAGE_WORDS.has(token)) spanish += 1;
    if (ENGLISH_LANGUAGE_WORDS.has(token)) english += 1;
  }
  if (spanish >= english + 1) return 'es';
  if (english >= spanish + 1) return 'en';
  return null;
}

export function detectLyricsRowsLanguages(rows: string[]): Array<'en' | 'es' | null> {
  const detected = rows.map(detectLyricsLineLanguage);
  return detected.map((language, index) => {
    if (language) return language;
    for (let previous = index - 1; previous >= 0; previous -= 1) {
      if (detected[previous]) return detected[previous];
    }
    for (let following = index + 1; following < detected.length; following += 1) {
      if (detected[following]) return detected[following];
    }
    return null;
  });
}

/**
 * The provider text already tells us what is sung. Whisper's own guess comes
 * from a few seconds of audio, and a wrong guess translates the whole song
 * instead of transcribing it.
 */
export function transcriptionLanguageFromText(rows: string[]): LocalLyricsLanguage {
  // Vocalizations ("I-i-i, i-i-i", "oh, oh") carry no language.
  const detected = rows
    .filter(row => new Set(row.split(/[\s,-]+/).map(normalizeWord).filter(Boolean)).size >= 3)
    .map(detectLyricsLineLanguage);
  const spanish = detected.filter(language => language === 'es').length;
  const english = detected.filter(language => language === 'en').length;
  const known = spanish + english;
  if (!known) return 'auto';
  if (Math.min(spanish, english) >= 2 && Math.min(spanish, english) / known >= 0.1) return 'en-es';
  return spanish > english ? 'es' : 'en';
}
