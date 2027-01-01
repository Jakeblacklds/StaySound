// node retime.mjs language <phrases.json>
// node retime.mjs retime|plain <draft.json> <phrases.json> <out.json>
import './browser-shim';
import { readFileSync, writeFileSync } from 'node:fs';
import {
  applyProviderPhraseWindows,
  buildEditedLyricsLines,
  transcriptionLanguageFromText,
} from './legacyRetime';

const [mode, ...paths] = process.argv.slice(2);
const read = (path: string) => JSON.parse(readFileSync(path, 'utf8'));

if (mode === 'language') {
  console.log(transcriptionLanguageFromText(read(paths[0]).map((phrase: { text: string }) => phrase.text)));
} else {
  const [draftPath, phrasesPath, outPath] = paths;
  const draft = read(draftPath);
  const phrases = read(phrasesPath);
  const retimed = buildEditedLyricsLines(draft.lines, phrases.map((phrase: { text: string }) => phrase.text).join('\n'));
  const plain = mode === 'plain';
  const lines = plain ? retimed.lines : applyProviderPhraseWindows(retimed.lines, phrases);
  writeFileSync(outPath, JSON.stringify({ ...draft, textSource: plain ? 'JamendoLyrics' : 'LRCLIB', textMatch: retimed.match, lines }));
}
