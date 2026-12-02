/**
 * Passing songs between this Mac and StaySound on a phone over the same Wi‑Fi.
 * The bytes move in Rust (src-tauri/src/lan_share.rs); this file is the
 * webview's handle on it: commands, events, and the share manifest both apps read.
 */
import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import type { Track } from '@staysound/types/audio';
import { isTauriDesktop } from './tauriMusicLibrary';

export interface LanPeer {
  id: string;
  name: string;
  /** android · macos */
  os: string;
}

export type LanSendStage = 'waiting' | 'sending' | 'saving';

export interface LanSendResult {
  result: 'sent' | 'declined' | 'busy' | 'noFolder' | 'cancelled' | 'error';
  message: string;
}

export interface LanOffer {
  offerId: string;
  sender: string;
  title: string;
  artist: string;
  accent: string;
  /** Place in its batch (0-based) and the batch size; 0 of 1 for a single song. */
  index: number;
  count: number;
  /** A later song of a batch already accepted: it arrives without asking. */
  auto: boolean;
}

export interface LanIncoming {
  offerId: string;
  stage: 'receiving' | 'saving' | 'failed';
  progress: number;
  message: string;
}

export interface LanReceived {
  offerId: string;
  sender: string;
  manifest: string;
  audioPath: string;
  artworkPath?: string | null;
}

/** What the phone can store and play; the same list as the protocol on both sides. */
export const LAN_AUDIO_EXTENSIONS = new Set(['flac', 'mp3', 'm4a', 'aac', 'alac', 'ogg', 'opus', 'wav']);

const SHARED_FIELDS = [
  'title', 'artist', 'album', 'duration', 'albumId', 'artistId', 'trackNumber', 'year', 'genre', 'format', 'codec',
  'sampleRate', 'bitDepth', 'quality', 'source', 'tidalId', 'tidalAlbumId', 'spotifyId', 'spotifyUri', 'spotifyUrl', 'isrc',
] as const satisfies readonly (keyof Track)[];

export type SharedTrack = Partial<Pick<Track, typeof SHARED_FIELDS[number]>>;

/** The phone's ShareManifest (src/services/nearbyShareService.ts), v1. */
export interface ShareManifest {
  v: 1;
  track: SharedTrack;
  artworkUrl?: string;
  lyrics: { options: unknown[]; attemptedSources: string[]; lrc: unknown };
}

export function buildShareManifest(track: Track): string {
  const shared = Object.fromEntries(
    SHARED_FIELDS.filter(key => track[key] !== undefined && track[key] !== null).map(key => [key, track[key]]),
  ) as SharedTrack;
  const manifest: ShareManifest = {
    v: 1,
    track: shared,
    artworkUrl: track.artwork && /^https?:/.test(track.artwork) ? track.artwork : undefined,
    // The desktop keeps lyrics in its own format; the phone finds them on first play.
    lyrics: { options: [], attemptedSources: [], lrc: null },
  };
  return JSON.stringify(manifest);
}

export function parseShareManifest(raw: string): ShareManifest | null {
  try {
    const parsed = JSON.parse(raw) as ShareManifest;
    if (parsed?.v !== 1 || typeof parsed.track?.title !== 'string' || !parsed.track.title.trim()) return null;
    return parsed;
  } catch {
    return null;
  }
}

export function lanAudioExtension(path: string | undefined): string | null {
  const ext = /\.([a-z0-9]{2,5})$/i.exec(path ?? '')?.[1]?.toLowerCase();
  return ext && LAN_AUDIO_EXTENSIONS.has(ext) ? ext : null;
}

export async function lanDeviceName(): Promise<string> {
  return invoke<string>('lan_share_device_name');
}

export async function setLanReceiving(enabled: boolean, name: string): Promise<void> {
  if (!isTauriDesktop()) return;
  await invoke('lan_share_set_receiving', { enabled, name });
}

export async function startLanBrowse(onPeers: (peers: LanPeer[]) => void): Promise<() => void> {
  const unlisten = await listen<LanPeer[]>('lan-share:peers', event => onPeers(event.payload));
  await invoke('lan_share_start_browse').catch(error => { unlisten(); throw error; });
  return () => {
    unlisten();
    void invoke('lan_share_stop_browse').catch(() => {});
  };
}

export async function sendOverLan(params: {
  peerId: string;
  audioPath: string;
  manifest: string;
  title: string;
  artist: string;
  accent: string;
  sender: string;
  artwork?: { bytes: Uint8Array; extension: string } | null;
}, onProgress: (stage: LanSendStage, progress: number) => void): Promise<LanSendResult> {
  const unlisten = await listen<{ stage: LanSendStage; progress: number }>('lan-share:send', event => {
    onProgress(event.payload.stage, event.payload.progress);
  });
  try {
    const { artwork, ...rest } = params;
    const header = encodeURIComponent(JSON.stringify({ ...rest, artworkExt: artwork?.extension ?? null }));
    return await invoke<LanSendResult>('lan_share_send', artwork?.bytes ?? new Uint8Array(0), {
      headers: { 'x-staysound-share': header },
    });
  } finally {
    unlisten();
  }
}

export function cancelLanTransfer(): void {
  void invoke('lan_share_cancel').catch(() => {});
}

export function answerLanOffer(offerId: string, accept: boolean): void {
  void invoke('lan_share_answer', { offerId, accept }).catch(() => {});
}

/** `keep` false removes the received files (a failed import, or a song already in the library). */
export async function finishLanReceive(offerId: string, ok: boolean, message: string, keep: boolean): Promise<void> {
  await invoke('lan_share_finish', { offerId, ok, message, keep });
}

export async function listenLanIncoming(handlers: {
  onOffer: (offer: LanOffer) => void;
  onOfferClosed: (offerId: string) => void;
  onIncoming: (event: LanIncoming) => void;
  onReceived: (event: LanReceived) => void;
}): Promise<UnlistenFn> {
  const unlisteners = await Promise.all([
    listen<LanOffer>('lan-share:offer', event => handlers.onOffer(event.payload)),
    listen<string>('lan-share:offer-closed', event => handlers.onOfferClosed(event.payload)),
    listen<LanIncoming>('lan-share:incoming', event => handlers.onIncoming(event.payload)),
    listen<LanReceived>('lan-share:received', event => handlers.onReceived(event.payload)),
  ]);
  return () => unlisteners.forEach(unlisten => unlisten());
}
