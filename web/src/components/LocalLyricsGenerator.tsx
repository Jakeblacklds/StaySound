import type { Track } from '@staysound/types/audio';
import { useCallback, useMemo, useRef, useState } from 'react';
import {
  getKaraokeCapabilities,
  getKaraokeTrackPath,
  installDemucsRuntime,
  installLocalLyricsRuntime,
  listenToKaraokeProgress,
  persistLocalGeneratedLyrics,
  prepareKaraokeStems,
  publishLrclibLyricsfile,
  previewLocalLyrics,
  transcribeKaraokeVocals,
  type KaraokeProgress,
  type GeneratedLyrics,
  type GeneratedLyricsLine,
  type LocalLyricsLanguage,
} from '../karaoke/karaokeDesktop';
import { finalizeTimedLyrics } from '../karaoke/lyricsTimingEdit';
import { musicDraft } from '../karaoke/musicAlignment';
import { buildLyricsfile } from '../karaoke/lyricsfile';
import { missingLeadLines } from '../karaoke/candidateLyrics';
import { getLyricsTrackKey, lyricsSourcesStore, useLyricsSources } from '../library/lyricsSources';
import { CloseIcon } from './icons';
import { StaySyncProgress } from './StaySyncProgress';
import { LyricsTimingEditor } from './LyricsTimingEditor';

type GeneratorPhase = 'setup' | 'processing' | 'review' | 'saving' | 'error';
type EditorMode = 'lyrics' | 'timing' | 'json';

interface LocalLyricsGeneratorProps {
  track: Track;
  /** An existing letter to adjust; opens straight into the timing editor. */
  initialLyrics?: GeneratedLyrics | null;
  /**
   * Set when `initialLyrics` was downloaded (lrc.red, LRCLIB…) rather than read
   * from the local file: it is not saved yet, so Save stays on until it is.
   */
  importedFrom?: string | null;
  onClose: () => void;
}

const LANGUAGE_OPTIONS: Array<{
  id: LocalLyricsLanguage;
  label: string;
}> = [
  { id: 'auto', label: 'Automático' },
  { id: 'en-es', label: 'Multiidioma' },
  { id: 'es', label: 'Español' },
  { id: 'en', label: 'Inglés' },
];

function errorMessage(error: unknown): string {
  if (typeof error === 'string' && error.trim()) return error;
  if (error instanceof Error && error.message.trim()) return error.message;
  return 'No pude generar la letra de esta canción.';
}

function formatLyricsJson(lyrics: GeneratedLyrics): string {
  return JSON.stringify(lyrics, null, 2);
}

export function LocalLyricsGenerator({ track, initialLyrics, importedFrom, onClose }: LocalLyricsGeneratorProps) {
  const [phase, setPhase] = useState<GeneratorPhase>(initialLyrics ? 'review' : 'setup');
  const [language, setLanguage] = useState<LocalLyricsLanguage>('auto');
  const [progress, setProgress] = useState(0);
  const [job, setJob] = useState<KaraokeProgress | null>(null);
  const [syncLines, setSyncLines] = useState<string[]>([]);
  const [detail, setDetail] = useState('');
  const [error, setError] = useState('');
  const [draft, setDraft] = useState<GeneratedLyrics | null>(initialLyrics ?? null);
  const [editedText, setEditedText] = useState(() => initialLyrics?.lines.map(line => line.text).join('\n') ?? '');
  const [editedJson, setEditedJson] = useState('');
  const [editorMode, setEditorMode] = useState<EditorMode>(initialLyrics ? 'timing' : 'lyrics');
  const [savedAligned, setSavedAligned] = useState(!!initialLyrics);
  const [jsonDirty, setJsonDirty] = useState(false);
  // The timing editor keeps its own undo history against the letter it was
  // opened with; it reports edits back so the other tabs and Save see them.
  const [timingBase, setTimingBase] = useState<GeneratedLyricsLine[]>(() => initialLyrics?.lines ?? []);
  const [timingDirty, setTimingDirty] = useState(false);
  const [confirmDiscard, setConfirmDiscard] = useState(false);
  const [savingExact, setSavingExact] = useState(false);
  const backdropPressRef = useRef(false);
  const [savedNotice, setSavedNotice] = useState('');
  // Publishing is public: the Lyricsfile is shown before anything is sent.
  const [lrclibPreview, setLrclibPreview] = useState<string | null>(null);
  const [publishing, setPublishing] = useState(false);
  const [importPending, setImportPending] = useState(!!(initialLyrics && importedFrom));
  const [previewPending, setPreviewPending] = useState(false);
  const untimed = !savedAligned;
  const unsaved = previewPending || jsonDirty || timingDirty || importPending || (untimed && !!editedText.trim());
  const nativePath = useMemo(() => getKaraokeTrackPath(track), [track]);
  const sources = useLyricsSources();
  const recovery = useMemo(() => (
    draft && !unsaved && editorMode === 'timing' && sources.trackKey === getLyricsTrackKey(track)
      ? missingLeadLines(draft, sources.candidates) : null
  ), [draft, unsaved, editorMode, sources, track]);
  const sustainedCount = useMemo(() => draft?.lines.reduce(
    (total, line) => total + line.words.reduce(
      (wordTotal, word) => wordTotal + (word.syllables ?? []).filter(syllable => syllable.sustained).length,
      0,
    ),
    0,
  ) ?? 0, [draft]);

  const openMusicDraft = useCallback((text: string, source?: string, detectedLanguage: string = language) => {
    const prepared = musicDraft(text, detectedLanguage, source);
    setDraft(prepared);
    setEditedText(text);
    setSavedAligned(false);
    setEditorMode('lyrics');
    setJsonDirty(false);
    setSavedNotice('');
    setError('');
    setPhase('review');
  }, [language]);

  const startGeneration = useCallback(async () => {
    if (!nativePath || phase === 'processing') return;
    setJob(null);
    setSyncLines([]);
    setPhase('processing');
    setError('');
    setProgress(0.02);
    setDetail('Preparando…');
    setSavedNotice('');
    let unlisten: (() => void) | undefined;
    try {
      setDetail('Buscando la letra…');
      const known = await lyricsSourcesStore.getCanonicalLyrics().catch(() => null);
      if (known) {
        openMusicDraft(known.phrases.map(phrase => phrase.text).join('\n'), known.source);
        return;
      }
      unlisten = await listenToKaraokeProgress(event => {
        const stageBase = event.stage === 'separation'
          ? 0.28
          : event.stage === 'transcription'
            ? 0.58
            : event.stage === 'transcription-runtime'
              ? 0.16
              : 0.02;
        const stageSpan = event.stage === 'separation'
          ? 0.28
          : event.stage === 'transcription'
            ? 0.4
            : 0.14;
        setProgress(Math.min(0.98, stageBase + event.progress * stageSpan));
        setJob(event);
        setDetail(event.detail);
      });

      let capabilities = await getKaraokeCapabilities();
      if (!capabilities.demucsReady) {
        setDetail('Preparando audio…');
        capabilities = await installDemucsRuntime();
      }
      if (!capabilities.transcriptionReady) {
        setDetail('Preparando sincronización…');
        capabilities = await installLocalLyricsRuntime();
      }
      if (!capabilities.demucsReady || !capabilities.transcriptionReady) {
        throw new Error('Los motores locales no quedaron disponibles.');
      }

      setProgress(0.3);
      setDetail('Aislando la voz…');
      await prepareKaraokeStems(nativePath);

      setProgress(0.58);
      setDetail('Transcribiendo…');
      const result = await transcribeKaraokeVocals(nativePath, language, []);
      const text = result.lines.map(line => line.text).join('\n');
      openMusicDraft(text, 'Transcripción', result.language);
    } catch (generationError) {
      setError(errorMessage(generationError));
      setPhase('error');
    } finally {
      unlisten?.();
    }
  }, [language, nativePath, phase, openMusicDraft]);

  const saveDraft = useCallback(async (realign = false, recoveredText?: string) => {
    if (!draft || !nativePath || savingExact) return;
    // A letter that is already aligned is saved exactly as edited; only new
    // text goes back through the aligners.
    const saveExact = savedAligned && !realign;
    let edited: GeneratedLyrics;
    try {
      if (editorMode === 'json') {
        edited = JSON.parse(editedJson) as GeneratedLyrics;
        if (!Array.isArray(edited.lines)) throw new Error('El JSON no contiene lines.');
      } else if (saveExact) {
        edited = finalizeTimedLyrics(draft, draft.lines);
      } else {
        edited = musicDraft(recoveredText ?? editedText, draft.language, draft.textSource ?? undefined);
        if (!edited.lines.length) throw new Error('Escribe al menos una palabra para sincronizar.');
      }
    } catch (parseError) {
      setError(errorMessage(parseError));
      return;
    }

    if (saveExact) {
      // Quick enough to keep the editor mounted, with its selection and undo.
      const editorLines = editorMode === 'timing' ? draft.lines : null;
      setSavingExact(true);
      try {
        const saved = await persistLocalGeneratedLyrics(nativePath, edited);
        lyricsSourcesStore.saveGenerated(track, saved);
        if (editorLines) {
          setTimingBase(editorLines);
        } else {
          setDraft(saved);
          setTimingBase(saved.lines);
        }
        setEditedText(saved.lines.map(line => line.text).join('\n'));
        setEditedJson(formatLyricsJson(saved));
        setJsonDirty(false);
        setTimingDirty(false);
        setPreviewPending(false);
        setImportPending(false);
        setConfirmDiscard(false);
        setSavedNotice(importPending ? 'Guardada como letra local.' : 'Guardado.');
        setError('');
      } catch (saveError) {
        setError(errorMessage(saveError));
      } finally {
        setSavingExact(false);
      }
      return;
    }

    setJob(null);
    setSyncLines(edited.lines.map(line => line.text));
    setPhase('saving');
    setProgress(0.02);
    setDetail('Sincronizando…');
    let unlisten: (() => void) | undefined;
    let separating = false;
    try {
      unlisten = await listenToKaraokeProgress(event => {
        if (event.stage === 'alignment') {
          // The engine reserves its first 49% for asset checks and downloads.
          const p = event.progress;
          const work = p < 0.49 ? 0.15 * p / 0.49 : 0.15 + 0.85 * (p - 0.49) / 0.51;
          const base = separating ? 0.4 : 0.04;
          setProgress(previous => Math.max(previous, base + (1 - base) * work));
        } else if (event.stage === 'separation') {
          // A cached stem emits only the final event.
          separating ||= event.progress < 1;
          setProgress(separating ? 0.04 + 0.36 * event.progress : 0.04);
        } else if (event.stage !== 'runtime') return;
        setJob(event);
        setDetail(event.detail);
      });
      setDetail('Preparando la voz para detectar pausas y sílabas…');
      try {
        const capabilities = await getKaraokeCapabilities();
        if (!capabilities.demucsReady) await installDemucsRuntime();
        await prepareKaraokeStems(nativePath);
      } catch {
        setDetail('Continuando con la mezcla original…');
      }
      setJob(null);
      setDetail('Preparando el análisis…');
      const aligned = await previewLocalLyrics(nativePath, edited);
      setPreviewPending(true);
      setDraft(aligned);
      setEditedText(aligned.lines.map(line => line.text).join('\n'));
      setEditedJson(formatLyricsJson(aligned));
      setTimingBase(aligned.lines);
      setEditorMode('timing');
      setSavedAligned(true);
      setJsonDirty(false);
      setTimingDirty(false);
      setImportPending(false);
      setConfirmDiscard(false);
      setSavedNotice(aligned.alignmentNotes?.filter(note => /^(Sin voz aislada|Revisa las entradas reajustadas)/.test(note)).join(' ') ?? '');
      setError('');
      setProgress(1);
      setPhase('review');
    } catch (saveError) {
      setError(errorMessage(saveError));
      setPhase('review');
    } finally {
      unlisten?.();
    }
  }, [draft, editedJson, editedText, editorMode, importPending, nativePath, savedAligned, savingExact, track]);

  const selectEditorMode = useCallback((mode: EditorMode) => {
    if (!draft || mode === editorMode) return;
    setError('');
    setSavedNotice('');
    let current = draft;
    if (editorMode === 'json' && jsonDirty) {
      try {
        const parsed = JSON.parse(editedJson) as GeneratedLyrics;
        if (!Array.isArray(parsed.lines)) throw new Error('El JSON no contiene lines.');
        current = parsed;
        setDraft(parsed);
        setEditedText(parsed.lines.map(line => line.text).join('\n'));
        setJsonDirty(false);
        // The edits are carried into the draft; Save still has to write them.
        setTimingDirty(true);
      } catch (parseError) {
        setError(errorMessage(parseError));
        return;
      }
    }
    if (mode === 'timing') {
      setTimingBase(current.lines);
    } else if (editorMode === 'timing') {
      // A corrected spelling in the timing view is part of the text too.
      setEditedText(current.lines.map(line => line.text).join('\n'));
    }
    if (mode === 'json') {
      setEditedJson(formatLyricsJson(current));
      setJsonDirty(false);
    }
    setEditorMode(mode);
  }, [draft, editedJson, editorMode, jsonDirty]);

  const handleTimingChange = useCallback((lines: GeneratedLyricsLine[], dirty: boolean) => {
    setDraft(current => (current ? { ...current, lines } : current));
    setTimingDirty(dirty);
    setSavedNotice('');
    setConfirmDiscard(false);
  }, []);

  const requestClose = useCallback(() => {
    if (phase === 'processing' || phase === 'saving') return;
    if (unsaved && !confirmDiscard) {
      setConfirmDiscard(true);
      return;
    }
    onClose();
  }, [confirmDiscard, onClose, phase, unsaved]);

  const loading = phase === 'processing' || phase === 'saving';
  const modalTitle = phase === 'review'
    ? 'Letra'
    : phase === 'saving'
      ? 'Sincronizando'
      : phase === 'processing'
        ? 'Analizando'
        : 'Crear letra';
  const editorPhase = phase === 'review';
  const timingPhase = editorPhase && editorMode === 'timing';

  const lrclibMissing = !track.title?.trim() || !track.artist?.trim() || !track.album?.trim() || !(track.duration > 0);

  const openLrclibPreview = useCallback(() => {
    if (!draft) return;
    setError('');
    setSavedNotice('');
    setLrclibPreview(buildLyricsfile(draft, {
      title: track.title,
      artist: track.artist,
      album: track.album,
      durationMs: track.duration,
    }));
  }, [draft, track]);

  const publishToLrclib = useCallback(async () => {
    if (!lrclibPreview || publishing) return;
    setPublishing(true);
    setError('');
    try {
      await publishLrclibLyricsfile({
        title: track.title,
        artist: track.artist,
        album: track.album,
        durationMs: track.duration,
        lyricsfile: lrclibPreview,
      });
      setLrclibPreview(null);
      setSavedNotice('Publicada en LRCLIB. Gracias por contribuir.');
    } catch (publishError) {
      setError(errorMessage(publishError));
    } finally {
      setPublishing(false);
    }
  }, [lrclibPreview, publishing, track]);

  return (
    <div
      className="local-lyrics-overlay"
      role="dialog"
      aria-modal="true"
      aria-label={modalTitle}
      onPointerDown={event => {
        backdropPressRef.current = event.target === event.currentTarget;
      }}
      onClick={event => {
        // Only a click that also began on the backdrop: a word dragged past
        // the modal's edge releases out here too.
        if (event.target === event.currentTarget && backdropPressRef.current) requestClose();
      }}
    >
      <div
        className={`local-lyrics-modal ${editorPhase ? 'editor' : 'compact'} ${timingPhase ? 'timing' : ''} ${loading ? 'ss-loading' : ''}`}
      >
        {!loading && <header className="local-lyrics-titlebar">
          <div>
            <h2>{modalTitle}</h2>
            <p>{track.title}<span aria-hidden="true">·</span>{track.artist}</p>
          </div>
        <button
          type="button"
          className="local-lyrics-close"
          onClick={requestClose}
          aria-label="Cerrar"
        >
          <CloseIcon size={18} />
        </button>
        </header>}

        {phase === 'setup' || phase === 'error' ? (
          <div className="local-lyrics-setup">
            <div className="local-lyrics-field">
              <span className="local-lyrics-field-label">Idioma</span>
              <div className="local-lyrics-language" role="radiogroup" aria-label="Idioma de la canción">
                {LANGUAGE_OPTIONS.map(option => (
                  <button
                    key={option.id}
                    type="button"
                    role="radio"
                    aria-checked={language === option.id}
                    className={language === option.id ? 'active' : ''}
                    onClick={() => setLanguage(option.id)}
                  >
                    {option.label}
                  </button>
                ))}
              </div>
            </div>
            <div className="local-lyrics-field">
              <span className="local-lyrics-field-label">StaySync</span>
              <p className="local-engine-help">Sincroniza cada palabra en tu Mac. La primera vez descarga unos 4,7 GB de modelos y prepara la separación vocal para detectar pausas y sílabas.</p>
            </div>
            {error ? <p className="local-lyrics-error">{error}</p> : null}
            {!nativePath ? (
              <p className="local-lyrics-error">Esta función requiere una canción de tu biblioteca local.</p>
            ) : null}
            <div className="local-lyrics-actions">
              <button type="button" className="local-lyrics-secondary" disabled={!nativePath}
                onClick={() => openMusicDraft('')}>Pegar letra</button>
              <button
                type="button"
                className="local-lyrics-primary"
                disabled={!nativePath}
                onClick={() => void startGeneration()}
              >
                {phase === 'error' ? 'Reintentar' : 'Buscar o transcribir'}
              </button>
            </div>
          </div>
        ) : null}

        {loading && <StaySyncProgress track={track} lines={syncLines}
          event={job} detail={detail} progress={progress} />}

        {phase === 'review' && draft ? (
          <div className="local-lyrics-review">
            <div className="local-lyrics-toolbar">
              {/* Timing has its own line count and clock; the rest is noise there. */}
              {editorMode === 'timing' ? (
                <span className="local-lyrics-editor-meta">
                  {previewPending ? (draft.alignment === 'music-ctc-sylla-v1'
                    ? 'Music-CTC + Sylla · Vista previa sin guardar'
                    : 'Vista previa sin guardar') : ''}
                </span>
              ) : (
              <div className="local-lyrics-editor-meta" aria-label="Información de la letra">
                <span>{editedText.split(/\r?\n/).filter(line => line.trim()).length} líneas</span>
                <span>{draft.textSource ?? 'Transcripción'}</span>
                {draft.textMatch != null ? <span>{Math.round(draft.textMatch * 100)}% coincidencia de texto</span> : null}
                {savedAligned && sustainedCount > 0 ? <span>{sustainedCount} sostenidas</span> : null}
              </div>
              )}
              <div className="local-lyrics-editor-tabs" role="tablist" aria-label="Vista del editor">
                <button type="button" role="tab" aria-selected={editorMode === 'lyrics'} className={editorMode === 'lyrics' ? 'active' : ''} onClick={() => selectEditorMode('lyrics')}>Texto</button>
                <button
                  type="button"
                  role="tab"
                  aria-selected={editorMode === 'timing'}
                  className={editorMode === 'timing' ? 'active' : ''}
                  disabled={!savedAligned}
                  title={savedAligned ? undefined : 'Sincroniza la letra para ajustar sus tiempos'}
                  onClick={() => selectEditorMode('timing')}
                >
                  Tiempos
                </button>
                <button type="button" role="tab" disabled={untimed} aria-selected={editorMode === 'json'} className={editorMode === 'json' ? 'active' : ''} onClick={() => selectEditorMode('json')}>JSON</button>
              </div>
            </div>
            {editorMode === 'timing' && nativePath ? (
              <LyricsTimingEditor
                savedLines={timingBase}
                track={track}
                nativePath={nativePath}
                onChange={handleTimingChange}
                onSave={() => {
                  if (unsaved) void saveDraft();
                }}
              />
            ) : editorMode === 'lyrics' ? (
              <label className="local-lyrics-editor">
                <span>Letra completa</span>
                <textarea
                  placeholder={untimed ? 'Pega la letra completa, una línea por frase. Pon los coros entre paréntesis.' : undefined}
                  value={editedText}
                  onChange={event => {
                    setEditedText(event.target.value);
                    setSavedAligned(false);
                    setError('');
                    setSavedNotice('');
                  }}
                  spellCheck
                  autoFocus
                />
              </label>
            ) : (
              <label className="local-lyrics-editor local-lyrics-json-editor">
                <span>JSON de tiempos</span>
                <textarea
                  value={editedJson}
                  onChange={event => {
                    setEditedJson(event.target.value);
                    setJsonDirty(true);
                    setSavedNotice('');
                  }}
                  spellCheck={false}
                />
              </label>
            )}
            {lrclibPreview ? (
              <label className="local-lyrics-editor local-lyrics-json-editor">
                <span>
                  Lyricsfile para LRCLIB · {track.title} · {track.artist} · {track.album} · {Math.round(track.duration / 1000)} s
                </span>
                <textarea value={lrclibPreview} readOnly spellCheck={false} />
              </label>
            ) : null}
            {recovery && !confirmDiscard && !lrclibPreview ? (
              <div className="local-lyrics-saved local-lyrics-recovery">
                <span>{draft.textSource} incluye {recovery.count === 1 ? 'una línea que falta' : `${recovery.count} líneas que faltan`}.
                  Puedes revisar los tiempos antes de guardar.</span>
                <button type="button" className="local-lyrics-secondary" disabled={savingExact}
                  onClick={() => void saveDraft(true, recovery.text)}>
                  Recuperar y recalcular
                </button>
              </div>
            ) : null}
            {importPending && !savedNotice ? (
              <p className="local-lyrics-saved">
                Copia de {importedFrom}. Corrige lo que haga falta y guárdala: quedará como tu letra local.
              </p>
            ) : null}
            {savedNotice ? <p className="local-lyrics-saved">{savedNotice}</p> : null}
            {error ? <p className="local-lyrics-error">{error}</p> : null}
            <div className="local-lyrics-actions local-lyrics-review-actions">
              {confirmDiscard ? (
                <>
                  <span className="local-lyrics-discard-note">Tienes cambios sin guardar.</span>
                  <button type="button" className="local-lyrics-secondary" onClick={onClose}>Descartar</button>
                  <button type="button" className="local-lyrics-secondary" onClick={() => setConfirmDiscard(false)}>Seguir editando</button>
                </>
              ) : null}
              {lrclibPreview ? (
                <>
                  <span className="local-lyrics-discard-note">Se publicará en LRCLIB para todos.</span>
                  <button type="button" className="local-lyrics-secondary" disabled={publishing} onClick={() => setLrclibPreview(null)}>Cancelar</button>
                  <button type="button" className="local-lyrics-primary" disabled={publishing} onClick={() => void publishToLrclib()}>
                    {publishing ? 'Publicando…' : 'Publicar'}
                  </button>
                </>
              ) : (
                <>
              {savedAligned && !unsaved && editorMode === 'timing' && draft.alignment === 'music-ctc-sylla-v1' ? (
                <button type="button" className="local-lyrics-secondary" disabled={savingExact}
                  title="Recalcula todos los tiempos y sílabas con la letra actual. Puedes descartar la vista previa."
                  onClick={() => void saveDraft(true)}>
                  Recalcular con voz
                </button>
              ) : null}
              {savedAligned && !unsaved ? (
                <button
                  type="button"
                  className="local-lyrics-secondary"
                  disabled={lrclibMissing}
                  title={lrclibMissing ? 'LRCLIB necesita título, artista, álbum y duración' : undefined}
                  onClick={openLrclibPreview}
                >
                  Subir a LRCLIB
                </button>
              ) : null}
              <button
                type="button"
                className="local-lyrics-primary"
                disabled={savingExact}
                onClick={() => {
                  if (savedAligned && !unsaved) onClose();
                  else void saveDraft();
                }}
              >
                {savingExact
                  ? 'Guardando…'
                  : savedAligned && !unsaved
                    ? 'Listo'
                    : savedAligned
                      ? 'Guardar'
                      : 'Sincronizar'}
              </button>
                </>
              )}
            </div>
          </div>
        ) : null}
      </div>
    </div>
  );
}
