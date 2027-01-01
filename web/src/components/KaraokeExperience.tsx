import type { Track } from '@staysound/types/audio';
import { CSSProperties, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { webAudioEngine } from '../audio/webAudioEngine';
import { getDynamicPalette, paletteToCssVars, type WebDynamicPalette } from '../library/dynamicColors';
import {
  classifyKaraokeGenre,
  getKaraokeTrackPath,
  type KaraokeGenre,
  type KaraokeStems,
} from '../karaoke/karaokeDesktop';
import {
  fetchKaraokeLyrics,
  getStoredLyricsTimingOffset,
  setStoredLyricsTimingOffset,
  type KaraokeStanza,
} from '../karaoke/karaokeLyrics';
import { KaraokeMixer, type KaraokePlaybackMode } from '../karaoke/KaraokeMixer';
import { OriginalSpectrum, type KaraokeSpectrumSource } from '../karaoke/karaokeSpectrum';
import {
  KARAOKE_SCENE_LABELS,
  getAutoKaraokeScene,
  getStoredKaraokeScene,
  nextKaraokeScene,
  pickKaraokeScene,
  setAutoKaraokeScene,
  setStoredKaraokeScene,
  type KaraokeScene,
} from '../karaoke/karaokeScenes';
import { leadTimes, lyricFlowAt, lyricRoles, type LyricFlow, type LyricRole } from '../karaoke/lyricFlow';
import { SmoothClock } from '../karaoke/smoothClock';
import { loadSongShape, type SongShape } from '../karaoke/songShape';
import { isStageFullscreen, releaseStageFullscreen, setStageFullscreen } from '../karaoke/stageFullscreen';
import { useVocalRemoval, vocalRemoval } from '../karaoke/vocalRemoval';
import type { LyricBox } from '../karaoke/world/worldRenderer';
import type { VoiceSpot } from './KaraokeLineView';
import { KaraokeLyricStage } from './KaraokeLyricStage';
import { KaraokeWorldStage } from './KaraokeWorldStage';
import {
  ChevronLeftIcon,
  ChevronRightIcon,
  CloseIcon,
  FullscreenIcon,
  PlayPauseIcon,
  SeekBackIcon,
  SeekForwardIcon,
} from './icons';

interface KaraokeExperienceProps {
  /** The song the app is playing. Mount one instance per song. */
  track: Track;
  duration: number;
  volume: number;
  /** `handoff` is null when the song never left the app's own player. */
  onExit: (handoff: { position: number; resume: boolean } | null) => void;
}

const EMPTY_PALETTE: WebDynamicPalette = {
  background: '#080b12',
  backgroundAlt: '#111827',
  primary: '#8ce8ff',
  secondary: '#d6a8ff',
  accent: '#ffe48f',
  text: '#f8fbff',
  muted: 'rgba(248,251,255,.62)',
  gradient: 'linear-gradient(145deg, #080b12, #111827)',
};

/** Longest the scenery waits for the analysis before it picks with what it has. */
const SCENE_WAIT_MS = 3_000;
/** The slider moves in steps too small to see at its size. */
const SLIDER_STEP_MS = 120;
/** Both versions overlap this long, so the switch has no hole in it. */
const VERSION_OVERLAP_MS = 90;
/** How long the scene name stays readable after a swap. */
const SCENE_NAME_HOLD_MS = 1_800;
/** With nobody touching it, everything but the show steps out of the picture. */
const IDLE_MS = 2_600;
/** The song's name stays this long over the intro, like a video's credits. */
const TITLE_MS = 9_000;
/** Keep in step with `.karaoke-experience.is-leaving`. */
const LEAVE_MS = 240;

function clamp(value: number, min = 0, max = 1): number {
  return Math.max(min, Math.min(max, value));
}

/** What the lyric is doing. Replaced only when something on stage changes. */
interface Show {
  solo: LyricFlow['solo'];
  roles: Array<{ index: number; role: LyricRole }>;
  title: boolean;
}

const EMPTY_SHOW: Show = { solo: null, roles: [], title: false };

function wait(ms: number): Promise<null> {
  return new Promise(resolve => { window.setTimeout(() => resolve(null), ms); });
}

function originalIsRunning(): boolean {
  const audio = webAudioEngine.getAudioElement();
  return !audio.paused && audio.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA;
}

export function KaraokeExperience({ track, duration, volume, onExit }: KaraokeExperienceProps) {
  const rootRef = useRef<HTMLDivElement | null>(null);
  const mixerRef = useRef<KaraokeMixer | null>(null);
  const modeRef = useRef<KaraokePlaybackMode>('original');
  const aliveRef = useRef(true);
  const volumeRef = useRef(volume);
  volumeRef.current = volume;
  const nativePath = useMemo(() => getKaraokeTrackPath(track), [track]);
  const removal = useVocalRemoval(nativePath);
  /** The singer asked for the version without voice and has not changed their mind. */
  const [wantsInstrumental, setWantsInstrumental] = useState(false);
  const [switchError, setSwitchError] = useState('');
  const [genre, setGenre] = useState<KaraokeGenre>('pop');
  const [palette, setPalette] = useState<WebDynamicPalette>(EMPTY_PALETTE);
  /** Null while the lyric is still being looked up. */
  const [stanzas, setStanzas] = useState<KaraokeStanza[] | null>(null);
  const [karaokeDuration, setKaraokeDuration] = useState(duration);
  const durationRef = useRef(karaokeDuration);
  durationRef.current = karaokeDuration;
  const [isPlaying, setIsPlaying] = useState(() => webAudioEngine.getState().isPlaying);
  const [playbackMode, setPlaybackMode] = useState<KaraokePlaybackMode>('original');
  const [lyricsTimingOffsetMs, setLyricsTimingOffsetMs] = useState(
    () => getStoredLyricsTimingOffset(track),
  );
  const [show, setShow] = useState(EMPTY_SHOW);
  const [idle, setIdle] = useState(false);
  const [leaving, setLeaving] = useState(false);
  const [fullscreen, setFullscreen] = useState(false);
  const timelineRef = useRef<HTMLInputElement | null>(null);
  const runwayRef = useRef<HTMLDivElement | null>(null);
  const voiceRef = useRef<VoiceSpot>({ x: 0, y: 0, level: 0, held: null });
  const lyricBoxRef = useRef<LyricBox>({ x: 0.5, y: 0.5, halfWidth: 0.3, halfHeight: 0.15, presence: 0 });
  const songShapeRef = useRef<SongShape | null>(null);
  /** Null until something chose it; the lyric does not wait for the scenery. */
  const [autoScene, setAutoScene] = useState<KaraokeScene | null>(() => getAutoKaraokeScene(track));
  const [sceneOverride, setSceneOverride] = useState<KaraokeScene | null>(
    () => getStoredKaraokeScene(track),
  );
  const [sceneNameVisible, setSceneNameVisible] = useState(false);
  const originalSpectrum = useMemo(() => new OriginalSpectrum(), []);
  const spectrum: KaraokeSpectrumSource = playbackMode === 'instrumental' && mixerRef.current
    ? mixerRef.current
    : originalSpectrum;

  const clockRef = useRef(new SmoothClock());
  const offsetRef = useRef(lyricsTimingOffsetMs);
  offsetRef.current = lyricsTimingOffsetMs;
  const readSongTime = useRef(() => {
    const mixer = mixerRef.current;
    return modeRef.current === 'instrumental' && mixer
      ? clockRef.current.read(mixer.getPosition(), mixer.isPlaying, performance.now())
      : clockRef.current.read(webAudioEngine.getCurrentTime() * 1_000, originalIsRunning(), performance.now());
  });
  const readLyricTime = useRef(() => readSongTime.current() + offsetRef.current);
  const lyricLines = useMemo(
    () => (stanzas ?? [])
      .flatMap(stanza => stanza.lines)
      .sort((left, right) => left.begin - right.begin),
    [stanzas],
  );
  const leads = useMemo(() => leadTimes(lyricLines), [lyricLines]);

  useEffect(() => {
    aliveRef.current = true;
    const controller = new AbortController();
    let alive = true;
    void getDynamicPalette(track).then(next => { if (alive) setPalette(next); });
    void fetchKaraokeLyrics(track, duration, controller.signal)
      .catch(() => [])
      .then(next => { if (alive) setStanzas(next); });

    // The room lights up when it knows the song; a scene chosen before opens
    // at once and is never swapped halfway through.
    const shape = loadSongShape(track);
    void shape.then(next => { if (alive) songShapeRef.current = next; });
    const direction = classifyKaraokeGenre(track).catch(() => null);
    void Promise.all([
      Promise.race([shape, wait(SCENE_WAIT_MS)]),
      Promise.race([direction, wait(SCENE_WAIT_MS)]),
    ]).then(([song, plan]) => {
      if (!alive) return;
      if (plan) setGenre(plan.genre);
      const scene = pickKaraokeScene({
        profile: song?.profile ?? null,
        genre: plan?.genre ?? 'pop',
        visualPlan: plan?.visualPlan,
      });
      setAutoScene(current => current ?? scene);
      if (song && plan) setAutoKaraokeScene(track, scene);
    });
    return () => {
      alive = false;
      aliveRef.current = false;
      controller.abort();
      mixerRef.current?.destroy();
      mixerRef.current = null;
    };
    // One instance per song: the parent remounts it when the track changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => { mixerRef.current?.setMasterVolume(volume); }, [volume]);

  useEffect(() => {
    let frame = 0;
    let slider = -Infinity;
    let staged = '';
    const follow = () => {
      frame = requestAnimationFrame(follow);
      const time = readSongTime.current();
      const total = durationRef.current;
      const timeline = timelineRef.current;
      if (timeline && Math.abs(time - slider) >= SLIDER_STEP_MS) {
        slider = time;
        timeline.value = String(Math.min(time, total));
        timeline.style.setProperty('--val', `${(total > 0 ? clamp(time / total) : 0) * 100}%`);
      }

      // Only a change of line, or the start or end of a silence, reaches React.
      const lyricTime = readLyricTime.current();
      const flow = lyricFlowAt(lyricLines, leads, lyricTime, total);
      const roles = lyricRoles(lyricLines, flow, lyricTime);
      const title = flow.solo === 'outro' || (flow.solo === 'intro' && lyricTime < TITLE_MS);
      const next = `${flow.solo}|${title}|${roles.map(({ index, role }) => `${index}${role}`).join()}`;
      if (next !== staged) {
        staged = next;
        setShow({ solo: flow.solo, roles, title });
      }
      runwayRef.current?.style.setProperty('--interlude-progress', flow.soloProgress.toFixed(4));

      const mixer = mixerRef.current;
      const instrumental = modeRef.current === 'instrumental' && mixer;
      // Media keys drive the app's player; without the voice they mean this one.
      if (instrumental && !webAudioEngine.getAudioElement().paused
        && webAudioEngine.getState().currentTrack?.id === track.id) {
        webAudioEngine.pause();
        clockRef.current.reset();
        void Promise.resolve(mixer.toggle()).catch(() => undefined);
      }
      setIsPlaying(instrumental ? mixer.isPlaying : !webAudioEngine.getAudioElement().paused);
      const length = instrumental ? mixer.getDuration() : webAudioEngine.getState().duration;
      if (length > 0) setKaraokeDuration(length);
    };
    frame = requestAnimationFrame(follow);
    return () => cancelAnimationFrame(frame);
  }, [leads, lyricLines, track.id]);

  const changeVersion = useCallback((mode: KaraokePlaybackMode) => {
    modeRef.current = mode;
    clockRef.current.reset();
    setPlaybackMode(mode);
  }, []);

  /** Brings the separated tracks in under the song, then lets go of the song. */
  const enterInstrumental = useCallback(async (stems: KaraokeStems) => {
    const mixer = mixerRef.current ?? new KaraokeMixer();
    try {
      if (!mixerRef.current) {
        mixer.setMasterVolume(0);
        await mixer.load(stems, webAudioEngine.getCurrentTime() * 1_000);
        if (!aliveRef.current) {
          mixer.destroy();
          return;
        }
        mixerRef.current = mixer;
        mixer.onEnded(() => {
          const { queueIndex, queue } = webAudioEngine.getState();
          if (queue[queueIndex + 1]) webAudioEngine.playAtIndex(queueIndex + 1);
        });
      }
      mixer.setMasterVolume(0);
      mixer.seek(webAudioEngine.getCurrentTime() * 1_000);
      const audio = webAudioEngine.getAudioElement();
      if (!audio.paused) {
        await mixer.play();
        // Starting takes a moment; line up again while it is still silent.
        mixer.seek(webAudioEngine.getCurrentTime() * 1_000);
        await wait(VERSION_OVERLAP_MS);
      }
      if (!aliveRef.current) return;
      if (audio.paused) mixer.pause();
      webAudioEngine.pause();
      mixer.setMasterVolume(volumeRef.current);
      changeVersion('instrumental');
    } catch (reason) {
      if (mixerRef.current !== mixer) mixer.destroy();
      else mixer.pause();
      if (!aliveRef.current) return;
      setWantsInstrumental(false);
      setSwitchError(reason instanceof Error ? reason.message : String(reason));
    }
  }, [changeVersion]);

  // The switch happens by itself when the background work is done.
  const switchingRef = useRef(false);
  useEffect(() => {
    if (!wantsInstrumental || playbackMode === 'instrumental' || switchingRef.current) return;
    if (removal.status === 'failed') {
      setWantsInstrumental(false);
      setSwitchError(removal.reason);
    } else if (removal.status === 'ready') {
      switchingRef.current = true;
      void enterInstrumental(removal.stems).finally(() => { switchingRef.current = false; });
    }
  }, [enterInstrumental, playbackMode, removal, wantsInstrumental]);

  const chooseInstrumental = () => {
    if (!nativePath || playbackMode === 'instrumental') return;
    // After a failure the tracks may be missing on disk, so ask for them again.
    if (removal.status !== 'ready' || switchError) vocalRemoval.start(nativePath);
    setSwitchError('');
    setWantsInstrumental(true);
  };

  const chooseOriginal = () => {
    setWantsInstrumental(false);
    const mixer = mixerRef.current;
    if (playbackMode === 'original' || !mixer) return;
    const resume = mixer.isPlaying;
    webAudioEngine.seek(mixer.getPosition());
    mixer.pause();
    changeVersion('original');
    if (resume) void webAudioEngine.play();
  };

  const handleToggle = useCallback(() => {
    const mixer = mixerRef.current;
    if (modeRef.current === 'instrumental' && mixer) {
      clockRef.current.reset();
      void Promise.resolve(mixer.toggle()).catch(() => undefined);
    } else {
      webAudioEngine.toggle();
    }
  }, []);

  const handleSeek = (nextPosition: number) => {
    const target = Math.max(0, Math.min(karaokeDuration, nextPosition));
    if (playbackMode === 'instrumental') mixerRef.current?.seek(target);
    else webAudioEngine.seek(target);
    clockRef.current.reset();
  };

  // The show fades before the app comes back. If the song changes meanwhile,
  // this screen is gone and the exit goes through right away.
  const leaveTimer = useRef(0);
  const exitRef = useRef(onExit);
  exitRef.current = onExit;
  const handleExit = useCallback(() => {
    if (leaveTimer.current) return;
    setLeaving(true);
    releaseStageFullscreen();
    leaveTimer.current = window.setTimeout(() => {
      leaveTimer.current = 0;
      const mixer = mixerRef.current;
      exitRef.current(modeRef.current === 'instrumental' && mixer
        ? { position: mixer.getPosition(), resume: mixer.isPlaying }
        : null);
    }, LEAVE_MS);
  }, []);
  useEffect(() => () => {
    if (!leaveTimer.current) return;
    window.clearTimeout(leaveTimer.current);
    exitRef.current(null);
  }, []);

  useEffect(() => {
    let alive = true;
    const check = () => { void isStageFullscreen().then(on => { if (alive) setFullscreen(on); }); };
    check();
    window.addEventListener('resize', check);
    return () => {
      alive = false;
      window.removeEventListener('resize', check);
    };
  }, []);
  const toggleFullscreen = useCallback(() => {
    void isStageFullscreen().then(on => {
      setFullscreen(!on);
      return setStageFullscreen(!on);
    });
  }, []);

  useEffect(() => {
    let timer = 0;
    let lastSpot = '';
    let waits = 0;
    const rest = () => {
      window.clearTimeout(timer);
      if (!isPlaying) return;
      timer = window.setTimeout(() => {
        // Someone about to press a button keeps it a little longer.
        waits += 1;
        if (waits < 3 && rootRef.current?.querySelector('button:hover, input:hover')) rest();
        else setIdle(true);
      }, IDLE_MS);
    };
    const wake = () => {
      setIdle(false);
      waits = 0;
      rest();
    };
    const move = (event: PointerEvent) => {
      // WebKit repeats the last move when something slides under the pointer.
      const spot = `${event.screenX},${event.screenY}`;
      if (spot === lastSpot) return;
      lastSpot = spot;
      wake();
    };
    wake();
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerdown', wake);
    window.addEventListener('focusin', wake);
    return () => {
      window.clearTimeout(timer);
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerdown', wake);
      window.removeEventListener('focusin', wake);
    };
  }, [isPlaying]);

  // One world per song. It never changes on its own mid-song; only the
  // singer swaps it, and that pick is remembered for this song.
  const stageEffect = sceneOverride ?? autoScene;
  const changeScene = useCallback((step: 1 | -1) => {
    if (!stageEffect) return;
    const next = nextKaraokeScene(stageEffect, step);
    // Landing back on the automatic pick forgets the override, so a better
    // analysis later can still choose for this song.
    const override = next === autoScene ? null : next;
    setSceneOverride(override);
    setStoredKaraokeScene(track, override);
    setSceneNameVisible(true);
  }, [autoScene, stageEffect, track]);

  useEffect(() => {
    if (!sceneNameVisible) return;
    const timer = window.setTimeout(() => setSceneNameVisible(false), SCENE_NAME_HOLD_MS);
    return () => window.clearTimeout(timer);
  }, [sceneNameVisible, stageEffect]);

  useEffect(() => {
    const handleKey = (event: KeyboardEvent) => {
      const isScene = event.key === 'ArrowLeft' || event.key === 'ArrowRight';
      const isEscape = event.key === 'Escape';
      const isFullscreen = event.code === 'KeyF';
      if (!isScene && !isEscape && !isFullscreen && event.code !== 'Space') return;
      if (event.metaKey || event.ctrlKey || event.altKey || event.shiftKey) return;
      const target = event.target as HTMLElement | null;
      // The timeline slider owns the arrows while it has focus.
      if (isScene && target?.closest('input')) return;
      if (target?.closest('input:not([type="range"]), textarea, select, [contenteditable="true"]')) return;
      // The queue can be open over the show; Escape closes that first.
      if (isEscape && document.querySelector('.queue-drawer')) return;
      // Captured first: the app's own shortcuts would also seek the song, close
      // the player underneath or start the original under the other version.
      event.preventDefault();
      event.stopImmediatePropagation();
      if (isScene) changeScene(event.key === 'ArrowRight' ? 1 : -1);
      else if (event.repeat) return;
      else if (isFullscreen) toggleFullscreen();
      else if (!isEscape) handleToggle();
      else if (fullscreen) toggleFullscreen();
      else handleExit();
    };
    window.addEventListener('keydown', handleKey, true);
    return () => window.removeEventListener('keydown', handleKey, true);
  }, [changeScene, fullscreen, handleExit, handleToggle, toggleFullscreen]);
  const paletteStyle = paletteToCssVars(palette) as CSSProperties;
  const timingLabel = lyricsTimingOffsetMs === 0
    ? '0.00 s'
    : `${lyricsTimingOffsetMs > 0 ? '+' : '−'}${(Math.abs(lyricsTimingOffsetMs) / 1_000).toFixed(2)} s`;

  const adjustLyricsTiming = (deltaMs: number) => {
    setLyricsTimingOffsetMs(current => (
      setStoredLyricsTimingOffset(track, current + deltaMs)
    ));
  };

  return (
    <div
      ref={rootRef}
      className={[
        'karaoke-experience',
        `karaoke-genre-${genre}`,
        idle && isPlaying ? 'is-idle' : '',
        leaving ? 'is-leaving' : '',
      ].filter(Boolean).join(' ')}
      style={paletteStyle}
    >
      <div
        className="karaoke-background"
        aria-hidden="true"
        onDoubleClick={toggleFullscreen}
      >
        <KaraokeWorldStage
          scene={stageEffect}
          songId={track.id}
          artwork={track.artwork}
          palette={palette}
          spectrum={spectrum}
          isPlaying={isPlaying}
          solo={show.solo !== null || (stanzas !== null && lyricLines.length === 0)}
          shapeRef={songShapeRef}
          readTime={readSongTime}
          voiceRef={voiceRef}
          boxRef={lyricBoxRef}
        />
        <div className="karaoke-background-scrim" />
      </div>

      <header className="karaoke-stage-header">
        {stageEffect ? (
          <div
            className={`karaoke-scene-switch${sceneNameVisible ? ' is-announcing' : ''}`}
            role="group"
            aria-label="Escenario"
          >
            <button
              type="button"
              onClick={() => changeScene(-1)}
              aria-label="Escenario anterior"
              title="Escenario anterior (←)"
            >
              <ChevronLeftIcon size={14} />
            </button>
            <span aria-live="polite">{KARAOKE_SCENE_LABELS[stageEffect]}</span>
            <button
              type="button"
              onClick={() => changeScene(1)}
              aria-label="Escenario siguiente"
              title="Escenario siguiente (→)"
            >
              <ChevronRightIcon size={14} />
            </button>
          </div>
        ) : null}
        <p>{track.title} · {track.artist}</p>
        <button
          type="button"
          className="karaoke-corner-button"
          onClick={toggleFullscreen}
          aria-label={fullscreen ? 'Salir de pantalla completa' : 'Pantalla completa'}
          title={fullscreen ? 'Salir de pantalla completa (F)' : 'Pantalla completa (F)'}
        >
          <FullscreenIcon size={20} open={fullscreen} />
        </button>
        <button
          type="button"
          className="karaoke-corner-button"
          onClick={handleExit}
          aria-label="Cerrar karaoke"
          title="Cerrar (Esc)"
        >
          <CloseIcon size={20} />
        </button>
      </header>

      <main className="karaoke-lyrics-stage">
        {lyricLines.length > 0 ? (
          <KaraokeLyricStage
            lines={lyricLines}
            roles={show.roles}
            readPosition={readLyricTime}
            voiceRef={voiceRef}
            boxRef={lyricBoxRef}
          />
        ) : null}
        <div
          ref={runwayRef}
          className={`karaoke-interlude-runway${show.solo === 'intro' || show.solo === 'break' ? ' is-running' : ''}`}
          aria-hidden="true"
        >
          <span className="karaoke-runway-track">
            <i className="karaoke-runway-fill" />
          </span>
          <i className="karaoke-runway-head" />
        </div>
        <div className={`karaoke-title-card${show.title ? ' is-shown' : ''}`} aria-hidden={!show.title}>
          <strong>{track.title}</strong>
          <span>{track.artist}</span>
        </div>
        {stanzas && lyricLines.length === 0 ? (
          <p className="karaoke-no-lyrics">No encontré la letra de esta canción.</p>
        ) : null}
      </main>

      <footer className="karaoke-controls">
        <div className="karaoke-transport">
          <button
            className="karaoke-seek-button"
            onClick={() => handleSeek(readSongTime.current() - 10_000)}
            aria-label="Retroceder 10 segundos"
          >
            <SeekBackIcon size={23} />
          </button>
          <button className="karaoke-play" onClick={handleToggle} aria-label={isPlaying ? 'Pausar' : 'Reproducir'}>
            <PlayPauseIcon playing={isPlaying} size={24} />
          </button>
          <button
            className="karaoke-seek-button"
            onClick={() => handleSeek(readSongTime.current() + 10_000)}
            aria-label="Adelantar 10 segundos"
          >
            <SeekForwardIcon size={23} />
          </button>
        </div>
        <input
          ref={timelineRef}
          className="karaoke-timeline"
          type="range"
          min={0}
          max={Math.max(1, karaokeDuration)}
          defaultValue={0}
          onInput={event => handleSeek(event.currentTarget.valueAsNumber)}
          aria-label="Posición de la canción"
        />
        <div className="karaoke-timing-control" aria-label="Calibrar sincronización de la letra">
          <button
            onClick={() => adjustLyricsTiming(-250)}
            aria-label="Mostrar la letra 250 milisegundos después"
            title="Letra más tarde"
          >
            −
          </button>
          <output title="Ajuste de sincronización de la letra">
            <span>Letra</span>
            {timingLabel}
          </output>
          <button
            onClick={() => adjustLyricsTiming(250)}
            aria-label="Mostrar la letra 250 milisegundos antes"
            title="Letra más pronto"
          >
            +
          </button>
        </div>
        <div className="karaoke-track-toggle" role="group" aria-label="Versión de la canción">
          <button
            type="button"
            className={playbackMode === 'original' ? 'active' : ''}
            onClick={chooseOriginal}
            aria-pressed={playbackMode === 'original'}
          >
            Original
          </button>
          {nativePath ? (
            <button
              type="button"
              className={[
                playbackMode === 'instrumental' ? 'active' : '',
                removal.status === 'running' ? 'is-working' : '',
              ].filter(Boolean).join(' ')}
              onClick={chooseInstrumental}
              aria-pressed={playbackMode === 'instrumental'}
              title={switchError || undefined}
              style={{
                '--removal': removal.status === 'running' ? removal.progress : 0,
              } as CSSProperties}
            >
              {removal.status === 'running'
                ? `Quitando voz ${Math.round(removal.progress * 100)} %`
                : switchError ? 'No se pudo · Reintentar' : 'Sin voz'}
            </button>
          ) : null}
        </div>
      </footer>
    </div>
  );
}
