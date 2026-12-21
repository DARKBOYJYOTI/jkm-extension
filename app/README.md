# JKM Online Music Extension (`:app`)

Standalone online music source extension for **JK Media Player (JK Music)**.

- **Package**: `com.jk.jkmextension`
- **Provider Authority**: `com.jk.jkmextension.provider`
- **Targets**: `music`

## Features

- **Online Discovery**: Search, Quick Picks, Mood mixes, Trending charts, Online Albums, and New Releases inside JK Music.
- **Up Next Radio**: Automatic continuation queue generation from any online track.
- **Lazy Stream Resolution**: Fresh stream URLs resolved on demand right before playback starts.
- **5G / Cellular Resilience**: Built-in Cloudflare DNS-over-HTTPS (`1.1.1.1`) + IPv4-first resolution to prevent carrier DNS/IPv6 stalls.
- **No Account Required**: Works out of the box with zero logins or API keys.

## Build

```bash
./gradlew :app:assembleRelease
```
