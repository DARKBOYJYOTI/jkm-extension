package com.jk.serverextension

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Full IPC bridge to installed JK Music source extensions (e.g., JKM Extension):
 * Quick Picks (home_mix), Mood Chips & Mood Tracks, Trending, Online Albums,
 * Album Tracklist, Live Search, Up Next Radio (related), and Stream Resolve.
 */
object OnlineExtensionBridge {

    private const val ACTION_MUSIC_EXTENSION = "com.jk.mediaplayer.MUSIC_EXTENSION"
    private const val META_AUTHORITY = "com.jk.mediaplayer.extension.authority"
    private const val META_NAME = "com.jk.mediaplayer.extension.name"

    data class MusicSourceExt(
        val authority: String,
        val name: String
    )

    data class ResolvedOnlineStream(
        val url: String,
        val fallbackUrl: String?,
        val headers: Map<String, String>
    )

    fun discoverMusicExtensions(context: Context): List<MusicSourceExt> {
        val pm = context.packageManager
        val intent = Intent(ACTION_MUSIC_EXTENSION)
        val services = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
            }
        } catch (_: Throwable) {
            emptyList()
        }

        val disabledPkgs = try {
            PlayerSyncBridge.getSyncState(context).disabledExtensionPackages
        } catch (_: Throwable) {
            emptySet()
        }

        val out = mutableListOf<MusicSourceExt>()
        val seen = mutableSetOf<String>()
        for (ri in services) {
            val svc = ri.serviceInfo ?: continue
            if (svc.packageName in disabledPkgs) continue
            val meta = svc.metaData ?: continue
            val authority = meta.getString(META_AUTHORITY)?.trim().orEmpty()
            if (authority.isEmpty() || !seen.add(authority)) continue
            val name = meta.getString(META_NAME)?.trim()?.takeIf { it.isNotEmpty() } ?: "Music Extension"
            out.add(MusicSourceExt(authority = authority, name = name))
        }
        return out
    }

    private fun parseTracksArray(rawJson: String, ext: MusicSourceExt): JSONArray {
        val out = JSONArray()
        if (rawJson.isBlank()) return out
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val trackKey = obj.optString("id", "").trim()
                    .ifBlank { obj.optString("url", "").trim() }
                if (trackKey.isBlank()) continue
                val title = obj.optString("title", "Unknown").trim()
                val artist = obj.optString("artist", "Unknown Artist").trim()
                val album = obj.optString("album", ext.name).trim()
                val durMs = obj.optLong("durationMs", 0L).takeIf { it > 0L }
                    ?: obj.optLong("duration_ms", 0L).takeIf { it > 0L }
                    ?: (obj.optLong("duration", 0L) * 1000L)
                val artUrl = obj.optString("artworkUrl", "").trim()
                    .ifBlank { obj.optString("thumbnail", "").trim() }
                    .ifBlank { obj.optString("artwork_url", "").trim() }
                val encAuth = URLEncoder.encode(ext.authority, "UTF-8")
                val encKey = URLEncoder.encode(trackKey, "UTF-8")
                out.put(
                    JSONObject().apply {
                        put("id", "online:${ext.authority}:$trackKey")
                        put("isOnline", true)
                        put("sourceName", ext.name)
                        put("authority", ext.authority)
                        put("trackKey", trackKey)
                        put("title", title)
                        put("artist", artist)
                        put("album", album)
                        put("durationMs", durMs)
                        put("artUrl", artUrl)
                        put("streamUrl", "/api/v1/online/stream?authority=$encAuth&key=$encKey")
                    }
                )
            }
        } catch (_: Throwable) {
        }
        return out
    }

    suspend fun searchOnline(context: Context, query: String): JSONArray = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        val combined = JSONArray()
        if (trimmed.isEmpty()) return@withContext combined
        for (ext in discoverMusicExtensions(context)) {
            try {
                val res = context.contentResolver.call(Uri.parse("content://${ext.authority}"), "search", trimmed, null)
                val items = parseTracksArray(res?.getString("tracks_json").orEmpty(), ext)
                for (i in 0 until items.length()) combined.put(items.getJSONObject(i))
            } catch (_: Throwable) {
            }
        }
        combined
    }

    suspend fun getHomeMix(context: Context, refreshNonce: Int = 0): JSONArray = withContext(Dispatchers.IO) {
        val ext = discoverMusicExtensions(context).firstOrNull() ?: return@withContext JSONArray()
        try {
            val extras = Bundle().apply { putInt("refresh_nonce", refreshNonce) }
            val res = context.contentResolver.call(Uri.parse("content://${ext.authority}"), "home_mix", null, extras)
            parseTracksArray(res?.getString("tracks_json").orEmpty(), ext)
        } catch (_: Throwable) {
            JSONArray()
        }
    }

    suspend fun getTrendingTracks(context: Context): JSONArray = withContext(Dispatchers.IO) {
        val ext = discoverMusicExtensions(context).firstOrNull() ?: return@withContext JSONArray()
        try {
            val extras = Bundle().apply { putInt("limit", 20) }
            val res = context.contentResolver.call(Uri.parse("content://${ext.authority}"), "trending_tracks", null, extras)
            parseTracksArray(res?.getString("tracks_json").orEmpty(), ext)
        } catch (_: Throwable) {
            JSONArray()
        }
    }

    suspend fun getMoodChips(context: Context): JSONArray = withContext(Dispatchers.IO) {
        val ext = discoverMusicExtensions(context).firstOrNull() ?: return@withContext JSONArray()
        try {
            val res = context.contentResolver.call(Uri.parse("content://${ext.authority}"), "home_mood_chips", null, null)
            val raw = res?.getString("chips_json").orEmpty()
            if (raw.isNotBlank()) JSONArray(raw) else JSONArray()
        } catch (_: Throwable) {
            JSONArray()
        }
    }

    suspend fun getMoodTracks(context: Context, params: String): JSONArray = withContext(Dispatchers.IO) {
        val ext = discoverMusicExtensions(context).firstOrNull() ?: return@withContext JSONArray()
        if (params.isBlank()) return@withContext JSONArray()
        try {
            val extras = Bundle().apply { putInt("limit", 24) }
            val res = context.contentResolver.call(Uri.parse("content://${ext.authority}"), "mood_tracks", params, extras)
            parseTracksArray(res?.getString("tracks_json").orEmpty(), ext)
        } catch (_: Throwable) {
            JSONArray()
        }
    }

    suspend fun getHomeAlbums(context: Context): JSONArray = withContext(Dispatchers.IO) {
        val ext = discoverMusicExtensions(context).firstOrNull() ?: return@withContext JSONArray()
        try {
            val extras = Bundle().apply { putInt("limit", 18) }
            val res = context.contentResolver.call(Uri.parse("content://${ext.authority}"), "home_albums", null, extras)
            val raw = res?.getString("albums_json").orEmpty()
            if (raw.isNotBlank()) JSONArray(raw) else JSONArray()
        } catch (_: Throwable) {
            JSONArray()
        }
    }

    suspend fun getAlbumTracks(context: Context, browseId: String): JSONArray = withContext(Dispatchers.IO) {
        val ext = discoverMusicExtensions(context).firstOrNull() ?: return@withContext JSONArray()
        if (browseId.isBlank()) return@withContext JSONArray()
        try {
            val res = context.contentResolver.call(Uri.parse("content://${ext.authority}"), "album_tracks", browseId, null)
            parseTracksArray(res?.getString("tracks_json").orEmpty(), ext)
        } catch (_: Throwable) {
            JSONArray()
        }
    }

    suspend fun getRelatedTracks(
        context: Context,
        authority: String,
        trackKey: String
    ): JSONArray = withContext(Dispatchers.IO) {
        val ext = discoverMusicExtensions(context).firstOrNull { it.authority == authority }
            ?: discoverMusicExtensions(context).firstOrNull()
            ?: return@withContext JSONArray()
        if (trackKey.isBlank()) return@withContext JSONArray()
        try {
            val res = context.contentResolver.call(Uri.parse("content://${ext.authority}"), "related", trackKey, null)
            parseTracksArray(res?.getString("tracks_json").orEmpty(), ext)
        } catch (_: Throwable) {
            JSONArray()
        }
    }

    suspend fun resolveOnlineStream(
        context: Context,
        authority: String,
        trackKey: String
    ): ResolvedOnlineStream? = withContext(Dispatchers.IO) {
        val valid = discoverMusicExtensions(context).any { it.authority == authority }
        if (!valid) return@withContext null
        try {
            val uri = Uri.parse("content://$authority")
            val res = context.contentResolver.call(uri, "resolve", trackKey, null) ?: return@withContext null
            val streamUrl = res.getString("stream_url")?.trim().orEmpty()
            if (!streamUrl.startsWith("https://") && !streamUrl.startsWith("http://")) return@withContext null
            val fallbackUrl = res.getString("fallback_url")?.trim()?.takeIf {
                it.startsWith("https://") || it.startsWith("http://")
            }
            val headers = mutableMapOf<String, String>()
            res.getString("user_agent")?.trim()?.takeIf { it.isNotBlank() }?.let {
                headers["User-Agent"] = it
            }
            val headersJson = res.getString("headers_json").orEmpty()
            if (headersJson.isNotBlank()) {
                try {
                    val hObj = JSONObject(headersJson)
                    val keys = hObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        headers[k] = hObj.optString(k, "")
                    }
                } catch (_: Throwable) {
                }
            }
            ResolvedOnlineStream(url = streamUrl, fallbackUrl = fallbackUrl, headers = headers)
        } catch (_: Throwable) {
            null
        }
    }
}
