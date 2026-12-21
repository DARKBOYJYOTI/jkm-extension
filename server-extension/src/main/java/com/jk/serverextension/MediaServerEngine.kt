package com.jk.serverextension

import android.content.Context
import android.net.Uri
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Embedded Ktor CIO HTTP media server powering both the unified Svelte Web UI and
 * the versioned `/api/v1/` REST API (ready for future Desktop / TV / Mobile clients).
 */
class MediaServerEngine(private val context: Context) {

    private val repo = MediaLibraryRepository(context)
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private val resolvedStreamCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, OnlineExtensionBridge.ResolvedOnlineStream>>()
    private val artistArtNegativeCache = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var cachedOnlineHome: Pair<Long, String>? = null

    @Volatile var isRunning: Boolean = false
        private set

    @Volatile var activePort: Int = ServerConfig.DEFAULT_PORT
        private set

    companion object {
        private const val SESSION_COOKIE = "jk_session"

        fun getLocalIpAddress(): String {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
                var fallbackIp: String? = null
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (iface.isLoopback || !iface.isUp) continue
                    val name = iface.name.lowercase()
                    val isWifiLike = name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap")
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (isWifiLike) return ip
                            if (fallbackIp == null) fallbackIp = ip
                        }
                    }
                }
                return fallbackIp ?: "127.0.0.1"
            } catch (_: Throwable) {
                return "127.0.0.1"
            }
        }
    }

    fun getServerUrl(): String = "http://${getLocalIpAddress()}:$activePort"

    fun start(port: Int) {
        if (isRunning) return
        activePort = port.coerceIn(1024, 65535)
        val instance = embeddedServer(CIO, host = "0.0.0.0", port = activePort) {
            install(AutoHeadResponse)

            routing {
                // --- Public Health Endpoint ---
                get("/api/v1/health") {
                    applySecurityHeaders(call)
                    val clientIp = call.request.origin.remoteAddress
                    val flood = ServerSecurityManager.checkUnauthenticatedFlood(context, clientIp)
                    if (flood.blocked) {
                        call.response.header(HttpHeaders.RetryAfter, flood.retryAfterSeconds.toString())
                        call.respondJson(
                            JSONObject().apply {
                                put("ok", false)
                                put("error", "Too many requests. Please wait ${flood.retryAfterSeconds}s.")
                            },
                            HttpStatusCode.TooManyRequests
                        )
                        return@get
                    }
                    val json = JSONObject().apply {
                        put("ok", true)
                        put("name", "JK Media Server")
                        put("version", BuildConfig.VERSION_NAME)
                        put("apiVersion", 1)
                        put("authMode", "password")
                        put("localUrl", "http://${ServerConfig.MDNS_HOST}:$activePort")
                        put("musicEnabled", ServerConfig.isMusicEnabled(context))
                        put("videoEnabled", ServerConfig.isVideoEnabled(context))
                        put("hasPermissions", MediaLibraryRepository.hasMediaPermissions(context))
                    }
                    call.respondJson(json)
                }

                // --- Password Authentication (Bearer Token + HttpOnly SameSite=Strict Cookie) ---
                post("/api/v1/auth/pair") {
                    applySecurityHeaders(call)
                    val clientIp = call.request.origin.remoteAddress
                    val flood = ServerSecurityManager.checkUnauthenticatedFlood(context, clientIp)
                    if (flood.blocked) {
                        call.response.header(HttpHeaders.RetryAfter, flood.retryAfterSeconds.toString())
                        call.respondJson(
                            JSONObject().apply {
                                put("ok", false)
                                put("error", "Too many requests. Try again in ${flood.retryAfterSeconds}s.")
                                put("retryAfter", flood.retryAfterSeconds)
                            },
                            HttpStatusCode.TooManyRequests
                        )
                        return@post
                    }
                    val bodyText = try { call.receiveText() } catch (_: Throwable) { "{}" }
                    val req = try { JSONObject(bodyText) } catch (_: Throwable) { JSONObject() }
                    val password = req.optString("password", "").trim()
                    val deviceName = req.optString("deviceName", "Web Browser").trim()

                    when (val res = ServerSecurityManager.pairWithPassword(context, password, deviceName, clientIp)) {
                        is ServerSecurityManager.PairResult.RateLimited -> {
                            call.response.header(HttpHeaders.RetryAfter, res.retryAfterSeconds.toString())
                            val msg = if (res.serverPaused) {
                                "Server paused due to repeated failed attempts."
                            } else {
                                "Too many failed attempts. Try again in ${res.retryAfterSeconds}s."
                            }
                            call.respondJson(
                                JSONObject().apply {
                                    put("ok", false)
                                    put("error", msg)
                                    put("retryAfter", res.retryAfterSeconds)
                                },
                                HttpStatusCode.TooManyRequests
                            )
                        }
                        is ServerSecurityManager.PairResult.InvalidPassword -> {
                            kotlinx.coroutines.delay(350L)
                            call.respondJson(
                                JSONObject().apply {
                                    put("ok", false)
                                    put("error", "Invalid server password.")
                                },
                                HttpStatusCode.Unauthorized
                            )
                        }
                        is ServerSecurityManager.PairResult.Success -> {
                            call.response.cookies.append(
                                Cookie(
                                    name = SESSION_COOKIE,
                                    value = res.device.token,
                                    httpOnly = true,
                                    path = "/",
                                    extensions = mapOf("SameSite" to "Strict")
                                )
                            )
                            call.respondJson(
                                JSONObject().apply {
                                    put("ok", true)
                                    put("token", res.device.token)
                                    put("deviceId", res.device.id)
                                    put("deviceName", res.device.deviceName)
                                }
                            )
                        }
                    }
                }

                get("/api/v1/auth/session") {
                    applySecurityHeaders(call)
                    val token = extractToken(call)
                    val device = ServerSecurityManager.validateToken(token)
                    if (device == null) {
                        call.respondJson(
                            JSONObject().apply {
                                put("authenticated", false)
                            }
                        )
                        return@get
                    }
                    call.respondJson(
                        JSONObject().apply {
                            put("authenticated", true)
                            put("deviceId", device.id)
                            put("deviceName", device.deviceName)
                            put("musicEnabled", ServerConfig.isMusicEnabled(context))
                            put("videoEnabled", ServerConfig.isVideoEnabled(context))
                            put("serverVersion", BuildConfig.VERSION_NAME)
                        }
                    )
                }

                post("/api/v1/auth/logout") {
                    applySecurityHeaders(call)
                    val token = extractToken(call)
                    ServerSecurityManager.revokeByToken(token)
                    call.response.cookies.append(
                        Cookie(
                            name = SESSION_COOKIE,
                            value = "",
                            maxAge = 0,
                            httpOnly = true,
                            path = "/",
                            extensions = mapOf("SameSite" to "Strict")
                        )
                    )
                    call.respondJson(JSONObject().apply { put("ok", true) })
                }

                // --- Library Summary ---
                get("/api/v1/library/summary") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val refresh = call.request.queryParameters["refresh"] == "1"
                    val musicOn = ServerConfig.isMusicEnabled(context)
                    val videoOn = ServerConfig.isVideoEnabled(context)
                    val (tracks, videos) = withContext(Dispatchers.IO) {
                        val t = if (musicOn) repo.getTracks(refresh) else emptyList()
                        val v = if (videoOn) repo.getVideos(false) else emptyList()
                        t to v
                    }
                    val albums = tracks.map { it.album }.distinct().size
                    val artists = tracks.map { it.artist }.distinct().size
                    val folders = videos.map { it.folder }.distinct().size

                    call.respondJson(
                        JSONObject().apply {
                            put("musicEnabled", musicOn)
                            put("videoEnabled", videoOn)
                            put("trackCount", tracks.size)
                            put("albumCount", albums)
                            put("artistCount", artists)
                            put("videoCount", videos.size)
                            put("folderCount", folders)
                            put("recentTracks", repo.tracksToJsonArray(tracks.take(18)))
                            put("recentVideos", repo.videosToJsonArray(videos.take(12)))
                        }
                    )
                }

                // --- Music API ---
                get("/api/v1/music/tracks") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isMusicEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("error", "Music sharing is disabled") }, HttpStatusCode.Forbidden)
                        return@get
                    }
                    val q = call.request.queryParameters["q"]?.trim().orEmpty()
                    val album = call.request.queryParameters["album"]?.trim().orEmpty()
                    val artist = call.request.queryParameters["artist"]?.trim().orEmpty()
                    val refresh = call.request.queryParameters["refresh"] == "1"
                    var list = repo.getTracks(refresh)
                    if (album.isNotEmpty()) list = list.filter { it.album.equals(album, ignoreCase = true) }
                    if (artist.isNotEmpty()) list = list.filter { it.artist.equals(artist, ignoreCase = true) }
                    if (q.isNotEmpty()) {
                        list = list.filter {
                            it.title.contains(q, ignoreCase = true) ||
                                it.artist.contains(q, ignoreCase = true) ||
                                it.album.contains(q, ignoreCase = true)
                        }
                    }
                    call.respondJson(
                        JSONObject().apply {
                            put("total", list.size)
                            put("tracks", repo.tracksToJsonArray(list))
                        }
                    )
                }

                get("/api/v1/music/albums") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isMusicEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("albums", JSONArray()) })
                        return@get
                    }
                    val grouped = repo.getTracks().groupBy { it.album }
                    val arr = JSONArray()
                    grouped.entries.sortedBy { it.key.lowercase() }.forEach { (albumName, tracks) ->
                        val first = tracks.first()
                        arr.put(
                            JSONObject().apply {
                                put("name", albumName)
                                put("artist", first.artist)
                                put("trackCount", tracks.size)
                                put("artUrl", "/api/v1/art/audio/${first.id}")
                            }
                        )
                    }
                    call.respondJson(JSONObject().apply { put("albums", arr) })
                }

                get("/api/v1/music/artists") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isMusicEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("artists", JSONArray()) })
                        return@get
                    }
                    val grouped = repo.getTracks().groupBy { it.artist }
                    val arr = JSONArray()
                    grouped.entries.sortedBy { it.key.lowercase() }.forEach { (artistName, tracks) ->
                        val first = tracks.first()
                        val encodedArtist = java.net.URLEncoder.encode(artistName, "UTF-8")
                        arr.put(
                            JSONObject().apply {
                                put("name", artistName)
                                put("trackCount", tracks.size)
                                put("albumCount", tracks.map { it.album }.distinct().size)
                                put("artUrl", "/api/v1/art/artist?name=$encodedArtist&fallback=${first.id}")
                            }
                        )
                    }
                    call.respondJson(JSONObject().apply { put("artists", arr) })
                }

                // --- Videos API ---
                get("/api/v1/videos/folders") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isVideoEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("folders", JSONArray()) })
                        return@get
                    }
                    val grouped = repo.getVideos().groupBy { it.folder }
                    val arr = JSONArray()
                    grouped.entries.sortedBy { it.key.lowercase() }.forEach { (folderName, vids) ->
                        val first = vids.first()
                        arr.put(
                            JSONObject().apply {
                                put("name", folderName)
                                put("videoCount", vids.size)
                                put("thumbUrl", "/api/v1/art/video/${first.id}")
                            }
                        )
                    }
                    call.respondJson(JSONObject().apply { put("folders", arr) })
                }

                get("/api/v1/videos/list") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isVideoEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("error", "Video sharing is disabled") }, HttpStatusCode.Forbidden)
                        return@get
                    }
                    val folder = call.request.queryParameters["folder"]?.trim().orEmpty()
                    val q = call.request.queryParameters["q"]?.trim().orEmpty()
                    val refresh = call.request.queryParameters["refresh"] == "1"
                    var list = repo.getVideos(refresh)
                    if (folder.isNotEmpty()) list = list.filter { it.folder.equals(folder, ignoreCase = true) }
                    if (q.isNotEmpty()) {
                        list = list.filter {
                            it.title.contains(q, ignoreCase = true) ||
                                it.folder.contains(q, ignoreCase = true)
                        }
                    }
                    val sync = withContext(Dispatchers.IO) { PlayerSyncBridge.getSyncState(context, refresh) }
                    val arr = JSONArray()
                    for (v in list) {
                        val obj = repo.videoToJson(v)
                        val resumeMs = PlayerSyncBridge.resolveVideoProgress(sync, v.dataPath)
                        if (resumeMs > 0L) obj.put("resumePositionMs", resumeMs)
                        arr.put(obj)
                    }
                    call.respondJson(
                        JSONObject().apply {
                            put("total", list.size)
                            put("videos", arr)
                        }
                    )
                }

                // --- Online Music Extension Bridge API (YouTube Music / JKM Extension) ---
                get("/api/v1/online/status") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val exts = OnlineExtensionBridge.discoverMusicExtensions(context)
                    val arr = JSONArray()
                    exts.forEach { e ->
                        arr.put(JSONObject().apply {
                            put("authority", e.authority)
                            put("name", e.name)
                        })
                    }
                    call.respondJson(
                        JSONObject().apply {
                            put("available", exts.isNotEmpty() && ServerConfig.isMusicEnabled(context))
                            put("extensions", arr)
                        }
                    )
                }

                get("/api/v1/music/folders") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isMusicEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("folders", JSONArray()) })
                        return@get
                    }
                    val grouped = repo.getTracks().groupBy { it.folder }
                    val arr = JSONArray()
                    grouped.entries.sortedByDescending { it.value.size }.forEach { (folderName, tracks) ->
                        val first = tracks.first()
                        arr.put(
                            JSONObject().apply {
                                put("name", folderName)
                                put("trackCount", tracks.size)
                                put("artUrl", "/api/v1/art/audio/${first.id}")
                            }
                        )
                    }
                    call.respondJson(JSONObject().apply { put("folders", arr) })
                }

                get("/api/v1/online/home") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isMusicEnabled(context)) {
                        call.respondJson(JSONObject())
                        return@get
                    }
                    val nonce = call.request.queryParameters["nonce"]?.toIntOrNull() ?: 0
                    val now = System.currentTimeMillis()
                    if (nonce == 0) {
                        cachedOnlineHome?.takeIf { now - it.first < 10 * 60_000L }?.let {
                            call.respondText(it.second, ContentType.Application.Json)
                            return@get
                        }
                    }
                    val payload = coroutineScope {
                        val quickPicksDef = async { OnlineExtensionBridge.getHomeMix(context, nonce) }
                        val moodChipsDef = async { OnlineExtensionBridge.getMoodChips(context) }
                        val trendingDef = async { OnlineExtensionBridge.getTrendingTracks(context) }
                        val albumsDef = async { OnlineExtensionBridge.getHomeAlbums(context) }
                        JSONObject().apply {
                            put("quickPicks", quickPicksDef.await())
                            put("moodChips", moodChipsDef.await())
                            put("trending", trendingDef.await())
                            put("albums", albumsDef.await())
                        }.toString()
                    }
                    if (nonce == 0) {
                        cachedOnlineHome = now to payload
                    }
                    call.respondText(payload, ContentType.Application.Json)
                }

                get("/api/v1/online/mood") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val params = call.request.queryParameters["params"]?.trim().orEmpty()
                    val tracks = OnlineExtensionBridge.getMoodTracks(context, params)
                    call.respondJson(JSONObject().apply { put("tracks", tracks) })
                }

                get("/api/v1/online/album") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val id = call.request.queryParameters["id"]?.trim().orEmpty()
                    val tracks = OnlineExtensionBridge.getAlbumTracks(context, id)
                    call.respondJson(JSONObject().apply { put("tracks", tracks) })
                }

                get("/api/v1/online/related") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val authority = call.request.queryParameters["authority"]?.trim().orEmpty()
                    val key = call.request.queryParameters["key"]?.trim().orEmpty()
                    val tracks = OnlineExtensionBridge.getRelatedTracks(context, authority, key)
                    call.respondJson(JSONObject().apply { put("tracks", tracks) })
                }

                get("/api/v1/online/search") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isMusicEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("tracks", JSONArray()) })
                        return@get
                    }
                    val q = call.request.queryParameters["q"]?.trim().orEmpty()
                    val tracks = OnlineExtensionBridge.searchOnline(context, q)
                    call.respondJson(
                        JSONObject().apply {
                            put("total", tracks.length())
                            put("tracks", tracks)
                        }
                    )
                }

                get("/api/v1/online/stream") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isMusicEnabled(context)) {
                        call.respondText("Forbidden", status = HttpStatusCode.Forbidden)
                        return@get
                    }
                    val authority = call.request.queryParameters["authority"]?.trim().orEmpty()
                    val key = call.request.queryParameters["key"]?.trim().orEmpty()
                    if (authority.isEmpty() || key.isEmpty()) {
                        call.respondText("Missing params", status = HttpStatusCode.BadRequest)
                        return@get
                    }
                    val cacheKey = "$authority|$key"
                    val now = System.currentTimeMillis()
                    val cached = resolvedStreamCache[cacheKey]?.takeIf { now - it.first < 15 * 60_000L }?.second
                    val resolved = cached ?: OnlineExtensionBridge.resolveOnlineStream(context, authority, key)?.also {
                        resolvedStreamCache[cacheKey] = now to it
                    }
                    if (resolved == null) {
                        call.respondText("Unable to resolve online stream", status = HttpStatusCode.BadGateway)
                        return@get
                    }
                    proxyRemoteStreamWithRange(call, resolved)
                }

                // --- Two-Way Device Sync API (Liked, Recents, Most Played, Playlists, Last Played) ---
                get("/api/v1/sync/state") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val force = call.request.queryParameters["refresh"] == "1"
                    val sync = withContext(Dispatchers.IO) { PlayerSyncBridge.getSyncState(context, force) }
                    val localTracks = if (ServerConfig.isMusicEnabled(context)) repo.getTracks(force) else emptyList()
                    val localById = localTracks.associateBy { it.id }

                    // 1. Liked tracks (local + remote)
                    val likedArr = JSONArray()
                    val seenLiked = HashSet<Long>()
                    for (r in sync.likedRemoteTracks) {
                        val id = r.optLong("id")
                        if (seenLiked.add(id)) likedArr.put(r)
                    }
                    for (id in sync.favoriteIds) {
                        if (seenLiked.contains(id)) continue
                        localById[id]?.let {
                            seenLiked.add(id)
                            likedArr.put(repo.trackToJson(it))
                        }
                    }

                    // 2. Recently played (local + remote in exact app order)
                    val recentArr = JSONArray()
                    for (id in sync.recentlyPlayedIds) {
                        val local = localById[id]
                        if (local != null) {
                            recentArr.put(repo.trackToJson(local))
                        } else {
                            sync.historyRemoteTracks[id]?.let { recentArr.put(it) }
                        }
                    }

                    // 3. Most played (sorted by playCount DESC)
                    val mostPlayedArr = JSONArray()
                    sync.playCounts.entries
                        .sortedByDescending { it.value }
                        .take(60)
                        .forEach { (id, count) ->
                            val local = localById[id]
                            if (local != null) {
                                mostPlayedArr.put(repo.trackToJson(local).put("playCount", count))
                            } else {
                                sync.historyRemoteTracks[id]?.let { rem ->
                                    mostPlayedArr.put(JSONObject(rem.toString()).put("playCount", count))
                                }
                            }
                        }

                    // 4. Last added (most recently added local tracks)
                    val lastAddedArr = repo.tracksToJsonArray(localTracks.take(60))

                    // 5. Device custom playlists
                    val playlistsArr = JSONArray()
                    for (pl in sync.customPlaylists) {
                        val plTracks = JSONArray()
                        var firstArt = ""
                        for (tid in pl.trackIds) {
                            val local = localById[tid]
                            if (local != null) {
                                val j = repo.trackToJson(local)
                                if (firstArt.isEmpty()) firstArt = j.optString("artUrl")
                                plTracks.put(j)
                            } else {
                                sync.historyRemoteTracks[tid]?.let { rem ->
                                    if (firstArt.isEmpty()) firstArt = rem.optString("artUrl")
                                    plTracks.put(rem)
                                }
                            }
                        }
                        playlistsArr.put(
                            JSONObject().apply {
                                put("id", pl.id)
                                put("name", pl.name)
                                put("trackCount", plTracks.length())
                                put("artUrl", firstArt)
                                put("tracks", plTracks)
                            }
                        )
                    }

                    // 6. Last played session
                    val lastSessionObj = sync.playbackSession?.let { s ->
                        val qArr = JSONArray()
                        for (tid in s.playlistIds) {
                            val local = localById[tid]
                            if (local != null) {
                                qArr.put(repo.trackToJson(local))
                            } else {
                                (s.remoteTracks[tid] ?: sync.historyRemoteTracks[tid])?.let { qArr.put(it) }
                            }
                        }
                        if (qArr.length() == 0) {
                            localById[s.trackId]?.let { qArr.put(repo.trackToJson(it)) }
                                ?: (s.remoteTracks[s.trackId] ?: sync.historyRemoteTracks[s.trackId])?.let { qArr.put(it) }
                        }
                        if (qArr.length() == 0) null else {
                            JSONObject().apply {
                                put("trackId", s.trackId)
                                put("index", s.index.coerceIn(0, (qArr.length() - 1).coerceAtLeast(0)))
                                put("source", s.source)
                                put("positionMs", s.positionMs)
                                put("updatedAt", s.updatedAt)
                                put("queue", qArr)
                            }
                        }
                    }

                    val videoProgressObj = JSONObject()
                    if (ServerConfig.isVideoEnabled(context) && sync.videoProgressByPath.isNotEmpty()) {
                        for (v in repo.getVideos(false)) {
                            val pos = PlayerSyncBridge.resolveVideoProgress(sync, v.dataPath)
                            if (pos > 0L) videoProgressObj.put(v.id.toString(), pos)
                        }
                    }

                    call.respondJson(
                        JSONObject().apply {
                            put("synced", sync.available)
                            put("likedTracks", likedArr)
                            put("recentlyPlayed", recentArr)
                            put("mostPlayed", mostPlayedArr)
                            put("lastAdded", lastAddedArr)
                            put("playlists", playlistsArr)
                            put("videoProgress", videoProgressObj)
                            if (lastSessionObj != null) put("lastPlayed", lastSessionObj)
                        }
                    )
                }

                post("/api/v1/sync/like") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@post
                    val body = try { call.receiveText() } catch (_: Throwable) { "{}" }
                    val isFav = withContext(Dispatchers.IO) { PlayerSyncBridge.toggleFavorite(context, body) }
                    call.respondJson(
                        JSONObject().apply {
                            put("ok", isFav != null)
                            if (isFav != null) put("isFavorite", isFav)
                        }
                    )
                }

                post("/api/v1/sync/play") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@post
                    val body = try { call.receiveText() } catch (_: Throwable) { "{}" }
                    val ok = withContext(Dispatchers.IO) { PlayerSyncBridge.recordPlay(context, body) }
                    call.respondJson(JSONObject().apply { put("ok", ok) })
                }

                post("/api/v1/sync/session") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@post
                    val body = try { call.receiveText() } catch (_: Throwable) { "{}" }
                    val ok = withContext(Dispatchers.IO) { PlayerSyncBridge.savePlaybackSession(context, body) }
                    call.respondJson(JSONObject().apply { put("ok", ok) })
                }

                post("/api/v1/sync/video-progress") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@post
                    if (!ServerConfig.isVideoEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("ok", false) }, HttpStatusCode.Forbidden)
                        return@post
                    }
                    val body = try { call.receiveText() } catch (_: Throwable) { "{}" }
                    val ok = withContext(Dispatchers.IO) {
                        val obj = try { JSONObject(body) } catch (_: Throwable) { JSONObject() }
                        val videoId = obj.optLong("videoId", 0L)
                        val positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L)
                        val durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L)
                        val video = repo.getVideos(false).firstOrNull { it.id == videoId }
                        if (video != null && video.dataPath.isNotBlank()) {
                            PlayerSyncBridge.saveVideoProgress(
                                context = context,
                                path = video.dataPath,
                                positionMs = positionMs,
                                durationMs = if (durationMs > 0L) durationMs else video.durationMs
                            )
                        } else {
                            false
                        }
                    }
                    call.respondJson(JSONObject().apply { put("ok", ok) })
                }

                // --- Devices API ---
                get("/api/v1/devices") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    call.respondText(
                        "{\"devices\":${ServerSecurityManager.devicesToJson()}}",
                        ContentType.Application.Json
                    )
                }

                // --- Artwork & Thumbnails ---
                get("/api/v1/art/audio/{id}") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respondText("Bad ID", status = HttpStatusCode.BadRequest)
                    val bytes = withContext(Dispatchers.IO) { repo.getAudioArtworkBytes(id) }
                    if (bytes == null) {
                        call.respondText("Not Found", status = HttpStatusCode.NotFound)
                    } else {
                        call.response.header(HttpHeaders.CacheControl, "private, no-store")
                        call.respondBytes(bytes, ContentType.Image.JPEG)
                    }
                }

                get("/api/v1/art/video/{id}") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respondText("Bad ID", status = HttpStatusCode.BadRequest)
                    val bytes = withContext(Dispatchers.IO) { repo.getVideoThumbnailBytes(id) }
                    if (bytes == null) {
                        call.respondText("Not Found", status = HttpStatusCode.NotFound)
                    } else {
                        call.response.header(HttpHeaders.CacheControl, "private, no-store")
                        call.respondBytes(bytes, ContentType.Image.JPEG)
                    }
                }

                // --- Web-Fetched Artist Photo (Deezer -> iTunes -> Disk Cache -> Local Album Fallback) ---
                get("/api/v1/art/artist") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val name = call.request.queryParameters["name"]?.trim().orEmpty()
                    val fallbackId = call.request.queryParameters["fallback"]?.toLongOrNull()
                    val bytes = withContext(Dispatchers.IO) {
                        fetchArtistArtworkBytes(name)
                            ?: fallbackId?.let { repo.getAudioArtworkBytes(it) }
                    }
                    if (bytes == null) {
                        call.respondText("Not Found", status = HttpStatusCode.NotFound)
                    } else {
                        call.response.header(HttpHeaders.CacheControl, "private, no-store")
                        call.respondBytes(bytes, ContentType.Image.JPEG)
                    }
                }

                // --- Video Audio & Subtitle Track Discovery ---
                get("/api/v1/videos/{id}/tracks") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isVideoEnabled(context)) {
                        call.respondJson(JSONObject().apply { put("error", "Video sharing is disabled") }, HttpStatusCode.Forbidden)
                        return@get
                    }
                    val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respondText("Bad ID", status = HttpStatusCode.BadRequest)
                    val video = repo.findVideo(id) ?: return@get call.respondText("Not Found", status = HttpStatusCode.NotFound)
                    val info = withContext(Dispatchers.IO) {
                        VideoTrackExtractor.inspectVideoTracks(context, video.id, video.contentUri, video.dataPath)
                    }
                    call.respondJson(info)
                }

                // --- Subtitles (WebVTT: external SRT/VTT + embedded MKV/MP4 tracks) ---
                get("/api/v1/subtitles/video/{id}") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respondText("Bad ID", status = HttpStatusCode.BadRequest)
                    val extIdx = call.request.queryParameters["ext"]?.toIntOrNull()
                    val embIdx = call.request.queryParameters["embedded"]?.toIntOrNull()
                    val ffSubIdx = call.request.queryParameters["ffsub"]?.toIntOrNull()
                    val vtt = withContext(Dispatchers.IO) { repo.getVideoSubtitleWebVtt(id, extIdx, embIdx, ffSubIdx) }
                    if (vtt == null) {
                        call.respondText("Not Found", status = HttpStatusCode.NotFound)
                    } else {
                        call.respondText(vtt, ContentType.parse("text/vtt; charset=utf-8"))
                    }
                }

                // --- Single-Stream Live Fragmented MP4 Remux (-c:v copy -c:a aac) for E-AC3/AC3/DTS & Audio Switching ---
                get("/api/v1/stream/video/{id}/remux") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isVideoEnabled(context)) {
                        call.respondText("Forbidden", status = HttpStatusCode.Forbidden)
                        return@get
                    }
                    val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respondText("Bad ID", status = HttpStatusCode.BadRequest)
                    val audioTrackIdx = call.request.queryParameters["audio"]?.toIntOrNull() ?: -1
                    val startSec = (call.request.queryParameters["start"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
                    val video = repo.findVideo(id) ?: return@get call.respondText("Not Found", status = HttpStatusCode.NotFound)

                    val live = withContext(Dispatchers.IO) {
                        VideoTrackExtractor.startLiveRemuxMp4Pipe(
                            context = context,
                            contentUri = video.contentUri,
                            dataPath = video.dataPath,
                            audioTrackIndex = audioTrackIdx,
                            startSec = startSec
                        )
                    }
                    if (live == null) {
                        call.respondText("Unable to start live remux", status = HttpStatusCode.UnsupportedMediaType)
                        return@get
                    }

                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    try {
                        call.respondOutputStream(contentType = ContentType.Video.MP4, status = HttpStatusCode.OK) {
                            withContext(Dispatchers.IO) {
                                FileInputStream(live.pipePath).use { fis ->
                                    val buf = ByteArray(32 * 1024)
                                    while (true) {
                                        val read = fis.read(buf)
                                        if (read <= 0) break
                                        write(buf, 0, read)
                                        flush()
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        // Browser closed stream (seek / close) — cancel FFmpeg immediately below
                    } finally {
                        live.close()
                    }
                }

                // --- Live Streaming / Extracted Audio Track for Videos (Instant-start FFmpeg pipe for E-AC3/AC3/DTS!) ---
                get("/api/v1/stream/video/{id}/audio/{trackIndex}") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isVideoEnabled(context)) {
                        call.respondText("Forbidden", status = HttpStatusCode.Forbidden)
                        return@get
                    }
                    val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respondText("Bad ID", status = HttpStatusCode.BadRequest)
                    val trackIdx = call.parameters["trackIndex"]?.toIntOrNull() ?: return@get call.respondText("Bad track", status = HttpStatusCode.BadRequest)
                    val startSec = (call.request.queryParameters["start"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
                    val video = repo.findVideo(id) ?: return@get call.respondText("Not Found", status = HttpStatusCode.NotFound)

                    // Fast path for native AAC/MP3 tracks: MediaMuxer remux + full HTTP Range seeking
                    if (VideoTrackExtractor.isDirectCopyAudioTrack(context, video.contentUri, trackIdx)) {
                        val extracted = withContext(Dispatchers.IO) {
                            VideoTrackExtractor.getOrExtractAudioTrack(context, video.id, video.contentUri, video.dataPath, trackIdx)
                        }
                        if (extracted != null) {
                            streamContentUriWithRange(
                                call,
                                Uri.fromFile(extracted.file),
                                extracted.mimeType,
                                extracted.file.length()
                            )
                            return@get
                        }
                    }

                    // Instant-start live FFmpeg streaming transcode (E-AC3 / AC3 / DTS / TrueHD / Opus / FLAC -> live MP3)
                    val live = withContext(Dispatchers.IO) {
                        VideoTrackExtractor.startLiveAudioPipe(
                            context = context,
                            contentUri = video.contentUri,
                            dataPath = video.dataPath,
                            trackIndex = trackIdx,
                            startSec = startSec
                        )
                    }
                    if (live == null) {
                        call.respondJson(
                            JSONObject().apply {
                                put("ok", false)
                                put("error", "Unable to start live audio stream. Use Copy Stream URL for VLC / MPV.")
                            },
                            HttpStatusCode.UnsupportedMediaType
                        )
                        return@get
                    }

                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    try {
                        call.respondOutputStream(contentType = ContentType.Audio.MPEG, status = HttpStatusCode.OK) {
                            withContext(Dispatchers.IO) {
                                FileInputStream(live.pipePath).use { fis ->
                                    val buf = ByteArray(16 * 1024)
                                    while (true) {
                                        val read = fis.read(buf)
                                        if (read <= 0) break
                                        write(buf, 0, read)
                                        flush()
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        // Browser closed stream (seek / pause / close) — cancel FFmpeg immediately below
                    } finally {
                        live.close()
                    }
                }

                // --- HTTP Range Streaming (RFC 7233 206 Partial Content) ---
                get("/api/v1/stream/audio/{id}") {
                    applySecurityHeaders(call)
                    requireAuth(call) ?: return@get
                    if (!ServerConfig.isMusicEnabled(context)) {
                        call.respondText("Forbidden", status = HttpStatusCode.Forbidden)
                        return@get
                    }
                    val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respondText("Bad ID", status = HttpStatusCode.BadRequest)
                    val track = repo.findTrack(id) ?: return@get call.respondText("Not Found", status = HttpStatusCode.NotFound)
                    streamContentUriWithRange(call, track.contentUri, track.mimeType, track.sizeBytes)
                }

                get("/api/v1/stream/video/{id}") {
                    applySecurityHeaders(call)
                    requireAuth(call, allowQueryToken = true) ?: return@get
                    if (!ServerConfig.isVideoEnabled(context)) {
                        call.respondText("Forbidden", status = HttpStatusCode.Forbidden)
                        return@get
                    }
                    val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respondText("Bad ID", status = HttpStatusCode.BadRequest)
                    val video = repo.findVideo(id) ?: return@get call.respondText("Not Found", status = HttpStatusCode.NotFound)
                    streamContentUriWithRange(call, video.contentUri, video.mimeType, video.sizeBytes)
                }

                // --- Static Svelte 5 Web UI (embedded in assets/web/) ---
                get("/") {
                    serveWebAsset(call, "index.html")
                }
                get("/{path...}") {
                    val segments = call.parameters.getAll("path").orEmpty()
                    val joined = segments.joinToString("/")
                    if (joined.startsWith("api/")) {
                        call.respondJson(JSONObject().apply { put("error", "Not found") }, HttpStatusCode.NotFound)
                        return@get
                    }
                    // Reject path traversal
                    if (joined.contains("..") || joined.startsWith("/")) {
                        call.respondText("Forbidden", status = HttpStatusCode.Forbidden)
                        return@get
                    }
                    if (!serveWebAsset(call, joined)) {
                        // SPA fallback to index.html
                        serveWebAsset(call, "index.html")
                    }
                }
            }
        }
        instance.start(wait = false)
        server = instance
        isRunning = true
    }

    fun stop() {
        isRunning = false
        try {
            server?.stop(gracePeriodMillis = 300, timeoutMillis = 1000)
        } catch (_: Throwable) {
        }
        server = null
    }

    private fun applySecurityHeaders(call: ApplicationCall) {
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("X-Frame-Options", "DENY")
        call.response.header("Referrer-Policy", "no-referrer")
    }

    private fun extractToken(call: ApplicationCall, allowQueryToken: Boolean = false): String? {
        val authHeader = call.request.headers[HttpHeaders.Authorization]
        if (!authHeader.isNullOrBlank() && authHeader.startsWith("Bearer ", ignoreCase = true)) {
            return authHeader.substring(7).trim()
        }
        call.request.cookies[SESSION_COOKIE]?.takeIf { it.isNotBlank() }?.let { return it }
        if (allowQueryToken) {
            call.request.queryParameters["token"]?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private suspend fun requireAuth(
        call: ApplicationCall,
        allowQueryToken: Boolean = false
    ): ServerSecurityManager.PairedDevice? {
        val token = extractToken(call, allowQueryToken = allowQueryToken)
        val device = ServerSecurityManager.validateToken(token)
        if (device == null) {
            val clientIp = call.request.origin.remoteAddress
            val flood = ServerSecurityManager.checkUnauthenticatedFlood(context, clientIp)
            if (flood.blocked) {
                call.response.header(HttpHeaders.RetryAfter, flood.retryAfterSeconds.toString())
                call.respondJson(
                    JSONObject().apply {
                        put("ok", false)
                        put("error", "Too many unauthorized requests. Try again in ${flood.retryAfterSeconds}s.")
                    },
                    HttpStatusCode.TooManyRequests
                )
                return null
            }
            call.respondJson(
                JSONObject().apply {
                    put("ok", false)
                    put("error", "Authentication required")
                },
                HttpStatusCode.Unauthorized
            )
            return null
        }
        return device
    }

    private suspend fun ApplicationCall.respondJson(
        json: JSONObject,
        status: HttpStatusCode = HttpStatusCode.OK
    ) {
        respondText(json.toString(), ContentType.Application.Json, status)
    }

    private suspend fun streamContentUriWithRange(
        call: ApplicationCall,
        uri: Uri,
        mimeType: String,
        fallbackSize: Long
    ) {
        val pfd = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openFileDescriptor(uri, "r")
            } catch (_: Throwable) {
                null
            }
        }
        if (pfd == null) {
            call.respondText("Unable to open media", status = HttpStatusCode.NotFound)
            return
        }

        val totalLength = pfd.statSize.takeIf { it > 0L } ?: fallbackSize
        val contentType = try { ContentType.parse(mimeType) } catch (_: Throwable) { ContentType.Application.OctetStream }
        val rangeHeader = call.request.headers[HttpHeaders.Range]

        var start = 0L
        var end = (totalLength - 1L).coerceAtLeast(0L)
        var isPartial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=") && totalLength > 0L) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val startPart = spec.substring(0, dash).trim()
                val endPart = spec.substring(dash + 1).trim()
                if (startPart.isEmpty()) {
                    val suffix = endPart.toLongOrNull() ?: 0L
                    start = (totalLength - suffix).coerceAtLeast(0L)
                    end = totalLength - 1L
                } else {
                    start = startPart.toLongOrNull() ?: 0L
                    end = endPart.toLongOrNull()?.coerceAtMost(totalLength - 1L) ?: (totalLength - 1L)
                }
                if (start > end || start >= totalLength) {
                    try { pfd.close() } catch (_: Throwable) {}
                    call.response.header(HttpHeaders.ContentRange, "bytes */$totalLength")
                    call.respondText("Range Not Satisfiable", status = HttpStatusCode.RequestedRangeNotSatisfiable)
                    return
                }
                isPartial = true
            }
        }

        val bytesToSend = if (totalLength > 0L) (end - start + 1L) else -1L
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        if (bytesToSend >= 0L) {
            call.response.header(HttpHeaders.ContentLength, bytesToSend.toString())
        }
        if (isPartial) {
            call.response.header(HttpHeaders.ContentRange, "bytes $start-$end/$totalLength")
        }
        val status = if (isPartial) HttpStatusCode.PartialContent else HttpStatusCode.OK

        try {
            call.respondOutputStream(contentType = contentType, status = status) {
                withContext(Dispatchers.IO) {
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        if (start > 0L) {
                            fis.channel.position(start)
                        }
                        val buffer = ByteArray(64 * 1024)
                        var remaining = if (bytesToSend >= 0L) bytesToSend else Long.MAX_VALUE
                        while (remaining > 0L) {
                            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                            val read = fis.read(buffer, 0, toRead)
                            if (read <= 0) break
                            write(buffer, 0, read)
                            remaining -= read
                        }
                        flush()
                    }
                }
            }
        } catch (_: Throwable) {
            // Client closed connection mid-stream (normal during browser seek)
        } finally {
            try { pfd.close() } catch (_: Throwable) {}
        }
    }

    private suspend fun proxyRemoteStreamWithRange(
        call: ApplicationCall,
        resolved: OnlineExtensionBridge.ResolvedOnlineStream
    ) {
        val rangeHeader = call.request.headers[HttpHeaders.Range]
        val conn = withContext(Dispatchers.IO) {
            try {
                (java.net.URL(resolved.url).openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    resolved.headers.forEach { (k, v) ->
                        if (k.isNotBlank() && v.isNotBlank()) setRequestProperty(k, v)
                    }
                    if (!rangeHeader.isNullOrBlank()) {
                        setRequestProperty("Range", rangeHeader)
                    }
                    connect()
                }
            } catch (_: Throwable) {
                null
            }
        }
        if (conn == null) {
            call.respondText("Upstream stream error", status = HttpStatusCode.BadGateway)
            return
        }
        try {
            val code = conn.responseCode
            val contentType = try {
                ContentType.parse(conn.contentType ?: "audio/mp4")
            } catch (_: Throwable) {
                ContentType.Application.OctetStream
            }
            conn.getHeaderField("Content-Range")?.let { call.response.header(HttpHeaders.ContentRange, it) }
            conn.getHeaderField("Content-Length")?.let { call.response.header(HttpHeaders.ContentLength, it) }
            call.response.header(HttpHeaders.AcceptRanges, "bytes")
            val status = HttpStatusCode.fromValue(code)
            call.respondOutputStream(contentType = contentType, status = status) {
                withContext(Dispatchers.IO) {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.use { input ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            write(buf, 0, r)
                        }
                        flush()
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
    }

    private suspend fun serveWebAsset(call: ApplicationCall, relativePath: String): Boolean {
        val assetPath = "web/${relativePath.trimStart('/')}"
        val bytes = withContext(Dispatchers.IO) {
            try {
                context.assets.open(assetPath).use { it.readBytes() }
            } catch (_: Throwable) {
                null
            }
        } ?: return false

        applySecurityHeaders(call)
        val mime = when (relativePath.substringAfterLast('.', "").lowercase()) {
            "html" -> ContentType.Text.Html
            "js", "mjs" -> ContentType.Application.JavaScript
            "css" -> ContentType.Text.CSS
            "svg" -> ContentType.Image.SVG
            "png" -> ContentType.Image.PNG
            "jpg", "jpeg" -> ContentType.Image.JPEG
            "webp" -> ContentType.parse("image/webp")
            "json" -> ContentType.Application.Json
            "woff2" -> ContentType.parse("font/woff2")
            "ico" -> ContentType.parse("image/x-icon")
            else -> ContentType.Application.OctetStream
        }
        if (relativePath.startsWith("assets/")) {
            call.response.header(HttpHeaders.CacheControl, "public, max-age=31536000, immutable")
        } else {
            call.response.header(HttpHeaders.CacheControl, "no-cache")
        }
        call.respondBytes(bytes, mime)
        return true
    }

    private fun fetchArtistArtworkBytes(rawArtist: String): ByteArray? {
        val primary = rawArtist
            .split(Regex("(?i)\\s*(?:,|&|feat\\.?|ft\\.?|featuring|;|/|\\|)\\s*"))
            .firstOrNull()
            ?.trim()
            .orEmpty()
        if (primary.isBlank() || primary.equals("<unknown>", ignoreCase = true) ||
            primary.equals("unknown artist", ignoreCase = true) || primary.equals("unknown", ignoreCase = true)
        ) {
            return null
        }

        val key = primary.lowercase()
        val cacheDir = java.io.File(context.cacheDir, "artist_art_cache").apply { mkdirs() }
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        val cacheFile = java.io.File(cacheDir, "$hash.jpg")
        if (cacheFile.exists() && cacheFile.length() > 256) {
            return try { cacheFile.readBytes() } catch (_: Throwable) { null }
        }

        val now = System.currentTimeMillis()
        val lastFail = artistArtNegativeCache[key]
        if (lastFail != null && now - lastFail < 10 * 60 * 1000L) {
            return null
        }

        val encoded = java.net.URLEncoder.encode(primary, "UTF-8")
        var imageUrl: String? = null

        // 1. Deezer public artist search API (real circular artist portraits)
        try {
            val deezerText = httpGetText("https://api.deezer.com/search/artist?q=$encoded&limit=1")
            if (!deezerText.isNullOrBlank()) {
                val data = JSONObject(deezerText).optJSONArray("data")
                if (data != null && data.length() > 0) {
                    val obj = data.getJSONObject(0)
                    val pic = obj.optString("picture_big").ifBlank { obj.optString("picture_medium") }
                    if (pic.startsWith("http")) imageUrl = pic
                }
            }
        } catch (_: Throwable) {}

        // 2. Fallback: iTunes artist top album artwork
        if (imageUrl == null) {
            try {
                val itunesText = httpGetText("https://itunes.apple.com/search?term=$encoded&entity=album&limit=1")
                if (!itunesText.isNullOrBlank()) {
                    val results = JSONObject(itunesText).optJSONArray("results")
                    if (results != null && results.length() > 0) {
                        val art100 = results.getJSONObject(0).optString("artworkUrl100")
                        if (art100.startsWith("http")) {
                            imageUrl = art100.replace("100x100bb", "300x300bb")
                        }
                    }
                }
            } catch (_: Throwable) {}
        }

        if (imageUrl == null) {
            artistArtNegativeCache[key] = now
            return null
        }

        val imgBytes = httpGetBytes(imageUrl)
        if (imgBytes != null && imgBytes.size > 256) {
            try { cacheFile.writeBytes(imgBytes) } catch (_: Throwable) {}
            artistArtNegativeCache.remove(key)
            return imgBytes
        }

        artistArtNegativeCache[key] = now
        return null
    }

    private fun httpGetText(urlStr: String): String? {
        var conn: java.net.HttpURLConnection? = null
        return try {
            conn = (java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 5000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "JKMediaServer/1.0")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpGetBytes(urlStr: String): ByteArray? {
        var conn: java.net.HttpURLConnection? = null
        return try {
            conn = (java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 6000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "JKMediaServer/1.0")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { it.readBytes() }
            } else null
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
