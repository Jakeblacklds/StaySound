import type { Track } from '@staysound/types/audio';
import { create } from 'zustand';
import { flyDiscTo } from '../../../motion/motionSystem';
import { useWebLibraryStore } from '../../../library/webLibraryStore';

export interface TrackMenuRequest {
  track: Track;
  /** Viewport point the menu hangs from. */
  x: number;
  y: number;
  /** What was pressed: the menu grows out of it. */
  anchor?: { x: number; y: number };
  /** The song's disc on screen, which flies to wherever the song is sent. */
  disc?: Element | null;
  /** Set when opened from inside a playlist, which adds "Quitar de esta playlist". */
  playlistId?: string;
  /** Hides "Ir al álbum" on the album's own page. */
  inAlbum?: boolean;
}

interface TrackMenuState {
  menu: TrackMenuRequest | null;
  notice: { id: number; text: string } | null;
  /** The playlist that just received a song, so its disc can react. */
  received: { id: number; playlistId: string } | null;
  open: (request: TrackMenuRequest) => void;
  close: () => void;
  notify: (text: string) => void;
}

let sequence = 0;

export const useTrackMenu = create<TrackMenuState>(set => ({
  menu: null,
  notice: null,
  received: null,
  open: menu => set({ menu }),
  close: () => set({ menu: null }),
  notify: text => set({ notice: { id: ++sequence, text } }),
}));

/** Shared by the menu and by drag and drop, so both answer the same way. */
export function addTrackWithNotice(playlistId: string, track: Track, disc?: Element | null): void {
  const { playlists, addTrackToPlaylist } = useWebLibraryStore.getState();
  const playlist = playlists.find(item => item.id === playlistId);
  if (!playlist || playlist.readonly) return;
  if (playlist.trackIds.includes(track.id)) {
    useTrackMenu.getState().notify(`Ya estaba en ${playlist.name}`);
    return;
  }
  addTrackToPlaylist(playlistId, track.id);
  useTrackMenu.getState().notify(`Añadida a ${playlist.name}`);
  const target = document.querySelector(`[data-playlist="${CSS.escape(playlistId)}"] .circ-art`);
  target?.scrollIntoView({ block: 'nearest' });
  void flyDiscTo(disc ?? null, target).then(() => {
    useTrackMenu.setState({ received: { id: ++sequence, playlistId } });
  });
}
