/**
 * The library side of passing songs over the Wi‑Fi: what a desktop track sends
 * (audio path, cover bytes, manifest) and how a song that arrived joins the library.
 */
import { generateAlbumId, generateArtistId } from '@staysound/services/metadataService';
import type { Track } from '@staysound/types/audio';
import {
  buildShareManifest, finishLanReceive, lanAudioExtension, parseShareManifest, sendOverLan,
  type LanReceived, type LanSendResult, type LanSendStage,
} from '../desktop/lanShare';
import { desktopMusicFileUrl, fetchDesktopTidalArtwork, readDesktopMusicFile } from '../desktop/tauriMusicLibrary';
import { cacheRemoteArtwork, saveArtworkBlob } from '../storage/webArtworkCache';
import { fileToTrack, type ImportedWebTrack } from './importLocalFiles';
import { useWebLibraryStore } from './webLibraryStore';

const MAX_ARTWORK_BYTES = 12 * 1024 * 1024;
const IMAGE_EXTENSIONS: Record<string, string> = { 'image/jpeg': 'jpg', 'image/png': 'png', 'image/webp': 'webp' };

/** A desktop track can travel when it is a file on this Mac in a format the phone plays. */
export function lanSendablePath(track: Track | null | undefined): string | null {
  const path = (track as ImportedWebTrack | null | undefined)?.nativePath;
  return path && lanAudioExtension(path) ? path : null;
}

async function artworkBytes(track: Track): Promise<{ bytes: Uint8Array; extension: string } | null> {
  const source = track.artwork;
  if (!source) return null;
  try {
    if (/^https:\/\/resources\.tidal\.com\/images\//i.test(source)) {
      const bytes = await fetchDesktopTidalArtwork(source);
      return bytes.byteLength > 0 && bytes.byteLength <= MAX_ARTWORK_BYTES ? { bytes, extension: 'jpg' } : null;
    }
    const response = await fetch(source);
    if (!response.ok) return null;
    const blob = await response.blob();
    const extension = IMAGE_EXTENSIONS[blob.type];
    if (!extension || blob.size === 0 || blob.size > MAX_ARTWORK_BYTES) return null;
    return { bytes: new Uint8Array(await blob.arrayBuffer()), extension };
  } catch {
    // A remote cover still travels as artworkUrl in the manifest.
    return null;
  }
}

export async function sendTrackOverLan(
  track: Track,
  peerId: string,
  sender: string,
  accent: string,
  onProgress: (stage: LanSendStage, progress: number) => void,
): Promise<LanSendResult> {
  const audioPath = lanSendablePath(track);
  if (!audioPath) return { result: 'error', message: 'Esta canción no es un archivo que el teléfono pueda reproducir.' };
  return sendOverLan({
    peerId,
    audioPath,
    manifest: buildShareManifest(track),
    title: track.title,
    artist: track.artist,
    accent: /^#[0-9a-f]{6}$/i.test(accent) ? accent : '#8b7cf6',
    sender,
    artwork: await artworkBytes(track),
  }, onProgress);
}

function comparable(value?: string): string {
  return (value ?? '').normalize('NFKD').replace(/\p{M}/gu, '').toLowerCase().replace(/\s+/g, ' ').trim();
}

async function importReceived(event: LanReceived): Promise<{ ok: boolean; keep: boolean; message: string }> {
  const manifest = parseShareManifest(event.manifest);
  if (!manifest) return { ok: false, keep: false, message: 'Llegó algo que no es una canción de StaySound.' };
  const shared = manifest.track;
  const title = String(shared.title).trim();
  const artist = String(shared.artist ?? '').trim() || 'Artista desconocido';
  const album = String(shared.album ?? '').trim() || title;
  const tidalId = typeof shared.tidalId === 'number' && Number.isFinite(shared.tidalId) ? shared.tidalId : undefined;

  const library = useWebLibraryStore.getState();
  const already = Array.from(library.tracks.values()).find(track =>
    (tidalId !== undefined && track.tidalId === tidalId)
    || (comparable(track.title) === comparable(title) && comparable(track.artist) === comparable(artist)
      && comparable(track.album) === comparable(album) && !track.cloudOnly && !(track as ImportedWebTrack).needsRelink));
  if (already) return { ok: true, keep: false, message: 'Ya la tenías en tu biblioteca.' };

  const name = event.audioPath.split('/').pop() ?? 'cancion';
  const bytes = await readDesktopMusicFile(event.audioPath);
  const file = new File([bytes as Uint8Array<ArrayBuffer>], name, { lastModified: Date.now() });
  const imported = await fileToTrack(file, `StaySound Recibidas/${name}`);
  URL.revokeObjectURL(imported.objectUrl);

  const albumId = shared.albumId || generateAlbumId(album, artist);
  let artwork = imported.artwork;
  let artworkKey = imported.artworkKey;
  if (event.artworkPath) {
    try {
      const blob = await (await fetch(desktopMusicFileUrl(event.artworkPath))).blob();
      if (blob.size > 0) {
        await saveArtworkBlob(albumId, blob);
        artwork = URL.createObjectURL(blob);
        artworkKey = albumId;
      }
    } catch {
      // The embedded cover, if any, stays.
    }
  } else if (!artwork && manifest.artworkUrl && /^https?:/.test(manifest.artworkUrl)) {
    const cached = await cacheRemoteArtwork(albumId, manifest.artworkUrl);
    if (cached) { artwork = cached; artworkKey = albumId; }
  }

  const nativeUrl = desktopMusicFileUrl(event.audioPath);
  const track: ImportedWebTrack = {
    ...imported,
    ...Object.fromEntries(Object.entries(shared).filter(([, value]) => value !== undefined && value !== null && value !== '')),
    id: tidalId !== undefined ? `tidal_${tidalId}` : imported.id,
    title,
    artist,
    album,
    albumId,
    artistId: shared.artistId || generateArtistId(artist),
    duration: imported.duration || (typeof shared.duration === 'number' ? shared.duration : 0),
    // The file on disk is what plays here, whatever the phone streamed it from.
    source: 'local',
    format: imported.format,
    artwork,
    artworkKey,
    uri: nativeUrl,
    objectUrl: nativeUrl,
    nativePath: event.audioPath,
    needsRelink: false,
    relinkable: true,
    favorite: false,
  };
  await useWebLibraryStore.getState().addTrack(track, `${title}: llegó de ${event.sender}.`);
  return { ok: true, keep: true, message: `De ${event.sender}, con su portada.` };
}

export async function handleLanReceived(event: LanReceived): Promise<{ ok: boolean; message: string }> {
  let result: { ok: boolean; keep: boolean; message: string };
  try {
    result = await importReceived(event);
  } catch (error) {
    console.error('[LanShare] import failed', error);
    result = { ok: false, keep: false, message: 'No se pudo añadir a la biblioteca.' };
  }
  await finishLanReceive(event.offerId, result.ok, result.message, result.keep).catch(() => {});
  return result;
}
