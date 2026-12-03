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

[![Latest release](https://img.shields.io/github/v/release/jbriones95/D-PAD-Player?label=latest%20release)](https://github.com/jbriones95/D-PAD-Player/releases/latest)
[![Android CI](https://github.com/jbriones95/D-PAD-Player/actions/workflows/android-ci.yml/badge.svg?branch=main)](https://github.com/jbriones95/D-PAD-Player/actions/workflows/android-ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

## Download

Get the latest signed APK from [GitHub Releases](https://github.com/jbriones95/D-PAD-Player/releases/latest). Install it on your Android device and allow music access when prompted.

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

## Build from source

### Requirements

- Android Studio or Android SDK
- Java 17

### Build and test

From the project root, run:

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/dpadmp3.apk`. To install it on a connected device:

```bash
adb install -r app/build/outputs/apk/debug/dpadmp3.apk
```

Release APKs are built and signed by [GitHub Actions](https://github.com/jbriones95/D-PAD-Player/actions/workflows/android-release.yml) and published on the [releases page](https://github.com/jbriones95/D-PAD-Player/releases).

## Changelog

See [CHANGELOG.md](CHANGELOG.md) for recent updates.

## License

Released under the [MIT License](LICENSE).
