import { useMemo } from 'react';
import type { Track } from '@staysound/types/audio';
import type { KaraokeProgress } from '../karaoke/karaokeDesktop';
import { useTrackWaveform } from '../hooks/useTrackWaveform';
import { CircleArt } from './circulo/CircleArt';
import '../styles/staysync-progress.css';

interface Props {
  track: Track;
  lines: string[];
  detail: string;
  progress: number;
  event: KaraokeProgress | null;
}

function clock(ms: number) {
  const seconds = Math.round(ms / 1000);
  return Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0');
}

// Share the player's cached envelope. A missing decode leaves a simple timeline.
function Signal({ track, position }: { track: Track; position: number | null }) {
  const { waveform } = useTrackWaveform(track);
  const signal = useMemo(() => {
    if (!waveform) return '';
    const bars = [];
    for (let i = 0; i < 256; i++) {
      const h = Math.max(1, 39 * Math.max(waveform.levels[2*i], waveform.levels[2*i+1]));
      bars.push(`M${2*i+1} ${40-h}V${40+h}`);
    }
    return bars.join('');
  }, [waveform]);
  const layer = <svg viewBox="0 0 512 80" preserveAspectRatio="none" aria-hidden="true">
    <path d={signal || 'M0 40H512'} stroke="currentColor" strokeWidth="1.48" />
  </svg>;
  return <div className="ss-signal" aria-hidden="true">
    {layer}
    {position != null && <>
      <div className="ss-scanned" style={{ clipPath: `inset(0 ${100-position*100}% 0 0)` }}>{layer}</div>
      <div className="ss-needle" style={{ left: position * 100 + '%' }} />
    </>}
  </div>;
}

export function StaySyncProgress({ track, lines, detail, progress, event }: Props) {
  const scan = event?.scan;
  const split = event?.stage === 'separation';
  const ratio = scan && scan.totalMs > 0 ? scan.elapsedMs / scan.totalMs
    : split ? Math.max(0, Math.min(1, (event.progress - .04) / .92)) : null;
  const duration = scan?.totalMs || track.duration || 0;
  const percent = Math.max(0, Math.min(progress === 1 ? 100 : 99, Math.round(progress * 100)));
  const count = useMemo(() => lines.reduce((n, line) => n + line.trim().split(/\s+/).length, 0), [lines]);
  const label = scan?.pass === 1 ? 'Analizando la voz'
    : scan?.pass === 2 ? 'Ajustando cada palabra'
    : split && event.progress < 1 ? 'Separando la voz'
    : detail.replace(/\s*·\s*\d+%$/, '').replace(/…$/, '');
  const phrase = scan?.line != null ? lines[scan.line] : null;
  const eta = split && event.etaMs && event.etaMs > 1000 ? clock(event.etaMs) : null;

  return (
    <section className="ss-progress" aria-label="StaySync">
      <header className="ss-track">
        <CircleArt src={track.artwork || null} size={54} ring ringGap={3} />
        <div><h2>{track.title}</h2><p>{track.artist}</p></div>
        <span className="ss-stamp">StaySync</span>
      </header>
      <div className="ss-operation">
        <div className="ss-status">
          <h3 role="status">{label}</h3>
          <output aria-live="off">{percent}<small>%</small></output>
        </div>
        <div className="ss-rail" role="progressbar" aria-label="Progreso total" aria-valuenow={percent}
          aria-valuemin={0} aria-valuemax={100}><div style={{ transform: `scaleX(${percent / 100})` }} /></div>
      </div>
      <div className="ss-editor">
        <div className="ss-clock">
          <span>{scan ? `Análisis ${scan.pass} de 2` : split ? 'Separación vocal' : 'Audio original'}</span>
          {duration > 0 && <span>
            {ratio != null && <><b>{clock(ratio * duration)}</b> / </>}{clock(duration)}
          </span>}
        </div>
        <div className="ss-ticks" aria-hidden="true">{Array.from({length: 61}, (_, i) => <i key={i} />)}</div>
        <Signal key={scan?.pass ?? event?.stage} track={track} position={ratio} />
        <div className="ss-caption">
          {phrase ? <div className="ss-fragment" key={scan?.line} aria-label={phrase}>
            {phrase.trim().split(/\s+/).slice(0, 24).map((word, i) =>
              <span key={i} style={{ animationDelay: Math.min(400, i * 55) + 'ms' }}>{word}</span>)}
          </div> : <span className="ss-source">
            {count ? `${lines.length} ${lines.length === 1 ? 'línea' : 'líneas'} · ${count} ${count === 1 ? 'palabra' : 'palabras'}`
              : 'Esperando la letra'}
          </span>}
          {scan?.line != null ? <span>Línea {scan.line + 1} / {lines.length}</span>
            : eta ? <span>Quedan ~{eta} de esta etapa</span> : null}
        </div>
      </div>
    </section>
  );
}
