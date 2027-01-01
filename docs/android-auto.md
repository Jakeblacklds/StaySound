# Android Auto

StaySound uses the existing Media3 media browser and session. Android Auto owns the screen layout and may place custom controls in its overflow menu.

## What appears in the car

- **Inicio:** Continue listening (saved track, queue and position), favorites, recently played, recently added, and all songs. Empty quick-access collections are hidden.
- **Álbumes, Artistas, Playlists:** artwork grids with song lists underneath. Selecting a song retains its collection's queue.
- **Playback:** favorite/unfavorite, shuffle and repeat off/all/one. Controls and car queue changes are reflected in the phone player.
- **Voice:** song, artist, album and playlist requests use accent- and punctuation-insensitive whole-word matching. Partial collection names work when unambiguous. Weak or ambiguous song matches are declined.
- **Suggestions:** hosts requesting recent/suggested content receive up to six playable entries, including the last listen.

The native catalog contains directly playable tracks. Cloud-only entries that need a separate resolver remain excluded. Local tracks, browsing and quick access work without a network connection.

## Persistence and background playback

The native session stores the last queue, track, position and car edits in SharedPreferences. Favorites, listening history and control edits are imported into Zustand; durable phone writes must finish before acknowledging the corresponding native revision. Newer edits survive an older acknowledgement. Catalog writes retry after failures, and connected browsers are notified when subscribed collections change.

The car queues the complete collection rather than the previous 500-song window. Dismissing the phone UI keeps playback running. Resumption restores the selected item and position before preparing audio and waits for the controller to request playback.

Native changes live in the `react-native-track-player` patch. The Expo plugin generates the catalog/state bridge. Both must be included in a new APK; an OTA JavaScript update alone cannot add these capabilities.

## Verification

```sh
node scripts/test-android-auto.mjs
bunx tsc --noEmit -p tsconfig.android.json
# With JAVA_HOME and ANDROID_HOME configured:
./android/gradlew -p android :library-view:testDebugUnitTest :app:compileProdDebugKotlin
```

Before considering the car UI verified, use a real head unit or Google's Desktop Head Unit:

1. Open StaySound on the phone once to hydrate/sync the music library, then connect Android Auto.
2. Check the four destinations, album artwork, empty collections, and the song list inside a playlist.
3. Start midway through a playlist of more than 500 songs; verify next/previous and continuation beyond the old limit.
4. Toggle favorite, shuffle and each repeat mode in the car; open the phone and check the corresponding state and queue.
5. Pause, disconnect and reconnect; use Continue listening and check the saved song and position.
6. Dismiss the phone UI while playing. Confirm playback, steering-wheel controls and interruption handling continue to work.
7. Try an accented artist, a partial playlist name, an unknown song and an ambiguous song name by voice.
8. Repeat local-library browsing and playback with the network disabled.

Automated checks do not verify the host's visual arrangement or real-car audio routing.
