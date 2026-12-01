# JK Music Extension API v1 Specification

JK Media Player discovers and communicates with external music provider extensions using a lightweight, zero-permission Android IPC contract.

## 1. Manifest Discovery

An extension APK must declare:

1. An exported `<service>` with intent action `com.jk.mediaplayer.MUSIC_EXTENSION` and metadata:
   - `com.jk.mediaplayer.extension.authority` (String, required): ContentProvider authority (e.g., `com.jk.jkmextension.provider`)
   - `com.jk.mediaplayer.extension.name` (String, required): Display name shown in JK Music
   - `com.jk.mediaplayer.extension.description` (String, optional): Short description
   - `com.jk.mediaplayer.extension.api_version` (Int, required): Must be `1`
2. An exported `<provider>` matching the declared authority.

## 2. ContentProvider `call(method, arg, extras)` Contract

JK Media Player invokes `ContentResolver.call(Uri.parse("content://<authority>"), method, arg, null)` on a background IO thread.

### `info`
Returns extension metadata:
- `id` (String): Package/provider identifier
- `name` (String): Display name
- `version` (String): Extension version name
- `description` (String): Short summary
- `supports_search` (Boolean)
- `supports_home` (Boolean)

### `search` (`arg = query`)
Returns:
- `tracks_json` (String): JSON array of track objects:
  ```json
  [
    {
      "id": "https://music.youtube.com/watch?v=...",
      "title": "Song Title",
      "artist": "Artist Name",
      "album": "Online",
      "durationMs": 215000,
      "artworkUrl": "https://..."
    }
  ]
  ```
- `error` (String, optional): Human-readable error message when no results could be fetched.

### `resolve` (`arg = trackId`)
Called lazily by `AudioPlayerService` right when playback starts for a `jkext://<authority>/<encodedTrackId>` item.
Returns:
- `stream_url` (String): Direct playable `https://` or `http://` audio URL
- `duration_ms` (Long, optional): Track duration in milliseconds
- `artwork_url` (String, optional): High-resolution artwork URL
- `error` (String, optional): Error message if resolution failed
