import { useState } from 'react';
import type { DownloadActivity, DownloadSearchResult, DownloadSource, ResolvedDownload } from '../../downloads/downloadProvider';
import { CloseIcon } from '../icons';
import { DlArtwork, formatBytes } from './downloadUi';

export type DownloadQueueStatus = 'queued' | 'resolving' | 'downloading' | 'done' | 'error';

export type DownloadQueueItem = {
  queueId: string;
  source: DownloadSource;
  result: DownloadSearchResult;
  resolved?: ResolvedDownload;
  tidalId?: number;
  status: DownloadQueueStatus;
  progress: number;
  message?: string;
  activity?: DownloadActivity;
  history: Array<{ at: number; message: string; detail?: string }>;
  startedAt?: number;
  updatedAt: number;
  rawError?: string;
};

/** In the order a download goes through them: one segment of the step bar each. */
const STAGES: Array<[DownloadActivity['stage'], string]> = [
  ['connecting', 'Conectando'],
  ['peer', 'Buscando fuente'],
  ['transfer', 'Descargando'],
  ['reading', 'Leyendo'],
  ['importing', 'Revisando'],
  ['metadata', 'Etiquetando'],
  ['saving', 'Guardando'],
];
const stageLabel = (stage?: DownloadActivity['stage']) => STAGES.find(([id]) => id === stage)?.[1];

function failureExplanation(item: DownloadQueueItem): string {
  const raw = item.rawError || item.message || '';
  const stage = item.activity?.stage;
  if (/load failed|failed to fetch|fetch is aborted/i.test(raw)) {
    return stage === 'reading' || stage === 'importing'
      ? 'El archivo llegó, pero no se pudo importar.'
      : 'Se perdió la conexión con el bridge local.';
  }
  if (/econnreset|connection reset|socket.*closed/i.test(raw)) return 'La fuente cerró la conexión.';
  if (/peer unavailable after address refresh|user not exist/i.test(raw)) return 'La fuente ya no está conectada.';
  if (/banned/i.test(raw)) return 'Ese usuario rechazó esta cuenta.';
  if (/timeout|tardó demasiado|timed out/i.test(raw)) return 'La fuente no respondió a tiempo.';
  if (stage === 'peer' || stage === 'transfer') return 'La fuente no completó la transferencia.';
  return `Falló en “${stageLabel(stage) ?? 'Buscando'}”.`;
}

function elapsed(item: DownloadQueueItem): string {
  if (!item.startedAt) return '';
  const seconds = Math.max(1, Math.round((item.updatedAt - item.startedAt) / 1000));
  return seconds < 60 ? `${seconds} s` : `${Math.floor(seconds / 60)} min ${seconds % 60} s`;
}

interface DownloadQueueProps {
  queue: DownloadQueueItem[];
  onRetry: (queueId: string) => void;
  onRemove: (queueId: string) => void;
  onClear: () => void;
}

/** Downloads as they happen: a spinning disc per song, and its whole story on demand. */
export function DownloadQueue({ queue, onRetry, onRemove, onClear }: DownloadQueueProps) {
  const [openId, setOpenId] = useState<string | null>(null);
  const [showDone, setShowDone] = useState(false);
  if (queue.length === 0) return null;

  const done = queue.filter(item => item.status === 'done');
  const failed = queue.filter(item => item.status === 'error');
  const shown = queue.filter(item => showDone || item.status !== 'done');

  return (
    <section className="dl-queue" aria-label="Descargas en curso">
      {done.length > 0 || failed.length > 0 ? (
        <header>
          {done.length > 0 ? (
            <button type="button" aria-expanded={showDone} onClick={() => setShowDone(value => !value)}>
              {done.length} {done.length === 1 ? 'lista' : 'listas'}
            </button>
          ) : null}
          {failed.length > 0 ? <span>{failed.length} con error</span> : null}
          <button type="button" onClick={onClear}>Limpiar</button>
        </header>
      ) : null}

      <div className="dl-jobs">
        {shown.map(item => {
          const working = item.status === 'resolving' || item.status === 'downloading';
          const stageIndex = item.status === 'done' ? STAGES.length
            : Math.max(0, STAGES.findIndex(([id]) => id === item.activity?.stage));
          const label = item.status === 'error' ? 'Falló'
            : item.status === 'done' ? 'Lista'
              : item.status === 'queued' ? 'En cola'
                : stageLabel(item.activity?.stage) ?? 'Buscando';
          const open = openId === item.queueId;
          return (
            <article key={item.queueId} data-job={item.queueId} data-job-tidal={item.tidalId}
              className={`dl-job is-${item.status} ${open ? 'open' : ''}`}>
              <div className="dl-job-row">
                <button type="button" className="dl-job-main" aria-expanded={open}
                  onClick={() => setOpenId(open ? null : item.queueId)}>
                  <span className="dl-job-disc" style={{ '--p': working ? Math.max(.03, item.progress) : item.status === 'done' ? 1 : 0 } as React.CSSProperties}>
                    <DlArtwork src={item.result.artwork} label={item.result.title} round />
                  </span>
                  <span className="dl-job-copy">
                    <strong>{item.result.title}</strong>
                    <small>{label}{item.status === 'downloading' ? ` · ${Math.round(item.progress * 100)}%` : ''}</small>
                    <span className="dl-steps" aria-hidden="true">
                      {STAGES.map(([id], index) => (
                        <i key={id} className={index < stageIndex ? 'on' : working && index === stageIndex ? 'now' : ''} />
                      ))}
                    </span>
                  </span>
                </button>
                {item.status === 'error' ? <button type="button" className="dl-job-retry" onClick={() => onRetry(item.queueId)}>Reintentar</button> : null}
                {item.status === 'queued' || item.status === 'error' ? (
                  <button type="button" className="dl-job-remove" aria-label={`Quitar ${item.result.title}`} onClick={() => onRemove(item.queueId)}>
                    <CloseIcon size={16} />
                  </button>
                ) : null}
              </div>

              {open ? (
                <div className="dl-job-detail">
                  <p>{item.status === 'error' ? failureExplanation(item) : item.activity?.message || item.message}</p>
                  <p className="muted">
                    {[
                      item.result.artist,
                      item.activity?.detail,
                      item.activity?.peer ? `Fuente: ${item.activity.peer}` : '',
                      item.activity?.attempt ? `Intento ${item.activity.attempt}` : '',
                      item.activity?.total ? `${formatBytes(item.activity.received)} de ${formatBytes(item.activity.total)}` : '',
                      elapsed(item),
                    ].filter(Boolean).join(' · ')}
                  </p>
                  {item.status === 'error' && item.rawError ? <code>{item.rawError}</code> : null}
                  <ol>
                    {item.history.map((entry, index) => (
                      <li key={`${entry.at}-${index}`}>
                        <time>{new Date(entry.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })}</time>
                        <span>{entry.message}{entry.detail ? ` — ${entry.detail}` : ''}</span>
                      </li>
                    ))}
                  </ol>
                </div>
              ) : null}
            </article>
          );
        })}
      </div>
    </section>
  );
}
