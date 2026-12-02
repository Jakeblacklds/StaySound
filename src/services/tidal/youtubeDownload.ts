/** Downloads the YouTube Music copy of a catalog track into the library, like any other source. */
import * as FileSystem from "expo-file-system/legacy";
import { Platform } from "react-native";
import { downloadYouTubeAudio } from "youtube-audio";
import { isValidAudioFile } from "../../features/tidal/data/audioFileValidation";
import type { TidalQuality, TidalTrack, Track } from "../../types/audio";
import { resolveYouTubeStream } from "../youtube/youtubeAudioService";
import { getTrackBaseFilename, toLibraryTrack } from "./files";
import {
  TIDAL_TEMP_DOWNLOADS_DIR,
  ensureDirectoryExists,
  findExistingPublicTrackUri,
  getOutputUri,
  persistArtworkInPublicDownloads,
  persistInPrivateDownloads,
  persistInPublicDownloads,
  persistMetadataInPublicDownloads,
} from "./storage";

export class YouTubeNotFoundError extends Error {
  constructor() {
    super("Tampoco la encontramos en YouTube Music.");
    this.name = "YouTubeNotFoundError";
  }
}

export async function downloadYouTubeTrack(
  tidalTrack: TidalTrack,
  targetQuality: TidalQuality,
  options: { onProgress?: (progress: number) => void; signal?: AbortSignal } = {},
): Promise<Track> {
  const stream = await resolveYouTubeStream(
    { title: tidalTrack.title, artist: tidalTrack.artist, durationMs: tidalTrack.durationMs },
    targetQuality,
  );
  if (!stream) throw new YouTubeNotFoundError();

  const enrichedTrack: TidalTrack = {
    ...tidalTrack,
    quality: "LOW",
    codec: stream.label,
    sampleRate: 44_100,
    bitDepth: undefined,
  };
  const baseFilename = getTrackBaseFilename(tidalTrack);
  const extension = "m4a";

  if (Platform.OS === "android") {
    const existingPublicUri = await findExistingPublicTrackUri(`${baseFilename}.${extension}`);
    if (existingPublicUri) {
      options.onProgress?.(1);
      return toLibraryTrack(enrichedTrack, existingPublicUri);
    }
  }

  await ensureDirectoryExists(TIDAL_TEMP_DOWNLOADS_DIR);
  const outputUri = getOutputUri(baseFilename, extension);
  await FileSystem.deleteAsync(outputUri, { idempotent: true });
  await downloadYouTubeAudio(stream, outputUri, options);

  const fileInfo = await FileSystem.getInfoAsync(outputUri);
  if (!fileInfo.exists || !fileInfo.size) {
    throw new Error("La descarga de YouTube llegó vacía.");
  }
  if (!(await isValidAudioFile(outputUri, extension))) {
    await FileSystem.deleteAsync(outputUri, { idempotent: true });
    throw new Error("YouTube entregó un archivo que no es audio válido.");
  }

  let persistentUri = outputUri;
  if (Platform.OS === "android") {
    let publicCopy = false;
    try {
      persistentUri = await persistInPublicDownloads(outputUri, baseFilename, extension);
      publicCopy = true;
    } catch (persistError) {
      console.error("[YouTubeAudio] Failed to persist in public folder:", persistError);
      persistentUri = await persistInPrivateDownloads(outputUri, baseFilename, extension);
    }
    await FileSystem.deleteAsync(outputUri, { idempotent: true });
    if (publicCopy) {
      try {
        await persistMetadataInPublicDownloads(enrichedTrack, baseFilename);
        if (enrichedTrack.artworkUrl) {
          await persistArtworkInPublicDownloads(enrichedTrack.artworkUrl, enrichedTrack.artist, enrichedTrack.album);
        }
      } catch (metadataError) {
        console.warn("[YouTubeAudio] Metadata sidecar failed:", metadataError);
      }
    }
  }

  options.onProgress?.(1);
  return toLibraryTrack(enrichedTrack, persistentUri);
}
