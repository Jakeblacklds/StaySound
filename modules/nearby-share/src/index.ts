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
    hasNearbyRadio(): boolean;
    hasPermissions(): boolean;
    requestPermissions(): Promise<boolean>;
    setReceiving(enabled: boolean, name: string): Promise<void>;
    setAppearance?(dark: boolean, surface: string): void;
    send(bundle: NearbySendBundle): Promise<NearbySendResult>;
    sendMany(bundles: NearbySendBundle[]): Promise<NearbySendResult>;
    finishReceive(transferId: string, ok: boolean, message: string): Promise<void>;
    addListener(event: 'onReceived', listener: (event: NearbyReceivedEvent) => void): EventSubscription;
}

const Native = Platform.OS === 'android' ? requireOptionalNativeModule<NativeNearbyShare>('NearbyShare') : null;

/** True on Android: songs can always travel over the Wi‑Fi, to a computer or another phone. */
export function isNearbyShareAvailable(): boolean {
    try { return Native?.isAvailable() ?? false; } catch { return false; }
}

/** Phone-to-phone without a shared network (Nearby Connections) also needs Google Play services. */
export function hasNearbyRadio(): boolean {
    try { return Native?.hasNearbyRadio() ?? false; } catch { return false; }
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

export function setNearbyAppearance(dark: boolean, surface: string): void {
    try { Native?.setAppearance?.(dark, surface); } catch { /* older native APK without setAppearance */ }
}

export async function sendNearby(bundle: NearbySendBundle): Promise<NearbySendResult> {
    return Native ? Native.send(bundle) : 'error';
}

/** Several songs to one person: chosen once, accepted once on the other side, sent in order. */
export async function sendManyNearby(bundles: NearbySendBundle[]): Promise<NearbySendResult> {
    if (!Native || bundles.length === 0) return 'error';
    return bundles.length === 1 ? Native.send(bundles[0]) : Native.sendMany(bundles);
}

export async function finishNearbyReceive(transferId: string, ok: boolean, message = ''): Promise<void> {
    await Native?.finishReceive(transferId, ok, message);
}

export function addNearbyReceivedListener(listener: (event: NearbyReceivedEvent) => void): EventSubscription | null {
    return Native?.addListener('onReceived', listener) ?? null;
}
