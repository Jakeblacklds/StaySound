import { useSyncExternalStore } from 'react';

/**
 * The player's ambience, shared by the full player and the bar. The same four
 * the Android player offers.
 */
export type PlayerEffectId = 'psicodelia' | 'escenario' | 'waveform' | 'refraccion';

export interface PlayerEffectDefinition {
  id: PlayerEffectId;
  label: string;
  description: string;
}

export const PLAYER_EFFECTS: PlayerEffectDefinition[] = [
  { id: 'psicodelia', label: 'Psicodelia', description: 'Un campo de puntos que respira con la música.' },
  { id: 'escenario', label: 'Escenario', description: 'Un halo de luz se expande con los graves y refleja los colores de la portada.' },
  { id: 'waveform', label: 'Waveform', description: 'El espectro como un anillo alrededor del disco.' },
  { id: 'refraccion', label: 'Refracción', description: 'Cristal tallado que descompone los colores de la portada.' },
];

const STORAGE_KEY = 'staysound_player_effect_v1';
const listeners = new Set<() => void>();
let current: PlayerEffectId | null = null;

function isPlayerEffect(value: string | null): value is PlayerEffectId {
  return PLAYER_EFFECTS.some(effect => effect.id === value);
}

function read(): PlayerEffectId {
  if (current) return current;
  try {
    const stored = window.localStorage.getItem(STORAGE_KEY);
    current = isPlayerEffect(stored) ? stored : 'psicodelia';
  } catch {
    current = 'psicodelia';
  }
  return current;
}

export function setPlayerEffect(id: PlayerEffectId): void {
  if (id === read()) return;
  current = id;
  try {
    window.localStorage.setItem(STORAGE_KEY, id);
  } catch {
    // Storage unavailable (private mode): the choice just won't persist.
  }
  for (const listener of listeners) listener();
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function usePlayerEffect(): PlayerEffectId {
  return useSyncExternalStore(subscribe, read, read);
}
