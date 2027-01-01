import { confirm } from '@tauri-apps/plugin-dialog';
import type { Track } from '@staysound/types/audio';
import { useEffect, useLayoutEffect, useRef, useState, type FormEvent } from 'react';
import { createPortal } from 'react-dom';
import { isTauriDesktop } from '../../../desktop/tauriMusicLibrary';
import type { ImportedWebTrack } from '../../../library/importLocalFiles';
import { lanSendablePath } from '../../../library/lanShareTransfer';
import { useWebLibraryStore } from '../../../library/webLibraryStore';
import { flyDiscTo, leaveAsGhost } from '../../../motion/motionSystem';
import { StayIcon } from '../../../icons/StayIcon';
import { LanSendSheet } from '../../LanShareSheets';
import { CircleArt, hueFromId } from '../CircleArt';
import { addTrackWithNotice, useTrackMenu, type TrackMenuRequest } from './trackMenuStore';

interface TrackMenuHostProps {
  onOpenAlbum: (track: Track) => void;
  onOpenArtist: (track: Track) => void;
  onSearchReplacement: (track: Track) => void;
}

/** Mounted once in the desktop shell: the ⋯ / right-click menu, its notices and LAN sheet. */
export function TrackMenuHost({ onOpenAlbum, onOpenArtist, onSearchReplacement }: TrackMenuHostProps) {
  const menu = useTrackMenu(state => state.menu);
  const notice = useTrackMenu(state => state.notice);
  const [lanSend, setLanSend] = useState<{ track: Track; accent: string } | null>(null);

  const trashPending = useRef(false);

  async function trashTrack(track: Track, searchAgain: boolean) {
    if (trashPending.current) return;
    trashPending.current = true;
    const notify = useTrackMenu.getState().notify;
    try {
      const confirmed = await confirm(
        searchAgain
          ? `«${track.title}» se moverá a la Papelera y se abrirá la búsqueda en Soulseek.`
          : `«${track.title}» se quitará de la biblioteca y se moverá a la Papelera.`,
        { title: 'Mover canción a la Papelera', kind: 'warning',
          okLabel: searchAgain ? 'Mover y buscar' : 'Mover a la Papelera', cancelLabel: 'Cancelar' },
      );
      if (!confirmed) return;
      await useWebLibraryStore.getState().trashTrack(track);
      notify('Canción movida a la Papelera');
      if (searchAgain) onSearchReplacement(track);
    } catch (error) {
      notify(`No se pudo quitar la canción: ${error instanceof Error ? error.message : String(error)}`);
    } finally {
      trashPending.current = false;
    }
  }

  useEffect(() => {
    if (!notice) return;
    const timeout = window.setTimeout(() => {
      leaveAsGhost(document.querySelector<HTMLElement>('.lib-notice'), [
        { opacity: 1, translate: '0 0' }, { opacity: 0, translate: '0 18px' },
      ], 240);
      useTrackMenu.setState({ notice: null });
    }, 2200);
    return () => window.clearTimeout(timeout);
  }, [notice]);

  return createPortal(
    <>
      {menu ? (
        <TrackMenu
          key={`${menu.track.id}:${menu.x}:${menu.y}`}
          request={menu}
          onOpenAlbum={onOpenAlbum}
          onOpenArtist={onOpenArtist}
          onTrash={(track, searchAgain) => void trashTrack(track, searchAgain)}
          onSendNearby={track => {
            const accent = getComputedStyle(document.documentElement).getPropertyValue('--dyn-accent').trim();
            setLanSend({ track, accent: /^#[0-9a-f]{6}$/i.test(accent) ? accent : '#8b7cf6' });
          }}
        />
      ) : null}
      {notice ? <div className="lib-notice" role="status" key={notice.id}>{notice.text}</div> : null}
      {lanSend ? <LanSendSheet track={lanSend.track} accent={lanSend.accent} onClose={() => setLanSend(null)} /> : null}
    </>,
    document.body,
  );
}

function TrackMenu({
  request,
  onOpenAlbum,
  onOpenArtist,
  onSendNearby,
  onTrash,
}: Omit<TrackMenuHostProps, 'onSearchReplacement'> & {
  request: TrackMenuRequest;
  onSendNearby: (track: Track) => void;
  onTrash: (track: Track, searchAgain: boolean) => void;
}) {
  const { track, playlistId, inAlbum, disc } = request;
  const close = useTrackMenu(state => state.close);
  const notify = useTrackMenu(state => state.notify);
  const playlists = useWebLibraryStore(state => state.playlists);
  const tracks = useWebLibraryStore(state => state.tracks);
  const menuRef = useRef<HTMLDivElement>(null);
  const subRef = useRef<HTMLDivElement>(null);
  const [submenu, setSubmenu] = useState(false);
  const [naming, setNaming] = useState(false);
  const [name, setName] = useState('');

  const editable = playlists.filter(playlist => !playlist.readonly);
  const current = playlists.find(playlist => playlist.id === playlistId);
  // Radio and preview streams are not in the library, so they cannot join a playlist.
  const libraryTrack = tracks.get(track.id) as ImportedWebTrack | undefined;
  const inLibrary = Boolean(libraryTrack);
  const canTrash = isTauriDesktop() && Boolean(libraryTrack?.nativePath);

  // Keep both panels inside the window.
  useLayoutEffect(() => {
    const panel = menuRef.current;
    if (!panel) return;
    const { offsetWidth: width, offsetHeight: height } = panel;
    panel.style.left = `${Math.max(8, Math.min(request.x, window.innerWidth - width - 8))}px`;
    panel.style.top = `${Math.max(8, Math.min(request.y, window.innerHeight - height - 8))}px`;
    const anchor = request.anchor ?? { x: request.x, y: request.y };
    panel.style.transformOrigin = `${anchor.x - parseFloat(panel.style.left)}px ${anchor.y - parseFloat(panel.style.top)}px`;
    panel.querySelector<HTMLButtonElement>('button')?.focus({ preventScroll: true });
  }, [request.x, request.y, request.anchor]);

  // Closing retraces the opening: back toward the thing that was pressed.
  useLayoutEffect(() => {
    const panels = [menuRef, subRef];
    return () => {
      for (const ref of panels) {
        leaveAsGhost(ref.current, [{ opacity: 1, scale: '1' }, { opacity: 0, scale: '.94' }]);
      }
    };
  }, []);

  useLayoutEffect(() => {
    const panel = subRef.current;
    const parent = menuRef.current;
    const anchor = parent?.querySelector<HTMLElement>('[data-submenu]');
    if (!panel || !parent || !anchor) return;
    const box = parent.getBoundingClientRect();
    const fitsRight = box.right + panel.offsetWidth + 14 <= window.innerWidth;
    panel.style.left = `${fitsRight ? box.right + 6 : box.left - panel.offsetWidth - 6}px`;
    panel.style.transformOrigin = `${fitsRight ? 'left' : 'right'} ${24}px`;
    panel.style.top = `${Math.max(8, Math.min(
      anchor.getBoundingClientRect().top - 8,
      window.innerHeight - panel.offsetHeight - 8,
    ))}px`;
  }, [submenu, naming, editable.length]);

  // Captured on window so the menu owns the arrows and Escape before the player shortcuts.
  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    const keydown = (event: KeyboardEvent) => {
      const typing = (event.target as HTMLElement).tagName === 'INPUT';
      if (event.key === 'Tab') { close(); return; }
      event.stopPropagation();
      if (event.key === 'Escape') { event.preventDefault(); close(); return; }
      if (typing) return;
      const panel = subRef.current?.contains(document.activeElement) ? subRef.current : menuRef.current;
      const items = Array.from(panel?.querySelectorAll<HTMLButtonElement>('button:not(:disabled)') ?? []);
      const index = items.indexOf(document.activeElement as HTMLButtonElement);
      if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
        event.preventDefault();
        const step = event.key === 'ArrowDown' ? 1 : -1;
        items[(index + step + items.length) % items.length]?.focus();
      } else if (event.key === 'ArrowRight' && (document.activeElement as HTMLElement)?.dataset.submenu !== undefined) {
        event.preventDefault();
        setSubmenu(true);
        window.requestAnimationFrame(() => subRef.current?.querySelector<HTMLButtonElement>('button')?.focus());
      } else if (event.key === 'ArrowLeft' && panel === subRef.current) {
        event.preventDefault();
        setSubmenu(false);
        menuRef.current?.querySelector<HTMLButtonElement>('[data-submenu]')?.focus();
      }
    };
    window.addEventListener('keydown', keydown, true);
    window.addEventListener('resize', close);
    return () => {
      window.removeEventListener('keydown', keydown, true);
      window.removeEventListener('resize', close);
      previous?.focus?.({ preventScroll: true });
    };
  }, [close]);

  function run(action: () => void) {
    close();
    action();
  }

  function createWithTrack(event: FormEvent) {
    event.preventDefault();
    const playlist = useWebLibraryStore.getState().createPlaylist(name);
    if (!playlist) return;
    // The new playlist's disc has to be on screen before the song can fly to it.
    run(() => window.requestAnimationFrame(() => addTrackWithNotice(playlist.id, track, disc)));
  }

  function sendToQueue(where: 'next' | 'last') {
    useWebLibraryStore.getState().enqueue(track, where);
    notify(where === 'next' ? `${track.title} sonará después` : 'Añadida a la cola');
    void flyDiscTo(disc ?? null, document.querySelector('.circ-pb-utilidades [aria-label="Cola"]'));
  }

  return (
    <>
      <div className="lib-menu-scrim" onPointerDown={close} onContextMenu={event => { event.preventDefault(); close(); }} />
      <div ref={menuRef} className={canTrash ? 'lib-menu lib-menu-local' : 'lib-menu'} role="menu" aria-label={`Opciones de ${track.title}`}>
        <MenuItem icon="next" label="Reproducir siguiente" onHover={() => setSubmenu(false)}
          onClick={() => run(() => sendToQueue('next'))} />
        <MenuItem icon="queue" label="Añadir a la cola" onHover={() => setSubmenu(false)}
          onClick={() => run(() => sendToQueue('last'))} />
        {inLibrary ? (
          <button type="button" role="menuitem" data-submenu="" aria-haspopup="menu" aria-expanded={submenu}
            className={submenu ? 'hot' : ''} onPointerEnter={() => setSubmenu(true)} onClick={() => setSubmenu(true)}>
            <StayIcon name="playlist-add" size={20} />
            <span>Añadir a playlist</span>
            <span className="tail"><StayIcon name="forward" size={16} /></span>
          </button>
        ) : null}
        <hr />
        {inLibrary && !inAlbum ? (
          <MenuItem icon="disc" label="Ir al álbum" onHover={() => setSubmenu(false)} onClick={() => run(() => onOpenAlbum(track))} />
        ) : null}
        {inLibrary ? (
          <MenuItem icon="artist" label="Ir al artista" onHover={() => setSubmenu(false)} onClick={() => run(() => onOpenArtist(track))} />
        ) : null}
        {isTauriDesktop() && lanSendablePath(track) ? (
          <MenuItem icon="phone" label="Pasar a un teléfono" onHover={() => setSubmenu(false)} onClick={() => run(() => onSendNearby(track))} />
        ) : null}
        {current && !current.readonly && current.trackIds.includes(track.id) ? (
          <>
            <hr />
            <MenuItem icon="close" label="Quitar de esta playlist" onHover={() => setSubmenu(false)}
              onClick={() => run(() => {
                useWebLibraryStore.getState().removeTrackFromPlaylist(current.id, track.id);
                notify(`Quitada de ${current.name}`);
              })} />
          </>
        ) : null}
        {canTrash && libraryTrack ? (
          <>
            <hr />
            <MenuItem icon="trash" label="Mover a la Papelera" onHover={() => setSubmenu(false)}
              onClick={() => run(() => onTrash(libraryTrack, false))} />
            <MenuItem icon="search" label="Borrar y buscar en Soulseek" onHover={() => setSubmenu(false)}
              onClick={() => run(() => onTrash(libraryTrack, true))} />
          </>
        ) : null}
      </div>
      {submenu ? (
        <div ref={subRef} className="lib-menu sub" role="menu" aria-label="Playlists">
          {naming ? (
            <form onSubmit={createWithTrack}>
              <input autoFocus value={name} onChange={event => setName(event.target.value)}
                placeholder="Nombre" aria-label="Nombre de la nueva playlist" />
            </form>
          ) : (
            <MenuItem icon="add" label="Nueva playlist…" onClick={() => setNaming(true)} />
          )}
          {editable.length > 0 ? <hr /> : null}
          <div className="lib-menu-scroll">
            {editable.map(playlist => {
              const cover = playlist.trackIds.map(id => tracks.get(id)).find(item => item?.artwork)?.artwork;
              const added = playlist.trackIds.includes(track.id);
              return (
                <button key={playlist.id} type="button" role="menuitem" onClick={() => run(() => addTrackWithNotice(playlist.id, track, disc))}>
                  <CircleArt size={26} src={cover} hue={hueFromId(playlist.id)} />
                  <span>{playlist.name}</span>
                  {added ? <span className="tail"><StayIcon name="check" size={16} /></span> : null}
                </button>
              );
            })}
          </div>
        </div>
      ) : null}
    </>
  );
}

function MenuItem({ icon, label, onClick, onHover }: { icon: string; label: string; onClick: () => void; onHover?: () => void }) {
  return (
    <button type="button" role="menuitem" onClick={onClick} onPointerEnter={onHover}>
      <StayIcon name={icon} size={20} />
      <span>{label}</span>
    </button>
  );
}
