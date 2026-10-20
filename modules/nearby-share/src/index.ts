import { Platform } from 'react-native';
import { requireOptionalNativeModule, type EventSubscription } from 'expo-modules-core';

export type NearbySendResult = 'sent' | 'cancelled' | 'busy' | 'error';

export interface NearbySendBundle {
    audioUri: string;
    audioExtension: string;
    artworkUri?: string;
    /** JSON produced by the share service: track metadata and cached lyrics. */
    manifest: string;
    title: string;
    artist: string;
    sender: string;
    accent: string;
}

export interface NearbyReceivedEvent {
    transferId: string;
    sender: string;
    manifest: string;
    audioUri: string;
    artworkUri?: string | null;
}

interface NativeNearbyShare {
    isAvailable(): boolean;
    hasPermissions(): boolean;
    requestPermissions(): Promise<boolean>;
    setReceiving(enabled: boolean, name: string): Promise<void>;
    send(bundle: NearbySendBundle): Promise<NearbySendResult>;
    finishReceive(transferId: string, ok: boolean, message: string): Promise<void>;
    addListener(event: 'onReceived', listener: (event: NearbyReceivedEvent) => void): EventSubscription;
}

const Native = Platform.OS === 'android' ? requireOptionalNativeModule<NativeNearbyShare>('NearbyShare') : null;

/** False without the native module or without Google Play services (Nearby Connections needs them). */
export function isNearbyShareAvailable(): boolean {
    try { return Native?.isAvailable() ?? false; } catch { return false; }
}

export function hasNearbyPermissions(): boolean {
    return Native?.hasPermissions() ?? false;
}

export async function requestNearbyPermissions(): Promise<boolean> {
    return Native ? Native.requestPermissions() : false;
}

export async function setNearbyReceiving(enabled: boolean, name: string): Promise<void> {
    await Native?.setReceiving(enabled, name);
}

export async function sendNearby(bundle: NearbySendBundle): Promise<NearbySendResult> {
    return Native ? Native.send(bundle) : 'error';
}

export async function finishNearbyReceive(transferId: string, ok: boolean, message = ''): Promise<void> {
    await Native?.finishReceive(transferId, ok, message);
}

export function addNearbyReceivedListener(listener: (event: NearbyReceivedEvent) => void): EventSubscription | null {
    return Native?.addListener('onReceived', listener) ?? null;
}
