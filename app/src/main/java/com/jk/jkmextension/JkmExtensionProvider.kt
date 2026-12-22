package com.jk.jkmextension

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Implements JK Music Extension API v1 (`info`, `search`, `resolve`, `related`).
 */
class JkmExtensionProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        // Pre-warm InnerTubeX off the main thread so the first search/play is fast.
        Thread {
            try { YouTubeMusicClient.warmUp() } catch (_: Exception) {}
        }.start()
        return true
    }

    private fun serializeTracks(tracks: List<YouTubeMusicClient.TrackResult>): String {
        val arr = JSONArray()
        for (t in tracks) {
            val obj = JSONObject()
            obj.put("id", t.id)
            obj.put("title", t.title)
            obj.put("artist", t.artist)
            obj.put("album", t.album)
            obj.put("durationMs", t.durationMs)
            obj.put("artworkUrl", t.artworkUrl)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun serializeAlbums(albums: List<YouTubeMusicClient.AlbumResult>): String {
        val arr = JSONArray()
        for (a in albums) {
            val obj = JSONObject()
            obj.put("id", a.browseId)
            obj.put("title", a.title)
            obj.put("artist", a.artist)
            obj.put("year", a.year)
            obj.put("artworkUrl", a.artworkUrl)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun serializeMoodChips(chips: List<YouTubeMusicClient.MoodChipResult>): String {
        val arr = JSONArray()
        for (c in chips) {
            val obj = JSONObject()
            obj.put("title", c.title)
            obj.put("params", c.params)
            arr.put(obj)
        }
        return arr.toString()
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val result = Bundle()
        when (method) {
            "info" -> {
                result.putString("id", BuildConfig.APPLICATION_ID)
                result.putString("name", "JKM Extension")
                result.putString("version", BuildConfig.VERSION_NAME)
                result.putInt("version_code", BuildConfig.VERSION_CODE)
                result.putString("description", "Online music source extension for JK Music")
                result.putString(
                    "update_url",
                    "https://raw.githubusercontent.com/DARKBOYJYOTI/jkm-extension/main/update.json"
                )
                result.putBoolean("supports_search", true)
                result.putBoolean("supports_related", true)
                result.putBoolean("supports_home", true)
                result.putBoolean("supports_albums", true)
                result.putBoolean("supports_moods", true)
                result.putBoolean("supports_trending", true)
            }
            "home_mood_chips" -> {
                try {
                    val chips = YouTubeMusicClient.getHomeMoodChips()
                    result.putString("chips_json", serializeMoodChips(chips))
                } catch (e: Exception) {
                    result.putString("chips_json", "[]")
                    result.putString("error", e.message ?: "Home mood chips failed")
                }
            }
            "mood_tracks" -> {
                val params = arg?.trim().orEmpty()
                if (params.isBlank()) {
                    result.putString("tracks_json", "[]")
                    return result
                }
                try {
                    val limit = extras?.getInt("limit", 24)?.coerceIn(4, 40) ?: 24
                    val tracks = YouTubeMusicClient.getMoodTracks(params = params, limit = limit)
                    result.putString("tracks_json", serializeTracks(tracks))
                } catch (e: Exception) {
                    result.putString("tracks_json", "[]")
                    result.putString("error", e.message ?: "Mood tracks failed")
                }
            }
            "trending_tracks" -> {
                try {
                    val limit = extras?.getInt("limit", 20)?.coerceIn(4, 30) ?: 20
                    val tracks = YouTubeMusicClient.getTrendingTracks(limit = limit)
                    result.putString("tracks_json", serializeTracks(tracks))
                } catch (e: Exception) {
                    result.putString("tracks_json", "[]")
                    result.putString("error", e.message ?: "Trending tracks failed")
                }
            }
            "home_albums" -> {
                try {
                    val limit = extras?.getInt("limit", 18)?.coerceIn(4, 30) ?: 18
                    val albums = YouTubeMusicClient.getOnlineAlbums(limit = limit)
                    result.putString("albums_json", serializeAlbums(albums))
                } catch (e: Exception) {
                    result.putString("albums_json", "[]")
                    result.putString("error", e.message ?: "Home albums failed")
                }
            }
            "album_tracks" -> {
                val browseId = arg?.trim().orEmpty()
                if (browseId.isBlank()) {
                    result.putString("tracks_json", "[]")
                    return result
                }
                try {
                    val tracks = YouTubeMusicClient.getAlbumTracks(browseId)
                    result.putString("tracks_json", serializeTracks(tracks))
                } catch (e: Exception) {
                    result.putString("tracks_json", "[]")
                    result.putString("error", e.message ?: "Album tracks failed")
                }
            }
            "home_mix" -> {
                val seedIds = extras?.getStringArrayList("seed_ids").orEmpty()
                val seedQueries = extras?.getStringArrayList("seed_queries").orEmpty()
                val refreshNonce = extras?.getInt("refresh_nonce", 0) ?: 0
                try {
                    val tracks = YouTubeMusicClient.getHomeMix(
                        seedIds = seedIds,
                        seedQueries = seedQueries,
                        refreshNonce = refreshNonce
                    )
                    result.putString("tracks_json", serializeTracks(tracks))
                } catch (e: Exception) {
                    result.putString("tracks_json", "[]")
                    result.putString("error", e.message ?: "Home mix failed")
                }
            }
            "search" -> {
                val query = arg?.trim().orEmpty()
                if (query.isBlank()) {
                    result.putString("tracks_json", "[]")
                    return result
                }
                try {
                    val tracks = YouTubeMusicClient.searchSongs(query)
                    result.putString("tracks_json", serializeTracks(tracks))
                } catch (e: Exception) {
                    result.putString("tracks_json", "[]")
                    result.putString("error", e.message ?: "Search failed")
                }
            }
            "related" -> {
                val trackId = arg?.trim().orEmpty()
                if (trackId.isBlank()) {
                    result.putString("tracks_json", "[]")
                    return result
                }
                try {
                    val tracks = YouTubeMusicClient.getRelatedTracks(trackId)
                    result.putString("tracks_json", serializeTracks(tracks))
                } catch (e: Exception) {
                    result.putString("tracks_json", "[]")
                    result.putString("error", e.message ?: "Related tracks failed")
                }
            }
            "resolve" -> {
                val trackId = arg?.trim().orEmpty()
                if (trackId.isBlank()) {
                    result.putString("error", "Missing track identifier")
                    return result
                }
                val forceRefresh = extras?.getBoolean("force_refresh", false) == true
                try {
                    val resolved = YouTubeMusicClient.resolveAudioStream(trackId, forceRefresh)
                    if (resolved != null) {
                        result.putString("stream_url", resolved.streamUrl)
                        resolved.fallbackUrl?.let { result.putString("fallback_url", it) }
                        result.putString("user_agent", resolved.userAgent)
                        result.putLong("duration_ms", resolved.durationMs)
                        result.putString("artwork_url", resolved.artworkUrl)
                        if (resolved.title.isNotBlank()) result.putString("title", resolved.title)
                        if (resolved.artist.isNotBlank()) result.putString("artist", resolved.artist)
                    } else {
                        result.putString("error", "No playable audio stream found")
                    }
                } catch (e: Exception) {
                    result.putString("error", e.message ?: "Stream resolution failed")
                }
            }
            else -> {
                result.putString("error", "Unsupported method: $method")
            }
        }
        return result
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
