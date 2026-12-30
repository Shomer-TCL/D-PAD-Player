## 0.1.4
- Replace separate-looking player controls with a Phone-style, single keypad diamond.
- Short Left restarts or goes to the previous track; short Right advances. Holding Left/Right seeks by the configured step, with bounded repeats and no extra track skip at release.
- Up/Down adjusts media volume without stealing focus; the header shows the actual volume level.
- Two-tone native keypad tests verify short/held arrows, track identity, exact seek, restart and volume.

## 0.1.3
- Native 240×320 layout with permanent contextual Options / Select or Play-Pause / Back or Queue softkeys.
- Player OK directly toggles playback, Left/Right previous/next, Up/Down configured seek. All settings, shuffle/repeat, timer, speed, equalizer and track details remain reachable.
- Compact Shomer screens, lighter lists/mini-player, full track metadata dialog, all eight library sections directly on Home.
- Artist albums/songs now use a virtualized section list; source index and selection-only payloads avoid repeated full row/thumbnail work.
- Android 11 keypad and synthetic local tone regressions supplement existing host and database tests.

# Changelog

## 0.1.2

- Music follows the phone's light or dark setting. Settings, Theme also has Shomer Light, a light bluish white look, and Shomer Dark.
- The music plays on, and your place in a list is kept, when the look changes.
- Dialogs, menus and text boxes show plainly what is focused.
- The Retro color is dark everywhere again, so its words can be read.

## 0.1.0 (unreleased)

- Playlists and listening history stay inside the app.
- System-trusted controllers can still browse songs, albums, and artists. In Settings, you can also allow other media apps and compatible car displays to browse this catalog.
- Added local regression tests for media browsing permissions and media IDs.

## 0.9.6

- The playing song is highlighted inside its playlist.
- Empty playlists now open with Import M3U ready to select.
- Create playlist appears only once in the empty playlist view.

## 0.9.5

- Improved navigation bar icon visibility in dark mode.
- Refreshed the project page with current screenshots and setup steps.

## 0.9.4

- Choose Small, Default, or Large text and controls in Settings.
- Your display size is saved for your next visit.

## 0.9.3

- The app icon now uses the same blue as DPAD SMS/Messaging.
- The default app colors now match too.
- Updated the icon for older Android devices.
