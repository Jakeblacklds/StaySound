/**
 * One scene per song.
 *
 * The stage used to walk through five effects per song on a timer, which made
 * every song look like a screensaver. Now each song gets one world that grows
 * with the music (see songShape `lift`), picked from how the instrumental
 * actually sounds. Getting the pick wrong is cheap: ← → swaps it, and a scene
 * the singer chose is remembered for that song.
 */
import type { Track } from '@staysound/types/audio';
import type { KaraokeGenre, KaraokeVisualPlan } from './karaokeDesktop';
import type { SongProfile } from './songShape';

export type KaraokeScene = 'clouds' | 'droplets' | 'liquid' | 'grid' | 'laser' | 'blaze';

/** Order of the ← → cycle: from the calmest room to the loudest. */
export const KARAOKE_SCENES: readonly KaraokeScene[] = [
  'clouds',
  'droplets',
  'liquid',
  'grid',
  'laser',
  'blaze',
];

export const KARAOKE_SCENE_LABELS: Record<KaraokeScene, string> = {
  clouds: 'Niebla',
  droplets: 'Lluvia',
  liquid: 'Tinta',
  grid: 'Pista',
  laser: 'Haz',
  blaze: 'Brasas',
};

const OVERRIDE_STORAGE_KEY = 'staysound_karaoke_scene_v1';
const AUTO_STORAGE_KEY = 'staysound_karaoke_auto_scene_v1';

interface SceneTarget {
  energy: number;
  brightness: number;
  bass: number;
  /** BPM the scene moves best at. */
  tempo: number;
  pulse: number;
}

/**
 * Where each scene feels at home. Distances are measured per feature, so a
 * scene only needs to roughly fit; the weights below decide what matters most.
 */
const SCENE_TARGETS: Record<KaraokeScene, SceneTarget> = {
  clouds: { energy: 0.22, brightness: 0.35, bass: 0.3, tempo: 76, pulse: 0.15 },
  droplets: { energy: 0.35, brightness: 0.6, bass: 0.25, tempo: 92, pulse: 0.3 },
  liquid: { energy: 0.52, brightness: 0.4, bass: 0.6, tempo: 98, pulse: 0.5 },
  grid: { energy: 0.66, brightness: 0.5, bass: 0.65, tempo: 118, pulse: 0.85 },
  laser: { energy: 0.74, brightness: 0.8, bass: 0.5, tempo: 126, pulse: 0.75 },
  blaze: { energy: 0.88, brightness: 0.65, bass: 0.55, tempo: 132, pulse: 0.6 },
};

const GENRE_PRIOR: Record<KaraokeGenre, Partial<Record<KaraokeScene, number>>> = {
  pop: { liquid: 0.08, droplets: 0.04 },
  rock: { blaze: 0.1 },
  reggaeton: { grid: 0.08, liquid: 0.06 },
  folk: { clouds: 0.08, droplets: 0.08 },
  disco: { laser: 0.1, grid: 0.04 },
  electronic: { grid: 0.08, laser: 0.08 },
};

export function isKaraokeScene(value: unknown): value is KaraokeScene {
  return typeof value === 'string' && (KARAOKE_SCENES as readonly string[]).includes(value);
}

function sceneScore(scene: KaraokeScene, profile: SongProfile): number {
  const target = SCENE_TARGETS[scene];
  // Tempo is compared on a log scale and folded by octaves, since a 70 BPM
  // ballad and its 140 BPM double-time read the same.
  const ratio = Math.log2(profile.tempo / target.tempo);
  const tempoDistance = Math.abs(ratio - Math.round(ratio)) * 0.6 + Math.min(1, Math.abs(ratio)) * 0.4;
  return -(
    2.2 * (profile.energy - target.energy) ** 2
    + 1.1 * (profile.pulse - target.pulse) ** 2
    + 0.9 * (profile.brightness - target.brightness) ** 2
    + 0.5 * (profile.bass - target.bass) ** 2
    + 1.4 * tempoDistance ** 2
  );
}

/**
 * The scene that best fits how the song sounds. Without an analysis it falls
 * back to the genre and the stage director's chorus pick.
 */
export function pickKaraokeScene({
  profile,
  genre,
  visualPlan,
}: {
  profile: SongProfile | null;
  genre: KaraokeGenre;
  visualPlan?: KaraokeVisualPlan | null;
}): KaraokeScene {
  const hint = visualPlan?.chorus;
  let best: KaraokeScene = isKaraokeScene(hint) ? hint : 'liquid';
  let bestScore = -Infinity;
  for (const scene of KARAOKE_SCENES) {
    const prior = (GENRE_PRIOR[genre]?.[scene] ?? 0) + (scene === hint ? 0.04 : 0);
    const score = (profile ? sceneScore(scene, profile) : 0) + prior;
    if (score > bestScore) {
      bestScore = score;
      best = scene;
    }
  }
  return best;
}

export function nextKaraokeScene(current: KaraokeScene, step: 1 | -1): KaraokeScene {
  const index = KARAOKE_SCENES.indexOf(current);
  const next = (index + step + KARAOKE_SCENES.length) % KARAOKE_SCENES.length;
  return KARAOKE_SCENES[next];
}

function sceneKey(track: Track): string {
  return [track.artist, track.title, track.album]
    .map(value => (value ?? '').trim().toLowerCase())
    .join('::');
}

function readScenes(storageKey: string): Record<string, string> {
  try {
    const parsed = JSON.parse(window.localStorage.getItem(storageKey) ?? '{}');
    return parsed && typeof parsed === 'object' ? parsed as Record<string, string> : {};
  } catch {
    return {};
  }
}

function readScene(storageKey: string, track: Track): KaraokeScene | null {
  const stored = readScenes(storageKey)[sceneKey(track)];
  return isKaraokeScene(stored) ? stored : null;
}

function writeScene(storageKey: string, track: Track, scene: KaraokeScene | null): void {
  try {
    const scenes = readScenes(storageKey);
    const key = sceneKey(track);
    if (scene) scenes[key] = scene;
    else delete scenes[key];
    window.localStorage.setItem(storageKey, JSON.stringify(scenes));
  } catch {
    // Private mode or a full quota: the pick still holds for this session.
  }
}

export function getStoredKaraokeScene(track: Track): KaraokeScene | null {
  return readScene(OVERRIDE_STORAGE_KEY, track);
}

/** The scene the analysis chose last time, so a known song opens straight on it. */
export function getAutoKaraokeScene(track: Track): KaraokeScene | null {
  return readScene(AUTO_STORAGE_KEY, track);
}

export function setAutoKaraokeScene(track: Track, scene: KaraokeScene): void {
  writeScene(AUTO_STORAGE_KEY, track, scene);
}

/** Remembers the singer's pick; passing the automatic pick forgets it. */
export function setStoredKaraokeScene(track: Track, scene: KaraokeScene | null): void {
  writeScene(OVERRIDE_STORAGE_KEY, track, scene);
}
