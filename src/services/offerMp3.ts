import { useNotificationStore } from '@/src/stores/notificationStore';
import { useUIStore } from '@/src/stores/uiStore';

/** Nobody shares the song in FLAC: ask before settling for MP3. */
export function offerMp3(download: () => Promise<unknown>): void {
    useUIStore.getState().openConfirmModal({
        title: 'No hay FLAC de esta canción',
        message: '',
        confirmLabel: 'Descargar MP3',
        cancelLabel: 'Cancelar',
        onConfirm: () => {
            void download().catch(error => useNotificationStore.getState().showNotification(
                error instanceof Error ? error.message : 'No se pudo descargar', 'error',
            ));
        },
    });
}
