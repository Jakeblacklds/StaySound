import { formatDuration } from '@staysound/services/metadataService';
import type { Track } from '@staysound/types/audio';
import { useEffect, useState } from 'react';
import { searchSoulseekFiles, type SoulseekMatch } from '../../downloads/downloadProvider';
import { DownloadIcon, SearchTabIcon } from '../icons';
import { formatBytes } from './downloadUi';

export function SoulseekReplacementView({ track, busy, onDownload }: {
  track: Track;
  busy: boolean;
  onDownload: (match: SoulseekMatch) => void;
}) {
  const initialQuery = [track.artist, track.title].filter(Boolean).join(' ');
  const [draft, setDraft] = useState(initialQuery);
  const [search, setSearch] = useState({ query: initialQuery });
  const [matches, setMatches] = useState<SoulseekMatch[]>([]);
  const [searching, setSearching] = useState(true);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    setSearching(true);
    setMatches([]);
    setError(null);
    void searchSoulseekFiles(search.query)
      .then(files => { if (active) setMatches(files); })
      .catch(cause => {
        if (active) setError(cause instanceof Error ? cause.message : 'No se pudo buscar en Soulseek.');
      })
      .finally(() => { if (active) setSearching(false); });
    return () => { active = false; };
  }, [search]);

  return (
    <section className="dl-replacement" aria-label="Buscar otra versión en Soulseek">
      <h2>Buscar otra versión en Soulseek</h2>
      <form className="dl-search-field" role="search" onSubmit={event => {
        event.preventDefault();
        if (draft.trim()) setSearch({ query: draft.trim() });
      }}>
        <SearchTabIcon size={18} />
        <input value={draft} onChange={event => setDraft(event.target.value)}
          aria-label="Buscar archivos en Soulseek" spellCheck={false} autoComplete="off" />
        <button className="dl-btn" type="submit" disabled={!draft.trim() || searching}>Buscar</button>
      </form>
      {searching ? <p role="status">Buscando archivos en Soulseek…</p> : null}
      {error ? <p role="alert">{error}</p> : null}
      {!searching && !error && !matches.length ? <p role="status">No llegaron resultados. Prueba con otro término o vuelve a buscar.</p> : null}
      {matches.length > 0 ? (
        <ul className="dl-track-list dl-replacement-files" aria-label="Archivos de Soulseek">
          {matches.map(match => {
            const filename = match.filename.split(/[\\/]/).pop() || match.filename;
            const details = [
              match.username,
              match.durationMs ? formatDuration(match.durationMs) : null,
              match.size ? formatBytes(match.size) : null,
            ].filter(Boolean).join(' · ');
            return (
              <li key={JSON.stringify([match.username, match.filename, match.size])}>
                <span className="dl-track-main">
                  <strong title={match.filename}>{filename}</strong>
                  <small>{details}</small>
                  <small title={match.filename}>{match.filename}</small>
                </span>
                <button className="dl-btn" type="button" disabled={busy}
                  aria-label={`Descargar ${filename} de ${match.username}`} onClick={() => onDownload(match)}>
                  <DownloadIcon size={16} />
                  Descargar
                </button>
              </li>
            );
          })}
        </ul>
      ) : null}
    </section>
  );
}
