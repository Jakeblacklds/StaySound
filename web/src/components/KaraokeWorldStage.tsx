import { useEffect, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import { extractionCandidates, type WebDynamicPalette } from '../library/dynamicColors';
import { SILENT_FRAME, type KaraokeSpectrumSource } from '../karaoke/karaokeSpectrum';
import { KARAOKE_SCENES, type KaraokeScene } from '../karaoke/karaokeScenes';
import { liftAt, type SongShape } from '../karaoke/songShape';
import { DetailGovernor } from '../karaoke/world/detailGovernor';
import { lightColor, type LightColor } from '../karaoke/world/worldPalette';
import type { LyricBox } from '../karaoke/world/worldRenderer';
import { closeWorld, openWorld } from '../karaoke/world/worldSession';
import type { VoiceSpot } from './KaraokeLineView';

/** Past this many pixels more sharpness cannot be seen, only paid for. */
const MAX_PIXELS = 4_200_000;
/** Longest the new song's cover keeps the room dark. */
const COVER_WAIT_MS = 900;
/** A still pointer lets go of the camera. */
const POINTER_REST_MS = 2_600;
/** When the first world is up, the others compile one by one this far apart. */
const WARM_AFTER_MS = 2_500;
const WARM_EVERY_MS = 500;

function seedFrom(id: string): number {
  let hash = 2166136261;
  for (let index = 0; index < id.length; index += 1) {
    hash = Math.imul(hash ^ id.charCodeAt(index), 16777619);
  }
  return (hash >>> 0) / 4294967296;
}

function loadImage(src: string): Promise<HTMLImageElement | null> {
  return new Promise(resolve => {
    const image = new Image();
    image.crossOrigin = 'anonymous';
    image.onload = () => resolve(image);
    image.onerror = () => resolve(null);
    image.src = src;
  });
}

function drift(from: LightColor, to: LightColor, amount: number): void {
  for (let channel = 0; channel < 3; channel += 1) from[channel] += (to[channel] - from[channel]) * amount;
}

/** The world behind the lyric: it hears the song and answers the pointer. */
export function KaraokeWorldStage({
  scene,
  songId,
  artwork,
  palette,
  spectrum,
  isPlaying,
  solo,
  shapeRef,
  readTime,
  voiceRef,
  boxRef,
}: {
  /** Null while nothing chose a world yet. */
  scene: KaraokeScene | null;
  songId: string;
  artwork?: string;
  palette: WebDynamicPalette;
  spectrum: KaraokeSpectrumSource;
  isPlaying: boolean;
  /** Nobody sings: the world has the screen to itself. */
  solo: boolean;
  shapeRef: RefObject<SongShape | null>;
  readTime: RefObject<() => number>;
  voiceRef: RefObject<VoiceSpot>;
  boxRef: RefObject<LyricBox>;
}) {
  const hostRef = useRef<HTMLDivElement | null>(null);
  const [plain, setPlain] = useState(false);
  const live = useRef({ scene, palette, spectrum, isPlaying, solo });
  live.current = { scene, palette, spectrum, isPlaying, solo };

  // Before paint, so the canvas moves from one song's screen to the next one's
  // without a gap.
  useLayoutEffect(() => {
    const host = hostRef.current;
    // Its parent's ref is not set yet this early, so it looks for the screen itself.
    const root = host?.closest<HTMLElement>('.karaoke-experience');
    if (!host || !root) return;
    const calm = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    let world = openWorld(calm);
    if (!world) {
      setPlain(true);
      return;
    }
    host.appendChild(world.renderer.canvas);

    let alive = true;
    let cover: HTMLImageElement | null = null;
    let coverSettled = false;
    let coverShown = false;
    const seed = seedFrom(songId);
    world.renderer.hold = true;
    world.director.setShape(null);
    void (async () => {
      for (const src of artwork ? extractionCandidates(artwork) : []) {
        cover = await loadImage(src);
        if (cover || !alive) break;
      }
      coverSettled = true;
    })();

    const governor = new DetailGovernor();
    let width = 1;
    let height = 1;
    let sizeChanged = true;
    const measure = () => {
      width = Math.max(1, host.clientWidth);
      height = Math.max(1, host.clientHeight);
      sizeChanged = true;
      governor.reset();
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(host);

    let pointer: { x: number; y: number } | null = null;
    let pointerAt = 0;
    const place = (event: PointerEvent) => ({
      x: event.clientX / width,
      y: 1 - event.clientY / height,
    });
    const onMove = (event: PointerEvent) => {
      pointer = place(event);
      pointerAt = performance.now();
    };
    const onLeave = () => { pointer = null; };
    const onDown = (event: PointerEvent) => {
      onMove(event);
      if (event.button !== 0 || (event.target as Element).closest('button, input, .karaoke-controls')) return;
      world?.director.burst(place(event));
    };
    root.addEventListener('pointermove', onMove);
    root.addEventListener('pointerleave', onLeave);
    root.addEventListener('pointerdown', onDown);

    const box: LyricBox = { ...boxRef.current };
    const openedAt = performance.now();
    let shape: SongShape | null = null;
    let last = openedAt;
    let warmAt = openedAt + WARM_AFTER_MS;
    let frame = 0;

    const paint = (now: number) => {
      frame = requestAnimationFrame(paint);
      const elapsed = Math.max(0, now - last);
      last = now;
      if (world?.renderer.lost) {
        // The system took the graphics away (sleep, another GPU): start again.
        world.renderer.canvas.remove();
        world = openWorld(calm);
        if (!world) {
          setPlain(true);
          cancelAnimationFrame(frame);
          return;
        }
        host.appendChild(world.renderer.canvas);
        world.director.setShape(shape);
        coverShown = false;
        sizeChanged = true;
      }
      if (!world) return;
      const { renderer, director, colors } = world;
      const now_ = live.current;
      const dt = Math.min(0.05, elapsed / 1_000);

      if (!coverShown && renderer.dark && (coverSettled || now - openedAt > COVER_WAIT_MS)) {
        // Changed in the dark: the next song's room, never the same one repainted.
        renderer.setCover(cover);
        coverShown = coverSettled;
        world.seed = seed;
        for (const key of ['primary', 'secondary', 'accent'] as const) {
          drift(colors[key], lightColor(now_.palette[key]), 1);
        }
        renderer.hold = false;
      } else if (!coverShown && coverSettled && !renderer.hold) {
        // It came late; the room is already lit, so it just appears in it.
        renderer.setCover(cover);
        coverShown = true;
      }

      if (shapeRef.current !== shape) {
        shape = shapeRef.current;
        director.setShape(shape);
      }
      const detail = governor.detail;
      if (governor.step(elapsed) !== detail || sizeChanged) {
        sizeChanged = false;
        const density = Math.min(window.devicePixelRatio || 1, 2, Math.sqrt(MAX_PIXELS / (width * height)));
        renderer.resize(width * density, height * density, governor.detail);
      }
      for (const key of ['primary', 'secondary', 'accent'] as const) {
        drift(colors[key], lightColor(now_.palette[key]), 1 - Math.exp(-dt / 0.6));
      }
      const glide = 1 - Math.exp(-dt / 0.22);
      const target = boxRef.current;
      for (const key of ['x', 'y', 'halfWidth', 'halfHeight', 'presence'] as const) {
        // An empty stage has no place of its own: only its presence fades.
        if (key === 'presence' || target.presence > 0) box[key] += (target[key] - box[key]) * glide;
      }

      const time = readTime.current();
      const sound = now_.isPlaying ? now_.spectrum.sampleSpectrum() : SILENT_FRAME;
      const voice = voiceRef.current;
      const state = director.step(dt, {
        spectrum: sound,
        lift: shape ? liftAt(shape, time) : null,
        positionMs: time,
        playing: now_.isPlaying,
        solo: now_.solo,
        pointer: pointer && now - pointerAt < POINTER_REST_MS ? pointer : null,
        voice: voice.level > 0 ? { x: voice.x / width, y: 1 - voice.y / height, level: voice.level } : null,
      });
      // Only a held note reads these, so only a held note pays for them.
      if (voice.held) {
        voice.held.style.setProperty('--karaoke-vocal', state.vocal.toFixed(3));
        voice.held.style.setProperty('--karaoke-beat', state.kick.toFixed(3));
        voice.held.style.setProperty('--karaoke-glow', state.spark.toFixed(3));
      }
      if (now_.scene) renderer.frame(now_.scene, dt, state, colors, sound.bands, box, world.seed);

      if (now > warmAt && now_.scene && !renderer.dark) {
        warmAt = now + WARM_EVERY_MS;
        if (KARAOKE_SCENES.every(other => renderer.warm(other))) warmAt = Infinity;
      }
    };
    frame = requestAnimationFrame(paint);

    return () => {
      alive = false;
      cancelAnimationFrame(frame);
      observer.disconnect();
      root.removeEventListener('pointermove', onMove);
      root.removeEventListener('pointerleave', onLeave);
      root.removeEventListener('pointerdown', onDown);
      world?.renderer.canvas.remove();
      closeWorld();
    };
    // One stage per song; everything that changes meanwhile is read from refs.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  return <div ref={hostRef} className={`karaoke-world${plain ? ' is-plain' : ''}`} />;
}
