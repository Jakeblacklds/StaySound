import { create } from 'zustand';

interface LyricsChoiceState {
    /** Which lyric the listener picked for a track, shared by the player and the karaoke screen. */
    byTrack: Record<string, string>;
    choose: (trackId: string, optionId: string) => void;
    clear: (trackId: string) => void;
}

export const useLyricsChoiceStore = create<LyricsChoiceState>(set => ({
    byTrack: {},
    choose: (trackId, optionId) => set(state => ({ byTrack: { ...state.byTrack, [trackId]: optionId } })),
    clear: trackId => set(state => {
        if (!(trackId in state.byTrack)) return state;
        const next = { ...state.byTrack };
        delete next[trackId];
        return { byTrack: next };
    }),
}));
