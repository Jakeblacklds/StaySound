import { create } from 'zustand';

/** What the navigation column shows while songs are on their way. */
export const useDownloadsStatus = create<{ active: number; progress: number }>(() => ({ active: 0, progress: 0 }));
