import { hasNativeAndroidShell } from '@/modules/android-shell/src';
import { create } from 'zustand';
import { getSoulseekCredentials, setSoulseekCredentials, verifySoulseekCredentials } from '../services/soulseekDownloadService';
import { useNotificationStore } from './notificationStore';

type Busy = '' | 'create' | 'signin';
type PromptState = {
    /** Non-null while the "Para descargar, conecta Soulseek" sheet is up. */
    prompt: { id: string; busy: Busy; error: string } | null;
    /** Bumped whenever an account is saved here, so screens holding their own copy re-read it. */
    savedRevision: number;
};

export const useSoulseekPromptStore = create<PromptState>(() => ({ prompt: null, savedRevision: 0 }));

let pending: Promise<boolean> | null = null;
let settle: ((connected: boolean) => void) | null = null;
let nextId = 1;

/**
 * Resolves true once there is a Soulseek account to download with. Without one it opens the account
 * sheet and waits; every download that asks meanwhile (an album, a playlist batch) shares that sheet.
 */
export async function ensureSoulseekAccount(): Promise<boolean> {
    if (await getSoulseekCredentials().catch(() => null)) return true;
    // Only the native shell draws the sheet; elsewhere the download reports the missing account itself.
    if (!hasNativeAndroidShell) return true;
    if (pending) return pending;
    pending = new Promise<boolean>(resolve => { settle = resolve; });
    useSoulseekPromptStore.setState({ prompt: { id: String(nextId++), busy: '', error: '' } });
    return pending;
}

function finish(connected: boolean) {
    const done = settle;
    pending = null; settle = null;
    useSoulseekPromptStore.setState({ prompt: null });
    done?.(connected);
}

export async function handleSoulseekPromptAction(event: { id: string; action: string; value?: string }) {
    const prompt = useSoulseekPromptStore.getState().prompt;
    if (!prompt || prompt.id !== event.id) return;
    if (event.action === 'dismiss') { if (!prompt.busy) finish(false); return; }
    if ((event.action !== 'create' && event.action !== 'signin') || prompt.busy) return;
    let username = '';
    let password = '';
    try {
        const parsed = JSON.parse(event.value ?? '{}') as { username?: string; password?: string };
        username = (parsed.username ?? '').trim();
        password = (parsed.password ?? '').trim();
    } catch { /* handled below */ }
    if (!username || !password) return;

    useSoulseekPromptStore.setState({ prompt: { ...prompt, busy: event.action, error: '' } });
    try {
        await verifySoulseekCredentials(username, password);
        await setSoulseekCredentials(username, password);
        useSoulseekPromptStore.setState(state => ({ savedRevision: state.savedRevision + 1 }));
        useNotificationStore.getState().showNotification(
            event.action === 'create' ? 'Cuenta creada. Empieza la descarga.' : 'Soulseek conectado. Empieza la descarga.', 'success');
        finish(true);
    } catch (error) {
        const message = error instanceof Error ? error.message : 'No se pudo conectar con Soulseek.';
        const current = useSoulseekPromptStore.getState().prompt;
        // A swipe-down while checking leaves the sheet gone; the error then has nowhere to show.
        if (current?.id !== prompt.id) return;
        useSoulseekPromptStore.setState({ prompt: { ...current, busy: '', error: message } });
    }
}
