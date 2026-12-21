# JK Media Server Extension (`:server-extension`)

Local Wi-Fi media server extension for **JK Media Player (JK Music & JK Videos)** with a bundled **Svelte 5** Web UI.

- **Package**: `com.jk.serverextension`
- **Provider Authority**: `com.jk.serverextension.provider`
- **Targets**: `music`, `video`

## Features

- **Unified Svelte 5 Web UI**: Stream your phone's entire Music and Video library from any desktop, tablet, or mobile browser on the same local network, with Light & Dark themes.
- **Secure Access**: Password-protected authentication with `HttpOnly` `SameSite=Strict` session cookies and automatic mDNS discovery (`http://jkmedia.local:8080`).
- **Live fMP4 Audio Remuxing**: On-the-fly FFmpegKit video copy + AAC audio remuxing (`-c:v copy -c:a aac`) so MKV movies with AC3, E-AC3, DTS, or Dual-Audio tracks play smoothly in any browser.
- **Embedded & External Subtitles**: FFprobeKit + FFmpegKit WebVTT extraction for embedded MKV/MP4 text subtitles (SRT, ASS/SSA, VTT, `mov_text`) plus sibling `.srt`/`.vtt` files, rendered via a custom cinema overlay synced across Direct and Live Remux modes.
- **Real-Time Two-Way Sync**:
  - **Music**: Likes, playlists, recently played, active queue, and exact playback position (`positionMs`) stay synced between phone and browser.
  - **Video**: Watch progress bars and resume positions sync automatically between JK Videos and the Web UI.

## Build

```bash
# 1. Build Svelte 5 Web UI into Android assets
cd server-extension/web-ui
npm ci
npm run build

# 2. Build signed release APK
cd ../..
./gradlew :server-extension:assembleRelease
```
