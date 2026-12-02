/**
 * People's lyric translations from Genius, ahead of am-lyrics' Google translation.
 *
 * Google's keyless endpoint splits a newline-joined batch back into one sentence
 * per line, so a line that finishes the previous one is translated on its own.
 * Rust (src-tauri/src/genius.rs) finds the song's community translation on Genius
 * and lines it up with ours; here those lines are written onto the lyrics before
 * am-lyrics translates, and am-lyrics already skips any line that carries a
 * translation, so Google only fills what Genius had no line for.
 */
import { invoke } from '@tauri-apps/api/core';
import { isTauriDesktop } from './tauriMusicLibrary';

interface AmLyricsLine {
  text: { text: string }[];
  translation?: string;
}

/** The slice of am-lyrics this file touches. */
export type TranslatableLyricsElement = HTMLElement & {
  lyrics?: AmLyricsLine[];
  showTranslation?: boolean;
  isLoading?: boolean;
  translationLanguage?: string;
  applyTranslation?: () => Promise<void>;
};

interface GeniusTranslation {
  lines: (string | null)[];
  language: string;
}

/** The same target am-lyrics translates into: the page's language, else the system's. */
function targetLanguage(element: TranslatableLyricsElement): string {
  const language = element.translationLanguage || document.documentElement.lang || navigator.language || 'en';
  return language.split('-')[0].toLowerCase();
}

/**
 * Wraps the element's translation step so Genius lines land first. Returns the
 * undo. A no-op outside the desktop app, where Genius can't be reached (CORS).
 */
export function installGeniusTranslations(
  element: TranslatableLyricsElement,
  song: { title: string; artist: string },
): () => void {
  const original = element.applyTranslation;
  if (!isTauriDesktop() || typeof original !== 'function' || !song.title || !song.artist) return () => {};
  const machineTranslate = original.bind(element);

  element.applyTranslation = async () => {
    const lyrics = element.lyrics;
    if (element.showTranslation && lyrics?.some(line => !line.translation)) {
      const texts = lyrics.map(line => (line.translation ? '' : line.text.map(part => part.text).join('')));
      const target = targetLanguage(element);
      element.isLoading = true;
      try {
        const found = await invoke<GeniusTranslation | null>('genius_translation', {
          title: song.title,
          artist: song.artist,
          lines: texts,
          target,
          fallback: target === 'en' ? 'es' : 'en',
        });
        // The lyrics may have been swapped while Genius answered; only fill the ones asked about.
        if (found && element.lyrics === lyrics) {
          element.lyrics = lyrics.map((line, index) =>
            found.lines[index] && !line.translation ? { ...line, translation: found.lines[index]! } : line,
          );
        }
      } catch {
        // Genius unreachable: machine translation covers every line, as before.
      } finally {
        element.isLoading = false;
      }
    }
    return machineTranslate();
  };

  return () => {
    element.applyTranslation = original;
  };
}
