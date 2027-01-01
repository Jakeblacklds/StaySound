/**
 * Which folder the library scan reads. The value is a path the scanner filters MediaStore rows by:
 * '' means every folder, otherwise "/storage/<volume>/<relative path>/".
 */
import * as FileSystem from 'expo-file-system/legacy';
import { MUSIC_FOLDERS } from './fileScanner';

export const PICK_SCAN_FOLDER = 'pick';

/** "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FMine" → "/storage/emulated/0/Music/Mine/". */
export function treeUriToFolderPath(treeUri: string): string | null {
    const match = treeUri.match(/^content:\/\/([^/]+)\/tree\/([^/]+)/);
    if (!match) return null;
    const [, authority, encodedId] = match;
    const documentId = decodeURIComponent(encodedId);

    if (authority === 'com.android.providers.downloads.documents') {
        if (documentId.startsWith('raw:')) return withTrailingSlash(documentId.slice(4));
        return documentId === 'downloads' ? MUSIC_FOLDERS.download : null;
    }
    if (authority !== 'com.android.externalstorage.documents') return null;

    const colon = documentId.indexOf(':');
    if (colon < 0) return null;
    const volume = documentId.slice(0, colon);
    const relative = documentId.slice(colon + 1).replace(/^\/+|\/+$/g, '');
    const root = volume === 'primary' ? '/storage/emulated/0' : `/storage/${volume}`;
    return withTrailingSlash(relative ? `${root}/${relative}` : root);
}

function withTrailingSlash(path: string) {
    return path.endsWith('/') ? path : `${path}/`;
}

/** Opens the system folder picker; null when the user backs out or picks something that is not on device storage. */
export async function pickScanFolder(): Promise<string | null> {
    const initial = FileSystem.StorageAccessFramework.getUriForDirectoryInRoot('Music');
    const result = await FileSystem.StorageAccessFramework.requestDirectoryPermissionsAsync(initial);
    if (!result.granted) return null;
    return treeUriToFolderPath(result.directoryUri);
}

export function isPresetScanFolder(path: string) {
    return path === MUSIC_FOLDERS.download || path === MUSIC_FOLDERS.music || path === MUSIC_FOLDERS.all;
}

/** "Music/Mine" for a picked folder; the presets are named by the caller in its own language. */
export function scanFolderRelativeName(path: string) {
    return path.replace(/^\/storage\/(emulated\/0|[^/]+)\/?/, '').replace(/\/+$/, '') || path;
}
