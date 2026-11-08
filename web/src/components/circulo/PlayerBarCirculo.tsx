import { type CSSProperties, useRef } from 'react';
import type { Playlist, Track } from '@staysound/types/audio';
import { formatDuration } from '@staysound/services/metadataService';
import {
  NextIcon,
  PlayPauseIcon,
  PlaylistIcon,
  PreviousIcon,
  QueueIcon,
  RepeatIcon,
  RepeatOneIcon,
  ShuffleIcon,
  SyncIcon,
  VolumeHighIcon,
  VolumeLowIcon,
  VolumeMuteIcon,
} from '../icons';
import { CircleArt, hueFromId } from './CircleArt';
import { Waveform } from './Waveform';
import { QualityChip } from './QualityChip';
import { formatQualitySpecs } from '../../library/formatQuality';
import { useTrackWaveform } from '../../hooks/useTrackWaveform';
import { isTauriDesktop } from '../../desktop/tauriMusicLibrary';
import { DiscFx, StageLights } from '../../effects/PlayerEffectLayers';
import { usePlayerEffect } from '../../effects/playerEffects';
import { StayIcon } from '../../icons/StayIcon';

interface PlayerBarCirculoProps {
  currentTrack: Track | null;
  isPlaying: boolean;
  position: number;
  duration: number;
  repeatMode: 'off' | 'all' | 'one';
  shuffleEnabled: boolean;
  volume: number;
  onVolume: (volume: number) => void;
  onToggle: () => void;
  onNext: () => void;
  onPrevious: () => void;
  onSeek: (position: number) => void;
  onRepeat: () => void;
  onShuffle: () => void;
  onOpenFullPlayer: () => void;
  onOpenQueue: () => void;
  onStartRadio: () => void;
  isRadioLoading?: boolean;
  queueOpen: boolean;
  playlists: Playlist[];
  onAddToPlaylist?: (playlistId: string, trackId: string) => void;
  /** The full player is covering the app, so the bar drops what it duplicates. */
  fullPlayerOpen: boolean;
  /** Desktop, a file a phone can play: pass it to a phone on the Wi‑Fi. */
  onSendNearby?: () => void;
}

/** Círculo's persistent 150px black player bar: obra (art + copy) / transporte (shuffle-prev-
    PLAY-next-repeat over the waveform) / utilidades (quality · letras · radio · cola). Ported
    from the design kit's PlayerBarCirculo.jsx, using the app's real audio state and its real
    getDynamicPalette-driven --dyn-accent instead of the mock's per-album hue.

    With the full player open the bar sheds everything that screen already shows —
    the disc, the title/artist/format, "Letras" (which would reopen what is open)
    and "Cola" (the overlay carries its own) — and centres on playback alone. */
export function PlayerBarCirculo({
  currentTrack,
  isPlaying,
  position,
  duration,
  repeatMode,
  shuffleEnabled,
  volume,
  onVolume,
  onToggle,
  onNext,
  onPrevious,
  onSeek,
  onRepeat,
  onShuffle,
  onOpenFullPlayer,
  onOpenQueue,
  onStartRadio,
  isRadioLoading = false,
  queueOpen,
  playlists,
  onAddToPlaylist,
  fullPlayerOpen,
  onSendNearby,
}: PlayerBarCirculoProps) {
  const { waveform, analysing } = useTrackWaveform(currentTrack);
  const discRef = useRef<HTMLSpanElement | null>(null);
  const playerEffect = usePlayerEffect();
  if (!currentTrack) return null;

  // The player's ambience, at the size of the bar's disc. With the full player
  // open the disc is gone from here, and the theme is playing up there.
  const effect = isTauriDesktop() && !fullPlayerOpen ? playerEffect : null;

  const quality = formatQualitySpecs(currentTrack);
  const hue = hueFromId(currentTrack.albumId ?? currentTrack.album ?? currentTrack.id);
  const positionSeconds = position / 1000;
  const durationSeconds = duration / 1000;
  const volumePercent = Math.round(Math.max(0, Math.min(1, volume)) * 100);
  const VolumeIcon = volume === 0 ? VolumeMuteIcon : volume < 0.5 ? VolumeLowIcon : VolumeHighIcon;
  const availablePlaylists = playlists.filter(
    playlist => !playlist.readonly && !playlist.trackIds.includes(currentTrack.id),
  );
  const hasPlaylistAction = playlists.length > 0 && Boolean(onAddToPlaylist);

  const volumeControl = (
    <div className="circ-pb-volume">
      <button
        type="button"
        aria-label={volume > 0 ? 'Silenciar' : 'Activar sonido'}
        onClick={() => onVolume(volume > 0 ? 0 : 0.9)}
      >
        <VolumeIcon size={20} />
      </button>
      <input
        type="range"
        min={0}
        max={100}
        step={1}
        value={volumePercent}
        onChange={event => onVolume(event.currentTarget.valueAsNumber / 100)}
        aria-label="Volumen"
        style={{ '--val': `${volumePercent}%` } as CSSProperties}
      />
    </div>
  );

  return (
    <footer className={`circ-player-bar ${fullPlayerOpen ? 'is-immersive' : ''}`}>
      {/* With the full player open the disc and copy are on screen above, so
          this zone holds the volume instead: it balances Radio and Playlist on
          the right, which is what lets the transport sit on the window's
          centre rather than on the centre of what the utilities leave over. */}
      {fullPlayerOpen ? (
        <div className="circ-pb-lado">{volumeControl}</div>
      ) : (
        <div className="circ-pb-obra" onClick={onOpenFullPlayer} role="button" tabIndex={0}
          onKeyDown={event => { if (event.key === 'Enter') onOpenFullPlayer(); }}>
          <span ref={discRef} className="circ-pb-art-wrap">
            <CircleArt key={`art-${currentTrack.id}`} size={64} src={currentTrack.artwork} hue={hue} className="circ-pb-art" />
            {effect === 'psicodelia' ? <DiscFx mode="matrix" isPlaying={isPlaying} motionKey={currentTrack.id} compact /> : null}
            {effect === 'waveform' ? <DiscFx mode="ring" isPlaying={isPlaying} motionKey={currentTrack.id} compact /> : null}
            {effect === 'refraccion' ? (
              <DiscFx mode="glass" isPlaying={isPlaying} motionKey={currentTrack.id} artworkSrc={currentTrack.artwork} compact />
            ) : null}
          </span>
          <span className="circ-pb-copy" key={`copy-${currentTrack.id}`}>
            <strong>{currentTrack.title}</strong>
            <small>{currentTrack.artist}</small>
            {/* The format sits with the track it describes (as on Home and the detail
                views) rather than in the utilities zone — that zone has to carry four
                actions plus volume, and the stacked chip was wrapping into the scrubber. */}
            <QualityChip quality={quality} />
          </span>
        </div>
      )}

      <div className="circ-pb-transporte">
        <div className="circ-pb-controls">
          <button type="button" aria-label="Aleatorio" className={shuffleEnabled ? 'active' : ''} onClick={onShuffle}>
            <ShuffleIcon size={20} />
          </button>
          <button type="button" aria-label="Anterior" onClick={onPrevious}>
            <PreviousIcon size={22} />
          </button>
          <button type="button" aria-label={isPlaying ? 'Pausar' : 'Reproducir'} className="circ-pb-play" onClick={onToggle}>
            <PlayPauseIcon playing={isPlaying} size={24} />
          </button>
          <button type="button" aria-label="Siguiente" onClick={onNext}>
            <NextIcon size={22} />
          </button>
          <button type="button" aria-label="Repetir" className={repeatMode !== 'off' ? 'active' : ''} onClick={onRepeat}>
            {repeatMode === 'one' ? <RepeatOneIcon size={20} /> : <RepeatIcon size={20} />}
          </button>
        </div>
        <div className="circ-pb-scrub">
          <span>{formatDuration(position)}</span>
          <Waveform
            value={positionSeconds}
            max={Math.max(durationSeconds, 1)}
            waveform={waveform}
            analysing={analysing}
            isPlaying={isPlaying}
            seed={currentTrack.duration}
            onSeek={value => onSeek(value * 1000)}
          />
          <span>{formatDuration(duration)}</span>
        </div>
      </div>

      <div className="circ-pb-utilidades">
        {/* No "Letras" button: it only ever opened the full player, which is what
            the artwork and copy to the left already do — and once that player is
            open it pointed at the screen you were looking at.
            Labels sit in their own span so narrow windows can drop to icon-only
            without losing the accessible name. */}
        <button type="button" className={`circ-pb-utility ${isRadioLoading ? 'busy' : ''}`} onClick={onStartRadio} disabled={isRadioLoading} aria-label="Radio">
          <SyncIcon size={22} />
          <span className="circ-pb-utility-label">Radio</span>
        </button>
        {onSendNearby ? (
          <button type="button" className="circ-pb-utility" onClick={onSendNearby} aria-label={`Pasar ${currentTrack.title} a un teléfono`} title="Pasar a un teléfono en tu Wi‑Fi">
            <StayIcon name="phone" size={22} />
            <span className="circ-pb-utility-label">Pasar</span>
          </button>
        ) : null}
        {/* A divider separates two things; in the immersive bar volume has moved
            left, so nothing may follow the last utility. */}
        {hasPlaylistAction || !fullPlayerOpen ? <span className="circ-pb-divider" /> : null}
        {playlists.length > 0 && onAddToPlaylist ? (
          <>
            {/* A native <select> under an invisible overlay: the chrome matches the
                buttons beside it, and picking a playlist gets the platform's own
                menu instead of a popover with its own focus and dismiss rules. */}
            <label
              className={`circ-pb-utility circ-pb-playlist ${availablePlaylists.length === 0 ? 'busy' : ''}`}
            >
              <PlaylistIcon size={22} />
              <span className="circ-pb-utility-label">Playlist</span>
              <select
                value=""
                disabled={availablePlaylists.length === 0}
                onChange={event => onAddToPlaylist(event.currentTarget.value, currentTrack.id)}
                aria-label={`Agregar ${currentTrack.title} a playlist`}
              >
                <option value="">
                  {availablePlaylists.length > 0 ? 'Agregar a playlist' : 'Ya está en tus playlists'}
                </option>
                {availablePlaylists.map(playlist => (
                  <option key={playlist.id} value={playlist.id}>{playlist.name}</option>
                ))}
              </select>
            </label>
            {fullPlayerOpen ? null : <span className="circ-pb-divider" />}
          </>
        ) : null}
        {fullPlayerOpen ? null : (
          <>
            <button type="button" className={`circ-pb-utility ${queueOpen ? 'active' : ''}`} onClick={onOpenQueue} aria-label="Cola">
              <QueueIcon size={22} />
              <span className="circ-pb-utility-label">Cola</span>
            </button>
            <span className="circ-pb-divider" />
          </>
        )}
        {fullPlayerOpen ? null : volumeControl}
      </div>
      {/* Last, so the three zones keep their places in the bar's reveal stagger. */}
      {effect === 'escenario' ? (
        <StageLights anchorRef={discRef} isPlaying={isPlaying} motionKey={currentTrack.id} compact />
      ) : null}
    </footer>
  );
}
