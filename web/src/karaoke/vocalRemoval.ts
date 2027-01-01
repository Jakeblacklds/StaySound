/**
 * Taking the voice out of a song, as background work the karaoke never waits
 * for. A job belongs to the app and not to the karaoke screen: closing it, or
 * moving on to another song, lets the separation finish and keeps the result.
 */
import { useSyncExternalStore } from 'react';
import {
  getKaraokeCapabilities,
  installDemucsRuntime,
  listenToKaraokeProgress,
  prepareKaraokeStems,
  type KaraokeProgress,
  type KaraokeStems,
} from './karaokeDesktop';

export type VocalRemovalJob =
  | { status: 'idle' }
  | { status: 'running'; progress: number }
  | { status: 'ready'; stems: KaraokeStems }
  | { status: 'failed'; reason: string };

export interface VocalRemovalBackend {
  ready: () => Promise<boolean>;
  install: () => Promise<unknown>;
  separate: (path: string) => Promise<KaraokeStems>;
  listen: (listener: (progress: KaraokeProgress) => void) => Promise<() => void>;
}

const desktopBackend: VocalRemovalBackend = {
  ready: async () => (await getKaraokeCapabilities()).demucsReady,
  install: installDemucsRuntime,
  separate: prepareKaraokeStems,
  listen: listenToKaraokeProgress,
};

const IDLE: VocalRemovalJob = { status: 'idle' };
/** Share of the bar the one-time engine install takes, when it is needed. */
const INSTALL_SHARE = 0.4;

export class VocalRemoval {
  private jobs = new Map<string, VocalRemovalJob>();

  private listeners = new Set<() => void>();

  /** One song at a time: the separation already uses the whole GPU. */
  private queue: Promise<unknown> = Promise.resolve();

  constructor(private backend: VocalRemovalBackend = desktopBackend) {}

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  get = (path: string | null): VocalRemovalJob => (path && this.jobs.get(path)) || IDLE;

  private set(path: string, job: VocalRemovalJob): void {
    this.jobs.set(path, job);
    for (const listener of this.listeners) listener();
  }

  /** Starts the job, or joins the one already running for this file. */
  start(path: string): void {
    if (this.get(path).status === 'running') return;
    this.set(path, { status: 'running', progress: 0 });
    this.queue = this.queue.then(() => this.run(path));
  }

  private async run(path: string): Promise<void> {
    let unlisten: (() => void) | null = null;
    let base = 0;
    try {
      // Other features report through the same channel, so only the stages this
      // job goes through count.
      unlisten = await this.backend.listen(event => {
        const job = this.get(path);
        if (job.status !== 'running') return;
        const share = event.stage === 'runtime' && base === 0
          ? event.progress * INSTALL_SHARE
          : event.stage === 'separation' ? base + event.progress * (1 - base) : 0;
        const progress = Math.max(job.progress, Math.min(0.99, share || 0));
        if (progress !== job.progress) this.set(path, { status: 'running', progress });
      });
      if (!await this.backend.ready()) {
        await this.backend.install();
        base = INSTALL_SHARE;
      }
      this.set(path, { status: 'ready', stems: await this.backend.separate(path) });
    } catch (reason) {
      this.set(path, {
        status: 'failed',
        reason: reason instanceof Error ? reason.message : String(reason),
      });
    } finally {
      unlisten?.();
    }
  }
}

export const vocalRemoval = new VocalRemoval();

export function useVocalRemoval(path: string | null): VocalRemovalJob {
  return useSyncExternalStore(vocalRemoval.subscribe, () => vocalRemoval.get(path));
}
