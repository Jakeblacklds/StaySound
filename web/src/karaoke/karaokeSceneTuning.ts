/**
 * How the six karaoke scenes listen to the song.
 *
 * Each scene reads exactly two things: `lift`, the slow section intensity from
 * songShape (a verse sits low, a chorus opens the room up), and `kick`, one
 * short accent on the beat. Everything else is fixed, so the stage moves like
 * one instrument instead of fifteen knobs twitching at once.
 */
import {
  hexToRgb,
  interpolateColor,
  type CanvasUiAudioFrame,
  type CanvasUiEffectName,
  type CanvasUiOptions,
  type CanvasUiPalette,
} from './CanvasUiEffectStage';
import type { BlazeOptions } from '../vendor/canvasui/BlazeVanilla';
import type { CloudsOptions } from '../vendor/canvasui/CloudsVanilla';
import type { DropletsOptions } from '../vendor/canvasui/DropletsVanilla';
import type { GridOptions } from '../vendor/canvasui/GridVanilla';
import type { LaserOptions } from '../vendor/canvasui/LaserVanilla';
import type { LiquidOptions } from '../vendor/canvasui/LiquidVanilla';

export function karaokeSceneOptions(
  effect: CanvasUiEffectName,
  audio: CanvasUiAudioFrame,
  palette: CanvasUiPalette,
): CanvasUiOptions | null {
  const lift = audio.lift ?? 0.4;
  const beat = audio.kick;
  const primary = hexToRgb(palette.primary);
  const secondary = hexToRgb(palette.secondary);
  const accent = hexToRgb(palette.accent);
  // The chorus leans toward the second colour; the verse keeps the first.
  const room = interpolateColor(primary, secondary, lift * 0.7);

  switch (effect) {
    case 'clouds':
      return {
        scale: 1.05,
        speed: 0.16 + lift * 0.3,
        cover: 0.1 + lift * 0.14,
        density: 1.8 + lift * 1,
        shading: 0.1,
        color: room,
        opacity: 0.26 + lift * 0.34 + beat * 0.05,
        shadow: 0.06,
        wind: 0.15 + lift * 0.6,
        refraction: beat * 0.06,
        fogBlur: 0.35 + lift * 0.3,
        quality: 0.72,
      } satisfies CloudsOptions;
    case 'droplets':
      return {
        intensity: 0.28 + lift * 0.47,
        speed: 0.45 + lift * 0.35,
        scale: 0.5,
        dropWidth: 1,
        dropLength: 1 + lift * 0.6,
        refraction: 0.2 + beat * 0.18,
        blur: 0.12,
        vignette: 0.34,
        fallSpeed: 0.5 + lift * 0.6,
        wiggle: 0.6,
        staticDrops: 0.35,
        interactive: true,
        interactionRadius: 0.26,
        interactionStrength: 0.5,
        interactionDistortion: 1.4 + beat * 1.2,
        tint: room,
        tintStrength: 0.2 + lift * 0.2,
      } satisfies DropletsOptions;
    case 'liquid':
      return {
        densityDissipation: 0.95 + lift * 0.02,
        velocityDissipation: 0.978,
        pressure: 0.78,
        curl: 1.2 + lift * 4,
        radius: 0.16 + lift * 0.1,
        force: 0.45 + lift * 1.3 + beat * 0.5,
        intensity: 0.6 + lift * 1.3,
        distortion: 0.08 + beat * 0.14,
        blend: 2.6,
        color: room,
        rainbow: false,
      } satisfies LiquidOptions;
    case 'grid':
      return {
        tileSize: 112,
        gap: 3,
        cornerRadius: 12,
        amplitude: 0.6 + lift * 1.4 + beat * 1,
        waveSpeed: 0.3 + lift * 0.3,
        frequency: 10,
        waveWidth: 0.06 + beat * 0.04,
        fadeTime: 0.5,
        maxLift: 0.45 + lift * 0.4,
        jitter: 0.08,
        liftHeight: 24 + lift * 36 + beat * 20,
        perspective: 1_100,
        tilt: 0.3,
        shading: 0.2 + lift * 0.15,
        tint: room,
        tintStrength: 0.26 + lift * 0.34,
        idleRipples: 2.4,
      } satisfies GridOptions;
    case 'laser':
      // The beam lives along the bottom edge; the chorus widens and heats it.
      return {
        speed: 0.25 + lift * 0.3,
        offset: 70 + lift * 50,
        color: interpolateColor(primary, accent, lift),
        thickness: 2 + beat * 3,
        core: 0.7 + lift * 0.4,
        radius: 26 + lift * 30,
        glow: 0.8 + lift * 1 + beat * 0.4,
        wave: 6 + lift * 10,
        width: 0.42 + lift * 0.3,
        flicker: 0.06,
        reveal: 160 + lift * 120,
        heat: 0.25 + lift * 0.3 + beat * 0.2,
        shimmer: 4,
        sparkle: 0.1 + lift * 0.5,
        reactivity: 0.5,
      } satisfies LaserOptions;
    case 'blaze':
      // Embers stay in the lower part of the room even at full chorus, so
      // the fire frames the lyric instead of burning through it.
      return {
        height: 0.3 + lift * 0.22,
        distortion: 0.15 + lift * 0.25,
        distortionScale: 0.4,
        speed: 0.4 + lift * 0.45,
        sparks: 0.15 + lift * 0.75,
        sparkDensity: 1.4 + lift,
        sparkSize: 0.7 + lift * 0.4,
        layers: 4,
        smoke: 0.2 + lift * 0.3,
        glow: 0.4 + lift * 0.7 + beat * 0.7,
        sparkColor: accent,
        smokeColor: interpolateColor(primary, accent, 0.62),
      } satisfies BlazeOptions;
    default:
      return null;
  }
}
