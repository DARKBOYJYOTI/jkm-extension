<h1 align="center">JKM Extension</h1>

<p align="center">
  Standalone external music source extension for <strong>JK Media Player (JK Music)</strong>.
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-536DFE?style=flat-square" alt="License: GPLv3" /></a>
  <img src="https://img.shields.io/badge/Extension%20API-v1-FA2D48?style=flat-square" alt="API v1" />
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024--36)-3DDC84?style=flat-square&logo=android" alt="Android 7.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?style=flat-square&logo=kotlin" alt="Kotlin" />
</p>

---

## Overview

**JKM Extension** is an optional, standalone companion APK that implements the **JK Music Extension API v1** (`com.jk.mediaplayer.MUSIC_EXTENSION`).

Keeping online stream extraction in a separate repository and APK keeps the core [JK Media Player](https://github.com/DARKBOYJYOTI/jk-media-player) lightweight, offline-first, and independent of upstream extractor updates.

## Features

- **Automatic Discovery**: Once installed, JK Music automatically detects this extension via Android `<queries>` and displays it under **Settings → Extensions**.
- **Seamless Search & Playback**: Search tracks directly inside JK Music's **Search → Online** tab and play them with JK Music's native Now Playing UI, Queue, Equalizer, Lyrics, and Background Playback.
- **Lazy Stream Resolution**: Stream URLs are resolved on demand at playback start so queued playlists stay fresh.
- **No Account Login Required**: Uses public extraction powered by [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor).

## Installation & Setup

1. Install **JK Media Player** (extension-enabled build).
2. Download and install the latest `jkm-extension` APK from GitHub Actions / Releases.
3. Open **JK Music** → **Settings → Extensions** to verify **JKM Extension** is enabled.
4. Open **Search** in JK Music and switch to **Online** (or **All**) to search and play tracks.

## Documentation (Wiki)

See the [Wiki](https://github.com/DARKBOYJYOTI/jkm-extension/wiki) for full documentation:

- [Home](https://github.com/DARKBOYJYOTI/jkm-extension/wiki)
- [Extension API v1 Specification](https://github.com/DARKBOYJYOTI/jkm-extension/wiki/Extension-API-Spec)
- [Installation & Usage Guide](https://github.com/DARKBOYJYOTI/jkm-extension/wiki/Installation-and-Usage)
- [Troubleshooting](https://github.com/DARKBOYJYOTI/jkm-extension/wiki/Troubleshooting)

## Build from Source

```bash
./gradlew assembleRelease
```

## Third-Party Acknowledgments

- **[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)**: Licensed under GPL-3.0.
- **[OkHttp](https://square.github.io/okhttp/)**: Licensed under Apache-2.0.

## License

Licensed under the **GNU General Public License v3.0 (GPLv3)**. See [LICENSE](LICENSE) for details.
