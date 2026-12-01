# Baldi Mod Manager

A plain Android file organizer for use alongside Winlator. It does not contain Wine, the game, or any mods, and it has no AI features.

## What it does

- Select a game `.exe` through Android's file picker and try sharing it to a compatible app.
- Select individual mod files and save named modpacks.
- Export a modpack as a ZIP file.
- List and download ZIP modpacks attached to the latest public GitHub Release.

The ZIP is only a bundle of the selected files. This app does not install mods, patch a game, or know whether a mod is compatible. Follow the mod creator's installation instructions inside the Wine runtime.

If Winlator does not appear when sharing the `.exe`, open Winlator and use its file picker. Set up or edit the touch controls in Winlator's own touch-control editor; Android does not let this organizer change another app's controls.

## GitHub modpack server

The public GitHub Release is the file server. Publish one release named `v1.0.0`; the GitHub Actions workflow builds the APK and attaches it. To share a modpack, add its ZIP as an asset to that same release. The app reads the latest release through GitHub's public API and downloads ZIP assets only. It never uploads game files or modpacks automatically; do not upload the game `.exe`.

## Build

Open this directory in Android Studio and allow Gradle sync. The app targets Android 8.0 (API 26) and later. It contacts GitHub only when loading or downloading shared modpacks.

## License

Copyright (C) 2026 minty-ruvox. This project is licensed under
[GPL-3.0-only](https://www.gnu.org/licenses/gpl-3.0.html); see [LICENSE](LICENSE).
