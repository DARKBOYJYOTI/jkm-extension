package com.jk.serverextension

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Discovers installed JK Music source extensions (e.g., JKM Extension) on the phone
 * so the desktop Web UI can search and stream online music seamlessly without CORS issues.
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

        val out = mutableListOf<MusicSourceExt>()
        val seen = mutableSetOf<String>()
        for (ri in services) {
            val svc = ri.serviceInfo ?: continue
            val meta = svc.metaData ?: continue
            val authority = meta.getString(META_AUTHORITY)?.trim().orEmpty()
            if (authority.isEmpty() || !seen.add(authority)) continue
            val name = meta.getString(META_NAME)?.trim()?.takeIf { it.isNotEmpty() } ?: "Music Extension"
            out.add(MusicSourceExt(authority = authority, name = name))
        }
        return out
    }

    suspend fun searchOnline(context: Context, query: String): JSONArray = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        val combined = JSONArray()
        if (trimmed.isEmpty()) return@withContext combined

        val exts = discoverMusicExtensions(context)
        for (ext in exts) {
            try {
                val uri = Uri.parse("content://${ext.authority}")
                val res = context.contentResolver.call(uri, "search", trimmed, null) ?: continue
                val jsonStr = res.getString("tracks_json").orEmpty()
                if (jsonStr.isBlank()) continue
                val arr = JSONArray(jsonStr)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val trackId = obj.optString("id", "").trim()
                    val trackUrl = obj.optString("url", "").trim().ifBlank { trackId }
                    if (trackUrl.isBlank()) continue
                    val title = obj.optString("title", "Unknown").trim()
                    val artist = obj.optString("artist", "Unknown Artist").trim()
                    val album = obj.optString("album", ext.name).trim()
                    val durMs = obj.optLong("duration_ms", 0L).takeIf { it > 0L }
                        ?: (obj.optLong("duration", 0L) * 1000L)
                    val artUrl = obj.optString("thumbnail", "").trim()
                        .ifBlank { obj.optString("artwork_url", "").trim() }
                    val encAuth = URLEncoder.encode(ext.authority, "UTF-8")
                    val encKey = URLEncoder.encode(trackUrl, "UTF-8")
                    combined.put(
                        JSONObject().apply {
                            put("id", "online:${ext.authority}:$trackUrl")
                            put("isOnline", true)
                            put("sourceName", ext.name)
                            put("authority", ext.authority)
                            put("trackKey", trackUrl)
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
        }
        combined
    }

    suspend fun resolveOnlineStream(
        context: Context,
        authority: String,
        trackKey: String
    ): ResolvedOnlineStream? = withContext(Dispatchers.IO) {
        // Only allow authorities that are actually registered MUSIC_EXTENSION providers
        val valid = discoverMusicExtensions(context).any { it.authority == authority }
        if (!valid) return@withContext null
        try {
            val uri = Uri.parse("content://$authority")
            val res = context.contentResolver.call(uri, "resolve", trackKey, null) ?: return@withContext null
            val streamUrl = res.getString("stream_url")?.trim().orEmpty()
            if (!streamUrl.startsWith("https://") && !streamUrl.startsWith("http://")) return@withContext null
            val headers = mutableMapOf<String, String>()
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
            ResolvedOnlineStream(url = streamUrl, headers = headers)
        } catch (_: Throwable) {
            null
        }
    }
}
