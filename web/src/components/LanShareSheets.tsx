/**
 * Passing songs between this Mac and the phone over the Wi‑Fi: the sheet that
 * sends the playing song, and the layer that answers a phone that wants to
 * pass one here. Same beats as the phone's ShareSheet — a disc that fills with
 * the transfer, one line of what is happening, one honest line of why.
 */
import { type CSSProperties, useCallback, useEffect, useRef, useState } from 'react';
import type { Track } from '@staysound/types/audio';
import {
  answerLanOffer, cancelLanTransfer, lanDeviceName, listenLanIncoming, setLanReceiving, startLanBrowse,
  type LanOffer, type LanPeer,
} from '../desktop/lanShare';
import { isTauriDesktop } from '../desktop/tauriMusicLibrary';
import { handleLanReceived, sendTrackOverLan } from '../library/lanShareTransfer';
import { StayIcon } from '../icons/StayIcon';
import '../styles/lan-share.css';

const RECEIVE_KEY = 'staysound.lanReceive';
const RECEIVE_EVENT = 'staysound:lan-receive';

function readReceive(): boolean {
  try { return window.localStorage.getItem(RECEIVE_KEY) !== 'off'; } catch { return true; }
}

/** «Recibir de cerca» on this Mac; on by default, since every song still has to be accepted. */
export function useLanReceivePreference(): [boolean, (value: boolean) => void] {
  const [enabled, setEnabled] = useState(readReceive);
  useEffect(() => {
    const sync = () => setEnabled(readReceive());
    window.addEventListener(RECEIVE_EVENT, sync);
    return () => window.removeEventListener(RECEIVE_EVENT, sync);
  }, []);
  const update = useCallback((value: boolean) => {
    try { window.localStorage.setItem(RECEIVE_KEY, value ? 'on' : 'off'); } catch { /* stays for this session */ }
    window.dispatchEvent(new Event(RECEIVE_EVENT));
  }, []);
  return [enabled, update];
}

let cachedName: Promise<string> | null = null;
function deviceName(): Promise<string> {
  cachedName ??= lanDeviceName().catch(() => 'Mac');
  return cachedName;
}

const initialOf = (name: string) => (name.trim()[0] ?? '·').toUpperCase();

function Disc({ label, progress, done = false, searching = false, failed = false }: {
  label: string; progress: number | null; done?: boolean; searching?: boolean; failed?: boolean;
}) {
  return (
    <div
      className={`lan-disc ${searching ? 'searching' : ''} ${done ? 'done' : ''} ${failed ? 'failed' : ''}`}
      style={{ '--lan-progress': `${Math.round((progress ?? 0) * 360)}deg` } as CSSProperties}
      aria-hidden="true"
    >
      {progress !== null && !done ? <span className="lan-disc-ring" /> : null}
      <span className="lan-disc-face">{done ? <StayIcon name="check" size={30} still /> : label}</span>
    </div>
  );
}

function Sheet({ accent, labelledBy, onDismiss, children }: {
  accent: string; labelledBy: string; onDismiss: () => void; children: React.ReactNode;
}) {
  const ref = useRef<HTMLElement>(null);
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.key === 'Escape') onDismiss(); };
    window.addEventListener('keydown', onKey);
    ref.current?.querySelector<HTMLButtonElement>('.lan-actions .primary, .lan-actions button')?.focus();
    return () => window.removeEventListener('keydown', onKey);
  }, [onDismiss]);
  return (
    <div className="lan-overlay" role="presentation" onClick={onDismiss}>
      <section
        ref={ref}
        className="lan-sheet"
        role="dialog"
        aria-modal="true"
        aria-labelledby={labelledBy}
        style={{ '--lan-accent': accent } as CSSProperties}
        onClick={event => event.stopPropagation()}
      >
        {children}
      </section>
    </div>
  );
}

type SendState =
  | { kind: 'searching' }
  | { kind: 'waiting'; peer: LanPeer }
  | { kind: 'sending'; peer: LanPeer; progress: number }
  | { kind: 'saving'; peer: LanPeer }
  | { kind: 'done'; peer: LanPeer }
  | { kind: 'failed'; peer: LanPeer | null; message: string };

const OS_LABEL: Record<string, string> = { android: 'Teléfono', macos: 'Mac' };

export function LanSendSheet({ track, accent, onClose }: { track: Track; accent: string; onClose: () => void }) {
  const [peers, setPeers] = useState<LanPeer[]>([]);
  const [state, setState] = useState<SendState>({ kind: 'searching' });
  const [browseError, setBrowseError] = useState('');
  const busy = state.kind === 'waiting' || state.kind === 'sending' || state.kind === 'saving';
  const busyRef = useRef(busy);
  busyRef.current = busy;

  useEffect(() => {
    let stop: (() => void) | null = null;
    let alive = true;
    void startLanBrowse(next => { if (alive) setPeers(next); })
      .then(unlisten => { if (alive) stop = unlisten; else unlisten(); })
      .catch(error => { if (alive) setBrowseError(String(error)); });
    return () => { alive = false; stop?.(); };
  }, []);

  const dismiss = useCallback(() => {
    if (busyRef.current) cancelLanTransfer();
    onClose();
  }, [onClose]);

  useEffect(() => {
    if (state.kind !== 'done') return;
    const timer = window.setTimeout(onClose, 2200);
    return () => window.clearTimeout(timer);
  }, [state.kind, onClose]);

  const pick = async (peer: LanPeer) => {
    setState({ kind: 'waiting', peer });
    const sender = await deviceName();
    const result = await sendTrackOverLan(track, peer.id, sender, accent, (stage, progress) => {
      setState(stage === 'sending' ? { kind: 'sending', peer, progress }
        : stage === 'saving' ? { kind: 'saving', peer } : { kind: 'waiting', peer });
    }).catch(error => ({ result: 'error' as const, message: String(error) }));
    switch (result.result) {
      case 'sent': setState({ kind: 'done', peer }); break;
      case 'cancelled': break;
      case 'declined': setState({ kind: 'failed', peer, message: `${peer.name} dijo que ahora no.` }); break;
      case 'busy': setState({ kind: 'failed', peer, message: `${peer.name} está pasando otra canción. Intenta en un momento.` }); break;
      case 'noFolder': setState({ kind: 'failed', peer, message: `${peer.name} no tiene una carpeta de música elegida.` }); break;
      default: setState({ kind: 'failed', peer, message: result.message || 'No se pudo pasar.' });
    }
  };

  const peer = state.kind === 'searching' ? null : state.peer;
  const title = peer?.name ?? 'Pasar a otro dispositivo';
  let headline = '';
  let detail = '';
  switch (state.kind) {
    case 'searching':
      headline = peers.length === 0 ? 'Buscando…' : peers.length === 1 ? '¿A quién se la pasas?' : 'Elige a quién';
      detail = browseError
        ? 'No se pudo usar la red local. Revisa que StaySound tenga permiso de «Red local» en Ajustes del Sistema.'
        : 'El otro necesita StaySound abierto, «Recibir de cerca» activado y la misma red Wi‑Fi.';
      break;
    case 'waiting': headline = 'Esperando a que acepte…'; detail = `Le aparece «${track.title}».`; break;
    case 'sending': headline = `Pasando · ${Math.round(state.progress * 100)}%`; detail = 'No cierres StaySound en ninguno de los dos.'; break;
    case 'saving': headline = 'La está guardando…'; break;
    case 'done': headline = 'Le llegó'; detail = `«${track.title}» ya está en su biblioteca, con portada.`; break;
    case 'failed': headline = 'No se pudo pasar'; detail = state.message; break;
  }

  return (
    <Sheet accent={accent} labelledBy="lan-send-title" onDismiss={dismiss}>
      <p className="lan-track">
        <strong>{track.title}</strong>
        <span>{track.artist}</span>
      </p>
      <Disc
        label={peer ? initialOf(peer.name) : ''}
        searching={state.kind === 'searching' && peers.length === 0}
        progress={state.kind === 'sending' ? state.progress : state.kind === 'saving' || state.kind === 'done' ? 1 : state.kind === 'waiting' ? 0 : null}
        done={state.kind === 'done'}
        failed={state.kind === 'failed'}
      />
      <h2 id="lan-send-title" className="lan-title">{title}</h2>
      <p className="lan-headline" aria-live="polite">{headline}</p>
      {detail ? <p className="lan-detail">{detail}</p> : null}
      {state.kind === 'searching' && peers.length > 0 ? (
        <ul className="lan-peers">
          {peers.map(item => (
            <li key={item.id}>
              <button type="button" onClick={() => void pick(item)}>
                <span className="lan-peer-disc" aria-hidden="true">{initialOf(item.name)}</span>
                <span className="lan-peer-copy">
                  <strong>{item.name}</strong>
                  <small>{OS_LABEL[item.os] ?? 'StaySound'}</small>
                </span>
              </button>
            </li>
          ))}
        </ul>
      ) : null}
      <div className="lan-actions">
        {state.kind === 'done' ? (
          <button type="button" className="primary" onClick={onClose}>Listo</button>
        ) : state.kind === 'failed' ? (
          <>
            <button type="button" onClick={onClose}>Cerrar</button>
            <button type="button" className="primary" onClick={() => setState({ kind: 'searching' })}>Elegir otra vez</button>
          </>
        ) : (
          <button type="button" onClick={dismiss}>Cancelar</button>
        )}
      </div>
    </Sheet>
  );
}

type ReceiveState =
  | { kind: 'offer'; offer: LanOffer }
  | { kind: 'receiving'; offer: LanOffer; progress: number }
  | { kind: 'saving'; offer: LanOffer }
  | { kind: 'done'; offer: LanOffer; message: string }
  | { kind: 'failed'; offer: LanOffer; message: string };

/** Always mounted on desktop: announces this Mac while enabled and answers phones that knock. */
export function LanReceiveLayer() {
  const [enabled] = useLanReceivePreference();
  const [state, setState] = useState<ReceiveState | null>(null);
  const stateRef = useRef(state);
  stateRef.current = state;

  useEffect(() => {
    if (!isTauriDesktop()) return;
    let alive = true;
    void deviceName().then(name => {
      if (alive) void setLanReceiving(enabled, name).catch(error => console.warn('[LanShare] receive', error));
    });
    return () => { alive = false; };
  }, [enabled]);

  useEffect(() => {
    if (!isTauriDesktop()) return;
    let unlisten: (() => void) | null = null;
    let alive = true;
    const current = (offerId: string) => stateRef.current?.offer.offerId === offerId ? stateRef.current.offer : null;
    void listenLanIncoming({
      onOffer: offer => setState(offer.auto ? { kind: 'receiving', offer, progress: 0 } : { kind: 'offer', offer }),
      onOfferClosed: offerId => { if (stateRef.current?.kind === 'offer' && current(offerId)) setState(null); },
      onIncoming: event => {
        const offer = current(event.offerId);
        if (!offer) return;
        if (event.stage === 'receiving') setState({ kind: 'receiving', offer, progress: event.progress });
        else if (event.stage === 'saving') setState({ kind: 'saving', offer });
        else if (event.message) setState({ kind: 'failed', offer, message: event.message });
        else setState(null);
      },
      onReceived: event => {
        void handleLanReceived(event).then(result => {
          const offer = current(event.offerId);
          if (!offer) return;
          setState(result.ok ? { kind: 'done', offer, message: result.message } : { kind: 'failed', offer, message: result.message });
        });
      },
    }).then(stop => { if (alive) unlisten = stop; else stop(); });
    return () => { alive = false; unlisten?.(); };
  }, []);

  useEffect(() => {
    // A batch's next song replaces this sheet on its own; only the last one closes it.
    if (state?.kind !== 'done' || state.offer.index + 1 < state.offer.count) return;
    const timer = window.setTimeout(() => setState(null), 2600);
    return () => window.clearTimeout(timer);
  }, [state]);

  const dismiss = useCallback(() => {
    const current = stateRef.current;
    if (!current) return;
    if (current.kind === 'offer') answerLanOffer(current.offer.offerId, false);
    else if (current.kind === 'receiving') cancelLanTransfer();
    else if (current.kind === 'saving') return;
    setState(null);
  }, []);

  if (!state) return null;
  const { offer } = state;
  const accent = /^#[0-9a-f]{6}$/i.test(offer.accent) ? offer.accent : '#8b7cf6';
  const count = Math.max(1, offer.count ?? 1);
  const place = count > 1 ? ` ${offer.index + 1} de ${count}` : '';
  const last = offer.index + 1 >= count;
  let title = offer.sender;
  let headline = '';
  let detail = '';
  switch (state.kind) {
    case 'offer':
      title = `${offer.sender} quiere pasarte`;
      headline = count > 1 ? `${count} canciones` : offer.title;
      detail = count > 1 ? `Empieza con «${offer.title}»` : offer.artist;
      break;
    case 'receiving': headline = `Recibiendo${place} · ${Math.round(state.progress * 100)}%`; detail = offer.title; break;
    case 'saving': headline = `Guardando${place} en tu biblioteca…`; detail = offer.title; break;
    case 'done':
      headline = count === 1 ? 'Lista en tu biblioteca' : last ? `Las ${count} están en tu biblioteca` : `${offer.index + 1} de ${count} en tu biblioteca`;
      detail = count > 1 && !last ? 'Esperando la siguiente…' : state.message;
      break;
    case 'failed':
      headline = 'No llegó';
      detail = count > 1 && offer.index > 0 ? `${state.message} Llegaron ${offer.index} de ${count}.` : state.message;
      break;
  }
  // A batch fills the disc across all its songs, not one at a time.
  const songProgress = state.kind === 'receiving' ? state.progress : state.kind === 'saving' || state.kind === 'done' ? 1 : null;
  const discProgress = songProgress == null ? null : count > 1 ? (offer.index + songProgress) / count : songProgress;

  return (
    <Sheet accent={accent} labelledBy="lan-receive-title" onDismiss={dismiss}>
      <Disc
        label={initialOf(offer.sender)}
        progress={discProgress}
        done={state.kind === 'done' && last}
        failed={state.kind === 'failed'}
      />
      <h2 id="lan-receive-title" className="lan-title">{title}</h2>
      <p className={`lan-headline ${state.kind === 'offer' ? 'song' : ''}`} aria-live="polite">{headline}</p>
      {detail ? <p className="lan-detail">{detail}</p> : null}
      <div className="lan-actions">
        {state.kind === 'offer' ? (
          <>
            <button type="button" onClick={dismiss}>Ahora no</button>
            <button type="button" className="primary" onClick={() => {
              answerLanOffer(offer.offerId, true);
              setState({ kind: 'receiving', offer, progress: 0 });
            }}>Aceptar</button>
          </>
        ) : state.kind === 'receiving' ? (
          <button type="button" onClick={dismiss}>Cancelar</button>
        ) : state.kind === 'saving' ? null : (
          <button type="button" className={state.kind === 'done' ? 'primary' : ''} onClick={() => setState(null)}>
            {state.kind === 'done' ? 'Listo' : 'Cerrar'}
          </button>
        )}
      </div>
    </Sheet>
  );
}
