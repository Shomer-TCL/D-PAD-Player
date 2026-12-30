> **Shomer copy for the TCL Flip 2.** This is a modified copy of
> [D-PAD Player by jbriones95](https://github.com/jbriones95/D-PAD-Player).
> The licence is unchanged (MIT, see `LICENSE`). Changes in this copy:
>
> - Application id is `com.shomer.music` (Kotlin package unchanged), so it installs beside the original.
> - Left soft key / Menu opens the focused song's menu (same as ⋮); on the player and playlist screens it opens a page menu.
> - D-pad layer: OK acts on release, holding OK (or a long touch, outside the queue) opens a song's menu, Left/Right switch Library tabs (wrapping), Up/Down move exactly one row.
> - No number-key shortcuts were added.

# D-PAD Player

A local music player designed for D-pad, keyboard, and remote-control navigation. Browse music on your device, manage your queue, and control playback without needing touch.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

## Download

Look for Shomer APKs on the [Shomer D-PAD Player releases page](https://github.com/Shomer-TCL/D-PAD-Player/releases). Install the APK on your device and allow music access when prompted. The [original project's releases](https://github.com/jbriones95/D-PAD-Player/releases) install a different app.

The planned release tag for 0.1.0 (version code 1) is `android-v0.1.0`. Check the current Android version locally with `./scripts/android-release-version.sh`. The 0.1.0 build is not published by this change.

## Screenshots

<table>
  <tr>
    <td align="center"><strong>Library</strong><br><img src="./screen1.png" width="240" alt="Library home with music categories" /></td>
    <td align="center"><strong>Songs</strong><br><img src="./screen2.png" width="240" alt="Songs tab with the rescan library action" /></td>
  </tr>
  <tr>
    <td align="center"><strong>Playlists</strong><br><img src="./screen3.png" width="240" alt="Playlists tab with create playlist action" /></td>
    <td align="center"><strong>Display settings</strong><br><img src="./screen4.png" width="240" alt="Settings showing display size choices" /></td>
  </tr>
</table>

## Features

- **D-pad friendly:** Move through the library, player, queue, and settings with a remote or keyboard.
- **Browse your music:** View songs, albums, artists, genres, playlists, folders, recent tracks, and top tracks.
- **Search and organize:** Search your library, create playlists, and import or export M3U playlists.
- **Playback controls:** Use the queue, shuffle, repeat, sleep timer, playback speed, and equalizer.
- **Background playback:** Keep music playing with notification and media-button controls.
- **Make it comfortable:** Choose Small, Default, or Large display size, plus light/dark themes and accent colors.
- **Shared DPAD branding:** The app icon and default blue match DPAD SMS/Messaging.

## Media browsing outside the app

Local playlists, Recently played, and Most played remain in the app and are never returned by its external media browser. Android-trusted media controllers can browse songs, albums, and artists. For a compatible car display or other media browser that Android does not trust, turn on **Share library with other media apps** in Settings; it is off by default. This option shares the catalog with other media browsers generally, not just one car or app. It does not share playlists or history. Playback notifications and system media controls do not require this option. Large external lists are served in pages. On browsers without pagination, open **More items** for the next set.

## ROM prerequisites

D-PAD Player is a regular app (`com.shomer.music`, Android 5.0 or later; TCL Flip 2
uses Android 11). It does not need a platform signature, `privapp-permissions` XML,
default app role, or custom Shomer service. On Android 11 grant storage/media access
so MediaStore can show local songs. Newer Android versions ask for Music and Audio
and, separately, notifications. Keep Android's media playback and notification
controls available. The launcher is `com.example.dpadplayer.MainActivity`; its
Kotlin namespace is not the APK identity. For manual upgrades, keep the installed
package ID and signing certificate compatible.

## Build from source

### Requirements

- JDK 17 (`JAVA_HOME` or `java` on your PATH)
- Android SDK platform 34 and Build Tools 34.0.0 (set `ANDROID_HOME`, or create an untracked `local.properties` containing `sdk.dir=/path/to/android-sdk`)

### Build and test

From the project root, run:

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/dpadmp3.apk`. To install it on a connected device:

```bash
adb install -r app/build/outputs/apk/debug/dpadmp3.apk
```

The media-browsing policy tests can also run with no Android SDK or Gradle. Use local JUnit 4.13.2 and Hamcrest Core 1.3 jars:

```bash
JUNIT_JAR=/path/to/junit-4.13.2.jar HAMCREST_JAR=/path/to/hamcrest-core-1.3.jar \
    ./scripts/test-media-browse-policy.sh
```

This checks the policy and media ID parsing; it does not replace Android build, lint, or head-unit testing.

[Emulator E2E](https://github.com/Shomer-TCL/D-PAD-Player/actions/workflows/android-e2e.yml)
runs manually or when its workflow file changes on main. It builds both debug APKs, runs all three Room migration tests, indexes a generated WAV, plays it with the D-pad and pauses it with a media key.
The workflow needs no release key, does not publish an APK, and does not replace
physical Flip 2 testing.

## Manual releases

Android signing and GitHub release uploads are manual. For Android use the existing
release signing settings in `signing.local.properties.example`, then build
`./gradlew :app:assembleRelease` and verify the signing certificate before distributing
an APK. npm package publication is separate and manual; no tag starts it.

## Changelog

See [CHANGELOG.md](CHANGELOG.md) for recent updates.

## License

Released under the [MIT License](LICENSE).


### Flip 2 keypad controls

The 32dp softkey strip is always reserved outside the active app screen.
- Library: Up/Down select rows, OK opens or plays, Left/Right switch sections. Options opens the selected song's actions or the page menu; Back returns. Home exposes Songs, Albums, Artists, Genres, Playlists, Folders, Recently Played, Most Played and Settings.
- Player: OK/Enter toggles playback; short Left restarts the current track when beyond three seconds or goes to the previous track, short Right advances, hold Left/Right seeks backward/forward by the selected step, Up/Down adjusts the music volume. Options exposes shuffle, repeat, sleep timer, speed, equalizer, queue and complete scrollable track details; Queue opens the now-playing queue. Physical Back returns.
- Queue: select a row using Up/Down; OK plays it, Left/Right moves it one slot. Back returns to the previous screen.
- Artist: Left shows albums; Right shows all songs, both fully recycled. Options and Back work as elsewhere.
- Follow system is the default, with Shomer Light and Dark and the existing optional accents/size preferences.
- Long song labels are truncated only in compact rows: Options > Track details shows the complete title, artists, album, genre, duration and file.

Native QA uses only a locally synthesized test tone, no streamed or downloaded media. The host suite also checks the 20,000-item source index and physical command mappings.
