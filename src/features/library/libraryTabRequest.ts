import { create } from 'zustand';

export type LibraryTab = 'songs' | 'albums' | 'artists';

/** One-shot "open the library on this tab" request (Home's Álbumes/Artistas shortcuts). */
export const useLibraryTabRequest = create<{ value: string; request: (tab: LibraryTab) => void }>((set) => ({
    value: '',
    request: (tab) => set({ value: `${tab}#${Date.now()}` }),
}));
