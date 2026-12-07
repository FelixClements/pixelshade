# PixelShade

A Pixel-style notification shade and Quick Settings panel for ColorOS phones, without root.

PixelShade draws its own Material You shade (notifications, quick settings tiles, brightness slider,
media player) and blocks the ColorOS shade, so there is only ever one shade, including on the lock screen.

> Unofficial hobby project. Not affiliated with Google, OPPO, OnePlus or realme.
> Developed and tested on a realme 14 5G (RMX5070) running ColorOS 16 / Android 16 with a locked bootloader.
> Other ColorOS / Android 15+ devices may work but are untested.

## Screenshots

| Shade | Quick Settings | Scrolling notifications | Media controls |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/shade.png" width="200" alt="Collapsed shade with compact media player and notifications"> | <img src="docs/screenshots/quick-settings.png" width="200" alt="Expanded Quick Settings with brightness slider and full media player"> | <img src="docs/screenshots/notifications-scroll.png" width="200" alt="Scrolling notifications pushes Quick Settings and media off-screen"> | <img src="docs/screenshots/media-controls.png" width="200" alt="Long-press media player overlay with Hide and Settings"> |

| Swipe actions | Inline controls | Lock screen | Dark theme |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/notification-actions.png" width="200" alt="Expanded notification group with partial-swipe Settings and Snooze"> | <img src="docs/screenshots/notification-controls.png" width="200" alt="Long-press inline notification controls"> | <img src="docs/screenshots/lock-screen.png" width="200" alt="Shade on the lock screen"> | <img src="docs/screenshots/dark-theme.png" width="200" alt="Quick Settings in dark theme"> |

| More tiles | More tiles | Tile editor |
|:---:|:---:|:---:|
| <img src="docs/screenshots/tiles-2.png" width="200" alt="Hotspot, NFC, camera and mic access tiles"> | <img src="docs/screenshots/tiles-3.png" width="200" alt="Sound, Data Saver, Stay awake, Extra dim tiles"> | <img src="docs/screenshots/tile-editor.png" width="200" alt="Tile editor"> |

## Features

- Pull down from the top edge anywhere, including the lock screen.
- 30 Quick Settings tiles, 2 rows collapsed, 4 rows expanded, swipe for more pages:
  - **Connectivity:** Wi-Fi, Bluetooth, Airplane mode, Mobile data, Hotspot, NFC, Data Saver, Location.
  - **Privacy:** Camera access, Microphone access (Android's sensor privacy switches).
  - **Display:** Dark theme, Night Light, Extra dim, Colour inversion, Colour correction, Adaptive brightness,
    Auto-rotate, Stay awake (screen timeout "never", restores your old timeout when turned off).
  - **Sound & system:** Sound mode (Ring / Vibrate / Silent), Do Not Disturb, Flashlight, Battery Saver,
    Auto-sync, Wireless debugging.
  - **Shortcuts:** Screenshot, Lock screen, Scan QR code, Camera (opens the secure camera on the lock screen),
    Alarm, Calculator.
- Tile editor: tap the pencil in the expanded panel (or **Edit tiles** in the app) to reorder, hide and
  restore tiles. Long-press a tile to open its settings page.
- Brightness slider (hidden on first swipe like a Pixel, smoothly revealed when expanding Quick Settings) that works with Adaptive brightness on: the screen follows your finger, the level you let go at becomes the new auto level, and the slider moves as auto brightness adjusts.
- Material You colours (light and dark) with expressive haptic feedback across tiles, slider edges, swipes and long-presses.
- Notifications: unified scrolling (Quick Settings and the media player scroll smoothly off-screen as you read notifications), Conversations section with sender avatars, Silent section with one-tap clear, individually swipeable expanded groups, partial-swipe Snooze & Settings tray, inline long-press controls, actions, inline reply, History, Manage and Clear all.
- Pixel-style media player: compact in the collapsed shade (inline prev/play/next and a slim progress bar) and smoothly expands in Quick Settings to the full squiggly seek bar with times (drag to seek) and custom actions (rewind, skip, speed…); album art with colours extracted from the art, morphing play/pause button, output switcher chip, swipeable carousel with page dots, swipe-to-dismiss, long-press Hide/Settings overlay, and **Pin media player** / **Show media on lock screen** toggles.
- **Lock screen security:** notification content follows your lock-screen privacy settings; opening a
  notification, the network, location, privacy and debugging tiles, app shortcuts and Settings ask for
  your fingerprint/PIN first. Harmless toggles (flashlight, DND, rotate, saver, display tiles, sound mode,
  screenshot, lock) work without unlocking. The Camera tile opens the secure camera, which can't see your gallery.
- Fail-safe: the ColorOS shade is blocked with a token tied to the PixelShade process. If the app stops
  or crashes, the original shade comes back automatically.

## Install

1. Download the latest `PixelShade-x.y.apk` from [Releases](https://github.com/FelixClements/pixelshade/releases)
   and install it (allow installing from your browser / file manager when asked).
2. Follow [Setup](#setup) below.

Release APKs are signed with the same key, so newer versions install over older ones and keep your settings.
If you built PixelShade yourself before, uninstall that build first.

## Requirements

- Android 15+ (minSdk 35).
- [Shizuku](https://github.com/RikkaApps/Shizuku) running (used to block the system shade and grant permissions).
- ADB once, for setup.

## Build

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Needs JDK 17+ and the Android SDK (set `sdk.dir` in `local.properties` or `ANDROID_HOME`).

To sign release builds, add `release.signing=/path/to/signing.properties` to `local.properties`, where that file
contains `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Without it `assembleRelease` gives an unsigned APK.

## Setup

1. Start Shizuku.
2. Open **PixelShade**, tap **Grant Shizuku access**, then **Finish setup with Shizuku**
   (enables the accessibility service and notification access, and grants the needed permissions).
3. Turn on **Replace the ColorOS shade**.

To go back to the ColorOS shade, turn that switch off (or just force-stop / uninstall the app).

You can also open the shade from a launcher gesture by pointing it at `app.pixelshade/.OpenShadeActivity`
(add the extra `mode=qs` to open Quick Settings directly).

## How it works

- An `AccessibilityService` adds a thin touch strip at the top of the screen and draws the panel as an
  accessibility overlay (allowed above the lock screen).
- The ColorOS shade is disabled with `IStatusBarService.disable(DISABLE_EXPAND)` through Shizuku.
- ColorOS's system gesture monitors steal top-edge swipes after a few frames, so a cancelled swipe opens the
  panel fully instead of following the finger.
- Toggles use the same shell commands as `adb shell` (`cmd wifi`, `svc bluetooth`, `cmd notification`,
  `cmd sensor_privacy`, `cmd audio`, `cmd netpolicy`, ...). NFC and Hotspot call `INfcAdapter` and
  `ITetheringConnector` directly over binder as the shell user, because `svc nfc` is refused on ColorOS 16.
- Settings ColorOS refuses from apps (e.g. `screen_off_timeout`) or hides (e.g. `reduce_bright_colors_activated`)
  fall back to `settings get/put` through Shizuku.
- Unlock prompts use `KeyguardManager.requestDismissKeyguard` from a transparent activity, requested only once
  that activity has focus (ColorOS cancels the bouncer otherwise).

## Known limitations

- The panel can't follow your finger while pulling down (ColorOS takes over the gesture); it animates open.
- The top strip may catch touches at the very top edge in fullscreen apps.
- Only the built-in tiles listed above; third-party Quick Settings tiles are not supported.
- No Screen record or Cast tile: ColorOS 16 doesn't expose a public screen for either.

## License

MIT, see [LICENSE](LICENSE).
