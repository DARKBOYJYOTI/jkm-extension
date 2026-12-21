package com.jk.serverextension

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Two-way IPC client talking to JK Media Player's `MediaSyncProvider`
 * so Liked songs, Recently Played, Most Played, Playlists, Last Played,
 * and Blacklisted folders/files stay synced between the phone app and Web UI.
 */
object PlayerSyncBridge {

    private val SYNC_URI = Uri.parse("content://com.jk.mediaplayer.sync.provider")
    private const val CACHE_TTL_MS = 4_000L

    data class SyncedPlaylist(
        val id: String,
        val name: String,
        val trackIds: List<Long>,
        val createdAt: Long
    )

    data class SyncedSession(
        val trackId: Long,
        val playlistIds: List<Long>,
        val index: Int,
        val source: String,
        val remoteTracks: Map<Long, JSONObject>,
        val positionMs: Long = 0L,
        val updatedAt: Long = 0L
    )

    data class PlayerSyncState(
        val available: Boolean = false,
        val favoriteIds: Set<Long> = emptySet(),
        val likedRemoteTracks: List<JSONObject> = emptyList(),
        val recentlyPlayedIds: List<Long> = emptyList(),
        val historyRemoteTracks: Map<Long, JSONObject> = emptyMap(),
        val playCounts: Map<Long, Int> = emptyMap(),
        val customPlaylists: List<SyncedPlaylist> = emptyList(),
        val playbackSession: SyncedSession? = null,
        val musicBlacklistedFolders: Set<String> = emptySet(),
        val musicBlacklistedFiles: Set<String> = emptySet(),
        val videoBlacklistedFolders: Set<String> = emptySet(),
        val videoBlacklistedFiles: Set<String> = emptySet(),
        val filterShortAudio: Boolean = true,
        val disabledExtensionPackages: Set<String> = emptySet(),
        val videoProgressByPath: Map<String, Long> = emptyMap()
    )

    @Volatile private var cachedState: PlayerSyncState? = null
    @Volatile private var cachedAtMs: Long = 0L

    fun invalidateCache() {
        cachedAtMs = 0L
    }

    fun getSyncState(context: Context, forceRefresh: Boolean = false): PlayerSyncState {
        val now = System.currentTimeMillis()
        val prev = cachedState
        if (!forceRefresh && prev != null && now - cachedAtMs < CACHE_TTL_MS) {
            return prev
        }
        val fresh = fetchSyncStateFromPlayer(context)
        cachedState = fresh
        cachedAtMs = System.currentTimeMillis()
        return fresh
    }

    private fun fetchSyncStateFromPlayer(context: Context): PlayerSyncState {
        return try {
            val res = context.contentResolver.call(SYNC_URI, "get_sync_state", null, null)
                ?: return PlayerSyncState(available = false)
            val raw = res.getString("json") ?: return PlayerSyncState(available = false)
            val root = JSONObject(raw)

            val favIds = LinkedHashSet<Long>()
            root.optJSONArray("favoriteIds")?.let { arr ->
                for (i in 0 until arr.length()) favIds.add(arr.optLong(i))
            }

            val likedRemote = ArrayList<JSONObject>()
            root.optJSONArray("likedRemoteTracks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { likedRemote.add(enrichRemoteTrackJson(it)) }
                }
            }

            val recentIds = ArrayList<Long>()
            root.optJSONArray("recentlyPlayedIds")?.let { arr ->
                for (i in 0 until arr.length()) recentIds.add(arr.optLong(i))
            }

            val historyRemote = HashMap<Long, JSONObject>()
            root.optJSONArray("historyRemoteTracks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val enriched = enrichRemoteTrackJson(o)
                    historyRemote[enriched.optLong("id")] = enriched
                }
            }

            val playCounts = HashMap<Long, Int>()
            root.optJSONObject("playCounts")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val id = k.toLongOrNull() ?: continue
                    val c = obj.optInt(k, 0)
                    if (c > 0) playCounts[id] = c
                }
            }

            val playlists = ArrayList<SyncedPlaylist>()
            root.optJSONArray("customPlaylists")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val ids = ArrayList<Long>()
                    o.optJSONArray("trackIds")?.let { tArr ->
                        for (j in 0 until tArr.length()) ids.add(tArr.optLong(j))
                    }
                    playlists.add(
                        SyncedPlaylist(
                            id = o.optString("id"),
                            name = o.optString("name", "Playlist"),
                            trackIds = ids,
                            createdAt = o.optLong("createdAt", 0L)
                        )
                    )
                }
            }

            val session = root.optJSONObject("playbackSession")?.let { s ->
                val trackId = s.optLong("trackId", 0L)
                if (trackId == 0L) null else {
                    val pIds = ArrayList<Long>()
                    s.optJSONArray("playlistIds")?.let { arr ->
                        for (i in 0 until arr.length()) pIds.add(arr.optLong(i))
                    }
                    val remMap = HashMap<Long, JSONObject>()
                    s.optJSONArray("remoteTracks")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val enriched = enrichRemoteTrackJson(o)
                            remMap[enriched.optLong("id")] = enriched
                        }
                    }
                    SyncedSession(
                        trackId = trackId,
                        playlistIds = pIds,
                        index = s.optInt("index", 0),
                        source = s.optString("source", "All Songs"),
                        remoteTracks = remMap,
                        positionMs = s.optLong("positionMs", 0L).coerceAtLeast(0L),
                        updatedAt = s.optLong("updatedAt", 0L)
                    )
                }
            }

            val videoProgressMap = HashMap<String, Long>()
            root.optJSONObject("videoProgress")?.let { vp ->
                val keys = vp.keys()
                while (keys.hasNext()) {
                    val pathKey = keys.next()
                    val posMs = vp.optLong(pathKey, 0L)
                    if (pathKey.isNotBlank() && posMs > 0L) {
                        videoProgressMap[pathKey] = posMs
                        val norm = normalizePath(pathKey)
                        if (norm.isNotBlank()) videoProgressMap[norm] = posMs
                    }
                }
            }

            PlayerSyncState(
                available = true,
                favoriteIds = favIds,
                likedRemoteTracks = likedRemote,
                recentlyPlayedIds = recentIds,
                historyRemoteTracks = historyRemote,
                playCounts = playCounts,
                customPlaylists = playlists,
                playbackSession = session,
                musicBlacklistedFolders = jsonArrayToSet(root.optJSONArray("musicBlacklistedFolders")),
                musicBlacklistedFiles = jsonArrayToSet(root.optJSONArray("musicBlacklistedFiles")),
                videoBlacklistedFolders = jsonArrayToSet(root.optJSONArray("videoBlacklistedFolders")),
                videoBlacklistedFiles = jsonArrayToSet(root.optJSONArray("videoBlacklistedFiles")),
                filterShortAudio = root.optBoolean("filterShortAudio", true),
                disabledExtensionPackages = jsonArrayToSet(root.optJSONArray("disabledExtensionPackages")),
                videoProgressByPath = videoProgressMap
            )
        } catch (_: Throwable) {
            PlayerSyncState(available = false)
        }
    }

    fun resolveVideoProgress(sync: PlayerSyncState, dataPath: String): Long {
        if (dataPath.isBlank()) return 0L
        return sync.videoProgressByPath[dataPath]
            ?: sync.videoProgressByPath[normalizePath(dataPath)]
            ?: 0L
    }

    fun saveVideoProgress(context: Context, path: String, positionMs: Long, durationMs: Long): Boolean {
        if (path.isBlank()) return false
        return try {
            val payload = JSONObject().apply {
                put("path", path)
                put("positionMs", positionMs.coerceAtLeast(0L))
                put("durationMs", durationMs.coerceAtLeast(0L))
            }.toString()
            val res = context.contentResolver.call(SYNC_URI, "save_video_progress", payload, null)
            invalidateCache()
            res?.getBoolean("ok", false) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun toggleFavorite(context: Context, trackJson: String): Boolean? {
        return try {
            val res = context.contentResolver.call(SYNC_URI, "toggle_favorite", trackJson, null)
            invalidateCache()
            if (res?.getBoolean("ok", false) == true) res.getBoolean("isFavorite", false) else null
        } catch (_: Throwable) {
            null
        }
    }

    fun recordPlay(context: Context, trackJson: String): Boolean {
        return try {
            val res = context.contentResolver.call(SYNC_URI, "record_play", trackJson, null)
            invalidateCache()
            res?.getBoolean("ok", false) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun savePlaybackSession(context: Context, sessionJson: String): Boolean {
        return try {
            val res = context.contentResolver.call(SYNC_URI, "save_playback_session", sessionJson, null)
            invalidateCache()
            res?.getBoolean("ok", false) == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun enrichRemoteTrackJson(raw: JSONObject): JSONObject {
        val copy = JSONObject(raw.toString())
        val auth = copy.optString("authority", "")
        val key = copy.optString("trackKey", "")
        if (auth.isNotBlank() && key.isNotBlank()) {
            copy.put("isOnline", true)
            copy.put(
                "streamUrl",
                "/api/v1/online/stream?authority=${Uri.encode(auth)}&key=${Uri.encode(key)}"
            )
        }
        return copy
    }

    private fun jsonArrayToSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        val set = HashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) set.add(s)
        }
        return set
    }

    @SuppressLint("SdCardPath")
    fun normalizePath(path: String): String {
        if (path.isBlank()) return ""
        var p = path.trim().replace('\\', '/')
        while (p.contains("//")) p = p.replace("//", "/")
        if (p.endsWith("/") && p.length > 1) p = p.substring(0, p.length - 1)
        val aliases = listOf("/data/media/0", "/storage/self/primary", "/storage/emulated/legacy", "/mnt/sdcard", "/sdcard")
        for (alias in aliases) {
            if (p.equals(alias, ignoreCase = true)) {
                p = "/storage/emulated/0"
                break
            } else if (p.startsWith("$alias/", ignoreCase = true)) {
                p = "/storage/emulated/0" + p.substring(alias.length)
                break
            }
        }
        return p
    }

    fun isPathBlacklisted(
        filePath: String,
        blacklistedFolders: Set<String>,
        blacklistedFiles: Set<String>
    ): Boolean {
        if (filePath.isBlank()) return false
        if (blacklistedFolders.isEmpty() && blacklistedFiles.isEmpty()) return false
        val normFile = normalizePath(filePath)
        val rawFile = filePath.replace('\\', '/').trimEnd('/')
        for (bf in blacklistedFiles) {
            if (bf.isBlank()) continue
            if (rawFile.equals(bf, ignoreCase = true) || normFile.equals(normalizePath(bf), ignoreCase = true)) {
                return true
            }
        }
        for (folder in blacklistedFolders) {
            if (folder.isBlank()) continue
            val normFolder = normalizePath(folder)
            if (normFile.equals(normFolder, ignoreCase = true)) return true
            val prefix = if (normFolder.endsWith("/")) normFolder else "$normFolder/"
            if (normFile.startsWith(prefix, ignoreCase = true)) return true
            val rawFolder = folder.replace('\\', '/').trimEnd('/')
            if (rawFile.equals(rawFolder, ignoreCase = true) || rawFile.startsWith("$rawFolder/", ignoreCase = true)) {
                return true
            }
        }
        return false
    }
}
