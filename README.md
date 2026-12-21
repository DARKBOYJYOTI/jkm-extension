<h1 align="center">JK Media Player — Official Extensions</h1>

<p align="center">
  Official companion extensions monorepo for
  <a href="https://github.com/DARKBOYJYOTI/jk-media-player"><strong>JK Media Player</strong></a>
  (JK Music &amp; JK Videos).
</p>

<p align="center">
  <a href="https://github.com/DARKBOYJYOTI/jkm-extension/releases"><img src="https://img.shields.io/github/v/release/DARKBOYJYOTI/jkm-extension?style=flat-square&color=FA2D48&logo=android&label=Releases" alt="Latest Release" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-536DFE?style=flat-square" alt="License: GPLv3" /></a>
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024--36)-3DDC84?style=flat-square&logo=android" alt="Android 7.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?style=flat-square&logo=kotlin" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Web%20UI-Svelte%205-FF3E00?style=flat-square&logo=svelte" alt="Svelte 5" />
</p>

---

## Overview

Keeping online extraction and local-network web streaming in standalone companion APKs keeps core **JK Media Player** lightweight, strictly offline-first, and independently updatable.

### Included Extensions

| Module | Extension Name | Package | Target | Description |
| :--- | :--- | :--- | :--- | :--- |
| [`app/`](app/README.md) | **JKM Online Music** | `com.jk.jkmextension` | JK Music | Online search, Quick Picks, Mood mixes, Trending charts, New Releases, Up Next radio, and Cloudflare DoH (`1.1.1.1`) + IPv4-first resilient resolution |
| [`server-extension/`](server-extension/README.md) | **JK Media Server** | `com.jk.serverextension` | JK Music & JK Videos | Local Wi-Fi Ktor server + Svelte 5 Web UI for streaming Music & Videos to desktop/mobile browsers with live fMP4 audio remuxing, FFmpeg WebVTT subtitles, mDNS (`jkmedia.local`), and real-time two-way sync |

---

## Repository Structure

```text
jkm-extension/
├── app/                          # JKM Online Music extension APK module (:app)
│   └── README.md
├── server-extension/             # JK Media Server extension APK module (:server-extension)
│   ├── src/                      # Android Ktor server, FFmpegKit remuxer & sync bridge
│   ├── web-ui/                   # Svelte 5 + Vite Web UI (bundled into APK assets on CI)
│   └── README.md
├── docs/
│   ├── Extension-API-Spec.md     # ContentProvider IPC specification (API v1)
│   ├── Installation-and-Usage.md # Setup guide for both extensions
│   └── Troubleshooting.md        # Common issues & fixes
├── .github/workflows/
│   ├── build.yml                 # Builds & publishes JKM Online Music APK
│   └── build-server.yml          # Builds Svelte Web UI + JK Media Server APK
├── extensions.json               # Central extension catalog fetched by JK Media Player
├── update.json                   # Legacy update manifest for JKM Online Music
├── build.gradle.kts
└── settings.gradle.kts
```

---

## Installation & Setup

1. Install [**JK Media Player**](https://github.com/DARKBOYJYOTI/jk-media-player/releases/latest).
2. Download the extension APK(s) you want from [GitHub Releases](https://github.com/DARKBOYJYOTI/jkm-extension/releases) — or install directly via **Settings → Extensions → Available** inside JK Media Player.
3. Toggle extensions on/off and check for updates anytime under **Settings → Extensions**.

See [`docs/Installation-and-Usage.md`](docs/Installation-and-Usage.md) for detailed instructions.

---

## Building from Source

### JKM Online Music (`:app`)
```bash
./gradlew :app:assembleRelease
```

### JK Media Server (`:server-extension`)
```bash
cd server-extension/web-ui && npm ci && npm run build
cd ../..
./gradlew :server-extension:assembleRelease
```

---

## Release Process

- **JKM Online Music**: Bump `versionCode`/`versionName` in `app/build.gradle.kts`, update `extensions.json` & `update.json`, and run the **Build Extension APK** workflow (`workflow_dispatch`) with `release_tag` (e.g., `v1.2.4`) to publish `jkm-extension-vX.Y.Z.apk`.
- **JK Media Server**: Bump `versionCode`/`versionName` in `server-extension/build.gradle.kts`, update `extensions.json`, and run the **Build Server Extension APK** workflow (`workflow_dispatch`) with `release_tag` (e.g., `v1.2.4` or `server-v1.0.0`) to build the Svelte 5 Web UI and attach signed `jk-server-extension-*-release.apk` assets.

---

## Documentation

- [JKM Online Music Module Guide](app/README.md)
- [JK Media Server Module Guide](server-extension/README.md)
- [Extension API v1 Specification](docs/Extension-API-Spec.md)
- [Installation & Usage Guide](docs/Installation-and-Usage.md)
- [Troubleshooting](docs/Troubleshooting.md)

---

## Third-Party Acknowledgments

- **[InnerTubeX](https://github.com/TeamNewPipe)** / **[OkHttp](https://square.github.io/okhttp/)** (Apache-2.0)
- **[Ktor](https://ktor.io/)** (Apache-2.0)
- **[Svelte 5](https://svelte.dev/)** & **[Vite](https://vite.dev/)** (MIT)
- **[FFmpegKit](https://github.com/antonkarpenko/ffmpeg-kit)** (LGPL / GPL)

---

## License

Licensed under the **GNU General Public License v3.0 (GPLv3)**. See [LICENSE](LICENSE) for details.
