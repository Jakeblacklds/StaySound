import { getSoulseekCredentials, setSoulseekCredentials } from '@/src/services/soulseekDownloadService';
import { useNotificationStore } from '@/src/stores';
import { useSoulseekPromptStore } from '@/src/stores/soulseekPromptStore';
import { useCallback, useEffect, useState } from 'react';

// Another screen (a playlist download) can ask Buscar to open its Soulseek sign-in sheet.
let authRequested = false;
const authListeners = new Set<() => void>();
export function requestSoulseekAuth() {
    authRequested = true;
    authListeners.forEach(listener => listener());
}
export function consumeSoulseekAuthRequest(): boolean {
    const requested = authRequested;
    authRequested = false;
    return requested;
}
export function onSoulseekAuthRequest(listener: () => void) {
    authListeners.add(listener);
    return () => { authListeners.delete(listener); };
}

export function useSoulseekCredentials() {
    const [username, setUsername] = useState('');
    const [password, setPassword] = useState('');
    const [hasCredentials, setHasCredentials] = useState(false);
    const [isSaving, setIsSaving] = useState(false);
    const showNotification = useNotificationStore(state => state.showNotification);
    const savedRevision = useSoulseekPromptStore(state => state.savedRevision);

    useEffect(() => {
        let cancelled = false;

        void getSoulseekCredentials()
            .then(saved => {
                if (cancelled || !saved) return;
                setUsername(saved.username);
                setPassword(saved.password);
                setHasCredentials(true);
            })
            .catch(() => {
                // Credentials are optional until a Soulseek action is requested.
            });

        return () => {
            cancelled = true;
        };
    }, [savedRevision]);

    const save = useCallback(async (credentials?: { username: string; password: string }): Promise<boolean> => {
        const normalizedUsername = (credentials?.username ?? username).trim();
        const normalizedPassword = (credentials?.password ?? password).trim();

        if (!normalizedUsername || !normalizedPassword) {
            showNotification('Usuario y password son obligatorios.', 'error');
            return false;
        }

        setIsSaving(true);
        try {
            await setSoulseekCredentials(normalizedUsername, normalizedPassword);
            setUsername(normalizedUsername);
            setPassword(normalizedPassword);
            setHasCredentials(true);
            showNotification('Sesion de Soulseek guardada.', 'success');
            return true;
        } catch (error) {
            const message = error instanceof Error ? error.message : 'No se pudo guardar la sesion de Soulseek';
            showNotification(message, 'error');
            return false;
        } finally {
            setIsSaving(false);
        }
    }, [password, showNotification, username]);

    return {
        username,
        password,
        hasCredentials,
        isSaving,
        setUsername,
        setPassword,
        save,
    };
}
