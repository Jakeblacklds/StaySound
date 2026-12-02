import { requireOptionalNativeModule, type EventSubscription } from 'expo-modules-core';

export type YouTubeSearchFilter = 'songs' | 'videos';
export type YouTubeAudioQuality = 'low' | 'normal';

export type YouTubeSearchItem = {
  url: string;
  title: string;
  uploader: string;
  uploaderUrl?: string;
  durationMs: number;
};

export type YouTubeResolvedAudio = {
  url: string;
  extension: 'm4a';
  /** kbit/s. */
  bitrate: number;
  codec: string;
  /** -1 when YouTube did not say. */
  contentLength: number;
  durationMs: number;
  /** googlevideo URLs only answer to the client that asked for them. */
  userAgent: string;
};

type ProgressEvent = { operationId: string; received: number; total: number };

interface NativeYouTubeAudio {
  isAvailable(): boolean;
  search(query: string, filter: YouTubeSearchFilter, maxResults: number): Promise<YouTubeSearchItem[]>;
  resolveAudio(videoUrl: string, quality: YouTubeAudioQuality): Promise<YouTubeResolvedAudio>;
  download(operationId: string, url: string, userAgent: string, outputUri: string, contentLength: number): Promise<{ bytesWritten: number }>;
  cancel(operationId: string): void;
  addListener(event: 'onDownloadProgress', listener: (event: ProgressEvent) => void): EventSubscription;
}

const NativeModule = requireOptionalNativeModule<NativeYouTubeAudio>('YouTubeAudio');

function native(): NativeYouTubeAudio {
  if (!NativeModule) throw new Error('YouTube no está disponible en esta plataforma.');
  return NativeModule;
}

export function isYouTubeAudioAvailable(): boolean {
  return NativeModule?.isAvailable() ?? false;
}

export function searchYouTube(query: string, filter: YouTubeSearchFilter, maxResults = 10): Promise<YouTubeSearchItem[]> {
  return native().search(query, filter, maxResults);
}

export function resolveYouTubeAudio(videoUrl: string, quality: YouTubeAudioQuality): Promise<YouTubeResolvedAudio> {
  return native().resolveAudio(videoUrl, quality);
}

let nextOperation = 0;

export async function downloadYouTubeAudio(
  audio: YouTubeResolvedAudio,
  outputUri: string,
  options: { onProgress?: (fraction: number) => void; signal?: AbortSignal } = {},
): Promise<{ bytesWritten: number }> {
  const module = native();
  const operationId = `yt_${Date.now()}_${nextOperation++}`;
  const subscription = options.onProgress
    ? module.addListener('onDownloadProgress', event => {
      if (event.operationId === operationId && event.total > 0) options.onProgress?.(event.received / event.total);
    })
    : null;
  const abort = () => module.cancel(operationId);
  options.signal?.addEventListener('abort', abort);
  try {
    if (options.signal?.aborted) throw new Error('Descarga cancelada');
    return await module.download(operationId, audio.url, audio.userAgent, outputUri, audio.contentLength);
  } finally {
    subscription?.remove();
    options.signal?.removeEventListener('abort', abort);
  }
}
