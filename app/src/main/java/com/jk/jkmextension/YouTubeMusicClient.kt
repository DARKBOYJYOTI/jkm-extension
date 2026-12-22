package com.jk.jkmextension

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeLocale
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pure Metrolist InnerTubeX client powering Search (songs + videos), Up Next / Radio queue,
 * and multi-client stream extraction with QuackJS deciphering.
 */
object YouTubeMusicClient {

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"

    // YouTube Music WEB_REMIX search filter params (matching Metrolist)
    private const val FILTER_SONGS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
    private const val FILTER_VIDEOS = "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"

    private val warmupExecutor = Executors.newSingleThreadExecutor()

    /**
     * Zero-overhead IPv4-first system DNS: preserves Android's native DNS cache and local ISP
     * Google Global Cache (GGC) routing while preventing Airtel 5G IPv6-vs-IPv4 HTTP 403 errors.
     */
    private val ipv4FirstDns = object : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            return okhttp3.Dns.SYSTEM.lookup(hostname).sortedBy { addr ->
                if (addr is java.net.Inet4Address) 0 else 1
            }
        }
    }

    private data class CachedAudio(
        val resolved: ResolvedAudio,
        val cachedAtMs: Long,
        val expiresAtMs: Long
    )

    private const val STREAM_CACHE_MAX_SIZE = 48
    private const val STREAM_CACHE_TTL_MS = 20 * 60 * 1000L
    private const val STREAM_EXPIRE_SAFETY_MARGIN_MS = 5 * 60 * 1000L
    private val streamCache = java.util.concurrent.ConcurrentHashMap<String, CachedAudio>()

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(ipv4FirstDns)
            .dispatcher(Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 12
            })
            // Evict idle sockets after 25s (before home WiFi NAT / MIUI power-save silently
            // blackholes idle HTTP/2 connections during a 3-minute song).
            .connectionPool(ConnectionPool(5, 25, TimeUnit.SECONDS))
            .pingInterval(20, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val ktorHttpClient: HttpClient by lazy {
        HttpClient(OkHttp) {
            engine {
                preconfigured = okHttpClient
            }
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        explicitNulls = false
                    }
                )
            }
            install(ContentEncoding) {
                gzip(0.9f)
                deflate(0.8f)
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 18_000
                connectTimeoutMillis = 8_000
                socketTimeoutMillis = 12_000
            }
            expectSuccess = false
        }
    }

    private val innerTube: InnerTube by lazy {
        val loc = Locale.getDefault()
        InnerTube(httpClient = ktorHttpClient).apply {
            locale = YouTubeLocale(
                gl = loc.country.ifBlank { "US" },
                hl = loc.language.ifBlank { "en" }
            )
        }
    }

    private val innerTubeExtractor: InnerTubeExtractor by lazy {
        val configStore = RemotePlayerConfigStore(
            httpClient = innerTube.httpClient,
            repository = PlayerConfigRepository.disabled()
        )
        val cipherService = YouTubeCipherService(innerTube.httpClient, configStore)
        val configParser = YtConfigParserImpl(
            httpClient = innerTube.httpClient,
            innerTube = innerTube,
            remotePlayerConfigStore = configStore,
            cipherService = cipherService
        )
        InnerTubeExtractor(
            configParser = configParser,
            cipherService = cipherService,
            innerTube = innerTube
        )
    }

    data class TrackResult(
        val id: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val artworkUrl: String
    )

    data class AlbumResult(
        val browseId: String,
        val title: String,
        val artist: String,
        val year: String,
        val artworkUrl: String
    )

    data class MoodChipResult(
        val title: String,
        val params: String
    )

    data class ResolvedAudio(
        val streamUrl: String,
        val fallbackUrl: String?,
        val userAgent: String,
        val durationMs: Long,
        val artworkUrl: String,
        val title: String = "",
        val artist: String = ""
    )

    fun warmUp() {
        warmupExecutor.execute {
            try {
                runBlocking {
                    withTimeoutOrNull(10_000L) {
                        innerTubeExtractor.prewarm()
                    }
                }
            } catch (_: Exception) {
                // Best-effort background warmup
            }
        }
    }

    private fun extractVideoId(urlOrId: String): String? {
        val trimmed = urlOrId.trim()
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(trimmed)) return trimmed
        val vParam = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(trimmed)?.groupValues?.getOrNull(1)
        if (!vParam.isNullOrBlank()) return vParam
        val shortMatch = Regex("(?:youtu\\.be|youtube\\.com/(?:shorts|live|embed))/([A-Za-z0-9_-]{11})").find(trimmed)?.groupValues?.getOrNull(1)
        return shortMatch?.takeIf { it.isNotBlank() }
    }

    private fun upgradeThumbnailUrl(url: String): String {
        return if (url.contains("googleusercontent.com") && url.contains("=w")) {
            url.replace(Regex("=w\\d+-h\\d+[^&\\s]*"), "=w544-h544-l90-rj")
        } else {
            url
        }
    }

    private fun parseDurationMs(text: String): Long {
        val trimmed = text.trim()
        if (!Regex("^\\d{1,2}(:\\d{2}){1,2}$").matches(trimmed)) return 0L
        val parts = trimmed.split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> 0L
        }
    }

    private fun extractRunsText(obj: JSONObject?): String {
        val runs = obj?.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            val text = runs.optJSONObject(i)?.optString("text").orEmpty()
            sb.append(text)
        }
        return sb.toString().trim()
    }

    private fun pickBestThumbFromArray(thumbs: JSONArray?, videoId: String): String {
        var bestUrl = ""
        var bestArea = -1
        if (thumbs != null) {
            for (i in 0 until thumbs.length()) {
                val t = thumbs.optJSONObject(i) ?: continue
                val u = t.optString("url").trim()
                if (u.isBlank()) continue
                val area = t.optInt("width", 0) * t.optInt("height", 0)
                if (area >= bestArea) {
                    bestArea = area
                    bestUrl = u
                }
            }
        }
        return if (bestUrl.isNotBlank()) {
            upgradeThumbnailUrl(bestUrl)
        } else {
            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        }
    }

    private fun collectObjectsByKey(node: Any?, key: String, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                val matched = node.optJSONObject(key)
                if (matched != null) {
                    out.add(matched)
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == key) continue
                    collectObjectsByKey(node.opt(k), key, out)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectObjectsByKey(node.opt(i), key, out)
                }
            }
        }
    }

    private fun parseSubtitleMetadata(
        subtitle: String,
        defaultAlbum: String
    ): Triple<String, String, Long> {
        var durationMs = 0L
        val cleanParts = mutableListOf<String>()
        for (raw in subtitle.split("•")) {
            val part = raw.trim()
            if (part.isEmpty()) continue
            val dur = parseDurationMs(part)
            if (dur > 0L) {
                durationMs = dur
                continue
            }
            val lower = part.lowercase(Locale.ROOT)
            if (lower == "song" || lower == "video" || lower == "episode" || lower == "podcast") continue
            if (lower.endsWith("views") || lower.endsWith("plays") || lower.endsWith("watching")) continue
            if (Regex("^\\d{4}$").matches(part)) continue
            cleanParts.add(part)
        }
        val artist = cleanParts.firstOrNull().orEmpty().ifBlank { "Unknown Artist" }
        val album = cleanParts.getOrNull(1).orEmpty().ifBlank { defaultAlbum }
        return Triple(artist, album, durationMs)
    }

    /**
     * Searches YouTube Music songs AND YouTube videos/podcasts in parallel via Metrolist's
     * InnerTubeX WEB_REMIX API, deduplicated by video ID.
     */
    fun searchSongs(query: String, limit: Int = 26): List<TrackResult> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val result = runBlocking {
            withTimeoutOrNull(11_000L) {
                coroutineScope {
                    val songsDeferred = async(Dispatchers.IO) {
                        searchWebRemix(trimmed, FILTER_SONGS, "YouTube Music", isMusicUrl = true, limit = 16)
                    }
                    val videosDeferred = async(Dispatchers.IO) {
                        searchWebRemix(trimmed, FILTER_VIDEOS, "YouTube", isMusicUrl = false, limit = 10)
                    }
                    val songs = songsDeferred.await()
                    val videos = videosDeferred.await()

                    val merged = ArrayList<TrackResult>(limit)
                    val seenIds = HashSet<String>()
                    for (item in songs + videos) {
                        val key = extractVideoId(item.id) ?: item.id
                        if (seenIds.add(key)) {
                            merged.add(item)
                            if (merged.size >= limit) break
                        }
                    }
                    merged
                }
            }
        }
        if (result == null) {
            okHttpClient.connectionPool.evictAll()
            return emptyList()
        }
        return result
    }

    private suspend fun searchWebRemix(
        query: String,
        params: String,
        defaultAlbum: String,
        isMusicUrl: Boolean,
        limit: Int
    ): List<TrackResult> {
        return try {
            val response = innerTube.search(
                client = YouTubeClient.WEB_REMIX,
                query = query,
                params = params,
                setLogin = false
            )
            if (!response.status.isSuccess()) return emptyList()
            val body = response.bodyAsText()
            if (body.isBlank()) return emptyList()

            val root = JSONObject(body)
            val renderers = mutableListOf<JSONObject>()
            collectObjectsByKey(root, "musicResponsiveListItemRenderer", renderers)

            val results = mutableListOf<TrackResult>()
            for (item in renderers) {
                val videoId = item.optJSONObject("playlistItemData")?.optString("videoId")?.trim().orEmpty()
                if (videoId.length != 11) continue

                val flexCols = item.optJSONArray("flexColumns") ?: continue
                val title = extractRunsText(
                    flexCols.optJSONObject(0)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                )
                if (title.isBlank()) continue

                val subtitle = extractRunsText(
                    flexCols.optJSONObject(1)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                )
                val (artist, album, durationMs) = parseSubtitleMetadata(subtitle, defaultAlbum)

                val thumbs = item.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                val artworkUrl = pickBestThumbFromArray(thumbs, videoId)

                val trackUrl = if (isMusicUrl) {
                    "https://music.youtube.com/watch?v=$videoId"
                } else {
                    "https://www.youtube.com/watch?v=$videoId"
                }

                results.add(
                    TrackResult(
                        id = trackUrl,
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationMs,
                        artworkUrl = artworkUrl
                    )
                )
                if (results.size >= limit) break
            }
            results
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Personalized Home Mix, YouTube-Music style: several pools with different jobs, blended on a
     * weighted schedule so the feed feels familiar AND surprising (not a one-note "more of the
     * same" radio).
     *  - NOW      : radio of your latest play (what you are into this minute).
     *  - TASTE    : radios of older plays (wider taste, avoids a one-song feed).
     *  - ADJACENT : radios started from your favourite artists' songs (new artists, same vibe).
     *  - MOOD     : time-of-day flavoured search, biased to your artists.
     *  - HOME     : live `FEmusic_home` picks (YouTube's own trending/new for your locale),
     *               always included, not only for brand-new users.
     * Every pool has a soft timeout, so one slow request never wipes the whole mix.
     */
    fun getHomeMix(
        seedIds: List<String>,
        seedQueries: List<String>,
        refreshNonce: Int = 0,
        limit: Int = 30
    ): List<TrackResult> {
        val rng = java.util.Random(
            if (refreshNonce != 0) refreshNonce.toLong() * 31L + 7L else System.currentTimeMillis()
        )
        // seedIds arrive most-recent-first.
        val validSeeds = seedIds.mapNotNull { extractVideoId(it) }.distinct()
        val latestSeed = validSeeds.firstOrNull()
        val olderSeeds = validSeeds.drop(1).shuffled(rng).take(2)
        val queries = seedQueries.map { it.trim() }.filter { it.length >= 2 }.distinct().shuffled(rng)
        val adjacentQueries = queries.take(2)
        val moodWord = when (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) {
            in 5..10 -> "morning feel good"
            in 11..16 -> "upbeat"
            in 17..21 -> "evening vibes"
            else -> "late night chill"
        }
        val moodQuery = (queries.getOrNull(2) ?: queries.firstOrNull())
            ?.let { "$it $moodWord" } ?: "$moodWord songs"

        val result = runBlocking {
            withTimeoutOrNull(11_000L) {
                coroutineScope {
                    suspend fun soft(block: suspend () -> List<TrackResult>): List<TrackResult> =
                        withTimeoutOrNull(9_500L) {
                            try { block() } catch (_: Exception) { emptyList<TrackResult>() }
                        } ?: emptyList()

                    val nowD = latestSeed?.let { seed ->
                        async(Dispatchers.IO) { soft { fetchRadioByVideoId(seed, 14) } }
                    }
                    val tasteD = olderSeeds.map { seed ->
                        async(Dispatchers.IO) { soft { fetchRadioByVideoId(seed, 10) } }
                    }
                    val adjacentD = adjacentQueries.map { q ->
                        async(Dispatchers.IO) {
                            soft {
                                val found = searchWebRemix(q, FILTER_SONGS, "YouTube Music", isMusicUrl = true, limit = 8)
                                val seed = found.shuffled(rng).firstOrNull()?.let { extractVideoId(it.id) }
                                val radio = if (seed != null) fetchRadioByVideoId(seed, 12) else emptyList()
                                // Radio first (new artists, same vibe), the artist's own songs after.
                                radio + found
                            }
                        }
                    }
                    val moodD = async(Dispatchers.IO) {
                        soft { searchWebRemix(moodQuery, FILTER_SONGS, "YouTube Music", isMusicUrl = true, limit = 10) }
                    }
                    val homeD = async(Dispatchers.IO) { soft { fetchMusicHomeQuickPicks(limit = 20) } }

                    // NOW keeps radio order (most relevant first); the rest are shuffled for variety.
                    val pNow = (nowD?.await() ?: emptyList()).toMutableList()
                    val pTaste = tasteD.flatMap { it.await() }.shuffled(rng).toMutableList()
                    val pAdj = adjacentD.flatMap { it.await() }.shuffled(rng).toMutableList()
                    val pMood = moodD.await().shuffled(rng).toMutableList()
                    val pHome = homeD.await().shuffled(rng).toMutableList()

                    val seen = HashSet<String>(validSeeds.take(6))
                    val artistCount = HashMap<String, Int>()
                    val merged = ArrayList<TrackResult>(limit)

                    fun pick(pool: MutableList<TrackResult>, cap: Int): TrackResult? {
                        var i = 0
                        while (i < pool.size) {
                            val t = pool[i]
                            val key = extractVideoId(t.id) ?: t.id
                            // Drop seen tracks and long mixes / podcasts (> 12 min).
                            if (key in seen || t.durationMs > 12 * 60_000L) {
                                pool.removeAt(i)
                                continue
                            }
                            val artist = t.artist.trim().lowercase(Locale.ROOT)
                            val lastArtist = merged.lastOrNull()?.artist?.trim()?.lowercase(Locale.ROOT)
                            if ((artistCount[artist] ?: 0) >= cap || artist == lastArtist) {
                                i++
                                continue
                            }
                            pool.removeAt(i)
                            seen.add(key)
                            artistCount[artist] = (artistCount[artist] ?: 0) + 1
                            return t
                        }
                        return null
                    }

                    // N=now, H=home/trending, A=adjacent artists, T=older taste, M=mood.
                    // Opens with a sure-hit, then keeps alternating familiar and fresh.
                    val schedule = "NHATNMHATHNA"
                    var step = 0
                    while (merged.size < limit && step < limit * 6) {
                        val slot = schedule[step % schedule.length]
                        step++
                        val order = when (slot) {
                            'N' -> listOf(pNow, pAdj, pHome, pTaste, pMood)
                            'H' -> listOf(pHome, pMood, pAdj, pTaste, pNow)
                            'A' -> listOf(pAdj, pTaste, pHome, pMood, pNow)
                            'T' -> listOf(pTaste, pAdj, pNow, pHome, pMood)
                            else -> listOf(pMood, pHome, pAdj, pTaste, pNow)
                        }
                        var got: TrackResult? = null
                        for (pool in order) {
                            got = pick(pool, 2)
                            if (got != null) break
                        }
                        if (got == null) {
                            // Pools are thin: relax the per-artist cap rather than return fewer songs.
                            for (pool in order) {
                                got = pick(pool, 3)
                                if (got != null) break
                            }
                        }
                        if (got == null) break
                        merged.add(got)
                    }
                    merged
                }
            }
        }
        if (result == null) {
            okHttpClient.connectionPool.evictAll()
            return emptyList()
        }
        return result
    }

    private suspend fun fetchRadioByVideoId(seedVideoId: String, limit: Int): List<TrackResult> {
        return try {
            val response = innerTube.next(
                client = YouTubeClient.WEB_REMIX,
                videoId = seedVideoId,
                playlistId = "RDAMVM$seedVideoId"
            )
            if (!response.status.isSuccess()) return emptyList()
            val body = response.bodyAsText()
            if (body.isBlank()) return emptyList()

            val root = JSONObject(body)
            val renderers = mutableListOf<JSONObject>()
            collectObjectsByKey(root, "playlistPanelVideoRenderer", renderers)

            val results = mutableListOf<TrackResult>()
            val seenIds = HashSet<String>().apply { add(seedVideoId) }
            for (item in renderers) {
                val vid = item.optString("videoId").trim()
                if (vid.length != 11 || !seenIds.add(vid)) continue
                val title = extractRunsText(item.optJSONObject("title"))
                if (title.isBlank()) continue
                val byline = extractRunsText(
                    item.optJSONObject("longBylineText") ?: item.optJSONObject("shortBylineText")
                )
                val (artist, album, parsedDur) = parseSubtitleMetadata(byline, "YouTube Music")
                val lengthDur = parseDurationMs(extractRunsText(item.optJSONObject("lengthText")))
                val durationMs = if (lengthDur > 0L) lengthDur else parsedDur
                val thumbs = item.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                val artworkUrl = pickBestThumbFromArray(thumbs, vid)

                results.add(
                    TrackResult(
                        id = "https://music.youtube.com/watch?v=$vid",
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationMs,
                        artworkUrl = artworkUrl
                    )
                )
                if (results.size >= limit) break
            }
            results
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun fetchMusicHomeQuickPicks(limit: Int): List<TrackResult> {
        return try {
            val response = innerTube.browse(
                client = YouTubeClient.WEB_REMIX,
                browseId = "FEmusic_home",
                setLogin = false
            )
            if (!response.status.isSuccess()) return emptyList()
            val body = response.bodyAsText()
            if (body.isBlank()) return emptyList()

            val root = JSONObject(body)
            val renderers = mutableListOf<JSONObject>()
            collectObjectsByKey(root, "musicResponsiveListItemRenderer", renderers)

            val results = mutableListOf<TrackResult>()
            val seenIds = HashSet<String>()
            for (item in renderers) {
                val videoId = item.optJSONObject("playlistItemData")?.optString("videoId")?.trim().orEmpty()
                if (videoId.length != 11 || !seenIds.add(videoId)) continue
                val flexCols = item.optJSONArray("flexColumns") ?: continue
                val title = extractRunsText(
                    flexCols.optJSONObject(0)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                )
                if (title.isBlank()) continue
                val subtitle = extractRunsText(
                    flexCols.optJSONObject(1)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                )
                val (artist, album, durationMs) = parseSubtitleMetadata(subtitle, "YouTube Music")
                val thumbs = item.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                val artworkUrl = pickBestThumbFromArray(thumbs, videoId)
                results.add(
                    TrackResult(
                        id = "https://music.youtube.com/watch?v=$videoId",
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationMs,
                        artworkUrl = artworkUrl
                    )
                )
                if (results.size >= limit) break
            }
            results
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Fetches Metrolist-style New Release & Trending online albums from YouTube Music Explore,
     * falling back to Home if Explore returns fewer items.
     */
    fun getOnlineAlbums(limit: Int = 18): List<AlbumResult> {
        return runBlocking {
            withTimeoutOrNull(12_000L) {
                val results = mutableListOf<AlbumResult>()
                val seenIds = HashSet<String>()
                fun merge(items: List<AlbumResult>) {
                    for (item in items) {
                        if (results.size >= limit) break
                        if (seenIds.add(item.browseId)) results.add(item)
                    }
                }
                merge(fetchAlbumsFromBrowse("FEmusic_explore", limit))
                if (results.size < 10) {
                    merge(fetchAlbumsFromBrowse("FEmusic_home", limit))
                }
                results
            }
        } ?: emptyList()
    }

    private suspend fun fetchAlbumsFromBrowse(browseId: String, limit: Int): List<AlbumResult> {
        return try {
            val response = innerTube.browse(
                client = YouTubeClient.WEB_REMIX,
                browseId = browseId,
                setLogin = false
            )
            if (!response.status.isSuccess()) return emptyList()
            val body = response.bodyAsText()
            if (body.isBlank()) return emptyList()

            val root = JSONObject(body)
            val renderers = mutableListOf<JSONObject>()
            collectObjectsByKey(root, "musicTwoRowItemRenderer", renderers)

            val results = mutableListOf<AlbumResult>()
            val seenIds = HashSet<String>()
            val ignoredLabels = setOf("album", "single", "ep", "explicit", "song", "video", "playlist")

            for (item in renderers) {
                val browseEndpoint = item.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("browseEndpoint") ?: continue
                val albumBrowseId = browseEndpoint.optString("browseId").trim()
                val pageType = browseEndpoint
                    .optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType")
                    .orEmpty()
                val isAlbum = albumBrowseId.startsWith("MPREb_") ||
                    pageType.equals("MUSIC_PAGE_TYPE_ALBUM", ignoreCase = true)
                if (!isAlbum || albumBrowseId.isBlank() || !seenIds.add(albumBrowseId)) continue

                val title = extractRunsText(item.optJSONObject("title"))
                if (title.isBlank()) continue

                val subtitle = extractRunsText(item.optJSONObject("subtitle"))
                var year = ""
                val artistParts = mutableListOf<String>()
                for (raw in subtitle.split("•")) {
                    val part = raw.trim()
                    if (part.isEmpty()) continue
                    if (Regex("^\\d{4}$").matches(part)) {
                        if (year.isEmpty()) year = part
                        continue
                    }
                    if (part.lowercase(Locale.ROOT) in ignoredLabels) continue
                    artistParts.add(part)
                }
                val artist = artistParts.joinToString(", ").ifBlank { "Various Artists" }

                val thumbs = item.optJSONObject("thumbnailRenderer")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                val artworkUrl = pickBestThumbOnly(thumbs)

                results.add(
                    AlbumResult(
                        browseId = albumBrowseId,
                        title = title,
                        artist = artist,
                        year = year,
                        artworkUrl = artworkUrl
                    )
                )
                if (results.size >= limit) break
            }
            results
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun pickBestThumbOnly(thumbs: JSONArray?): String {
        var bestUrl = ""
        var bestArea = -1
        if (thumbs != null) {
            for (i in 0 until thumbs.length()) {
                val t = thumbs.optJSONObject(i) ?: continue
                val u = t.optString("url").trim()
                if (u.isBlank()) continue
                val area = t.optInt("width", 0) * t.optInt("height", 0)
                if (area >= bestArea) {
                    bestArea = area
                    bestUrl = u
                }
            }
        }
        return if (bestUrl.isNotBlank()) upgradeThumbnailUrl(bestUrl) else ""
    }

    /**
     * Fetches the full tracklist for a YouTube Music album (`MPREb_...`) via InnerTubeX `browse()`.
     */
    fun getAlbumTracks(browseId: String, limit: Int = 60): List<TrackResult> {
        val cleanId = browseId.trim()
        if (cleanId.isBlank()) return emptyList()
        return runBlocking {
            withTimeoutOrNull(12_000L) {
                try {
                    val response = innerTube.browse(
                        client = YouTubeClient.WEB_REMIX,
                        browseId = cleanId,
                        setLogin = false
                    )
                    if (!response.status.isSuccess()) return@withTimeoutOrNull emptyList()
                    val body = response.bodyAsText()
                    if (body.isBlank()) return@withTimeoutOrNull emptyList()

                    val root = JSONObject(body)

                    val headers = mutableListOf<JSONObject>()
                    collectObjectsByKey(root, "musicResponsiveHeaderRenderer", headers)
                    if (headers.isEmpty()) {
                        collectObjectsByKey(root, "musicDetailHeaderRenderer", headers)
                    }
                    val header = headers.firstOrNull()
                    val albumTitle = extractRunsText(header?.optJSONObject("title")).ifBlank { "Online Album" }
                    val albumArtist = extractRunsText(header?.optJSONObject("straplineTextOne"))
                        .ifBlank {
                            extractRunsText(header?.optJSONObject("subtitle"))
                                .split("•")
                                .map { it.trim() }
                                .firstOrNull { p ->
                                    p.isNotBlank() &&
                                        !Regex("^\\d{4}$").matches(p) &&
                                        p.lowercase(Locale.ROOT) !in setOf("album", "single", "ep", "explicit")
                                }
                                .orEmpty()
                        }
                        .ifBlank { "Unknown Artist" }
                    val headerThumbs = header?.optJSONObject("thumbnail")
                        ?.optJSONObject("musicThumbnailRenderer")
                        ?.optJSONObject("thumbnail")
                        ?.optJSONArray("thumbnails")
                    val albumArtUrl = pickBestThumbOnly(headerThumbs)

                    val renderers = mutableListOf<JSONObject>()
                    collectObjectsByKey(root, "musicResponsiveListItemRenderer", renderers)

                    val results = mutableListOf<TrackResult>()
                    val seenIds = HashSet<String>()
                    for (item in renderers) {
                        val flexCols = item.optJSONArray("flexColumns") ?: continue
                        val firstColRuns = flexCols.optJSONObject(0)
                            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")
                            ?.optJSONArray("runs")

                        val videoId = item.optJSONObject("playlistItemData")?.optString("videoId")?.trim()
                            ?.takeIf { it.length == 11 }
                            ?: firstColRuns?.optJSONObject(0)
                                ?.optJSONObject("navigationEndpoint")
                                ?.optJSONObject("watchEndpoint")
                                ?.optString("videoId")
                                ?.trim()
                                ?.takeIf { it.length == 11 }
                            ?: item.optJSONObject("overlay")
                                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                                ?.optJSONObject("content")
                                ?.optJSONObject("musicPlayButtonRenderer")
                                ?.optJSONObject("playNavigationEndpoint")
                                ?.optJSONObject("watchEndpoint")
                                ?.optString("videoId")
                                ?.trim()
                                ?.takeIf { it.length == 11 }
                            ?: continue

                        if (!seenIds.add(videoId)) continue

                        val title = extractRunsText(
                            flexCols.optJSONObject(0)
                                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                ?.optJSONObject("text")
                        )
                        if (title.isBlank()) continue

                        val subtitle = extractRunsText(
                            flexCols.optJSONObject(1)
                                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                ?.optJSONObject("text")
                        )
                        val (parsedArtist, _, subtitleDurationMs) = if (subtitle.isNotBlank()) {
                            parseSubtitleMetadata(subtitle, albumTitle)
                        } else {
                            Triple(albumArtist, albumTitle, 0L)
                        }
                        val artist = if (parsedArtist == "Unknown Artist" || parsedArtist.isBlank()) albumArtist else parsedArtist

                        val fixedCols = item.optJSONArray("fixedColumns")
                        val fixedDurationText = extractRunsText(
                            fixedCols?.optJSONObject(0)
                                ?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                                ?.optJSONObject("text")
                        )
                        val durationMs = parseDurationMs(fixedDurationText).takeIf { it > 0L } ?: subtitleDurationMs

                        val rowThumbs = item.optJSONObject("thumbnail")
                            ?.optJSONObject("musicThumbnailRenderer")
                            ?.optJSONObject("thumbnail")
                            ?.optJSONArray("thumbnails")
                        val artworkUrl = pickBestThumbOnly(rowThumbs).ifBlank {
                            albumArtUrl.ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
                        }

                        results.add(
                            TrackResult(
                                id = "https://music.youtube.com/watch?v=$videoId",
                                title = title,
                                artist = artist,
                                album = albumTitle,
                                durationMs = durationMs,
                                artworkUrl = artworkUrl
                            )
                        )
                        if (results.size >= limit) break
                    }
                    results
                } catch (_: Exception) {
                    emptyList()
                }
            }
        } ?: emptyList()
    }

    /**
     * Fetches YouTube Music's dynamic Home Mood/Activity chips (`Romance`, `Workout`, `Feel good`,
     * `Energize`, `Party`, `Focus`, etc.), excluding non-music `Podcasts`.
     */
    fun getHomeMoodChips(): List<MoodChipResult> {
        return runBlocking {
            withTimeoutOrNull(12_000L) {
                try {
                    val response = innerTube.browse(
                        client = YouTubeClient.WEB_REMIX,
                        browseId = "FEmusic_home",
                        setLogin = false
                    )
                    if (!response.status.isSuccess()) return@withTimeoutOrNull emptyList()
                    val body = response.bodyAsText()
                    if (body.isBlank()) return@withTimeoutOrNull emptyList()

                    val root = JSONObject(body)
                    val renderers = mutableListOf<JSONObject>()
                    collectObjectsByKey(root, "chipCloudChipRenderer", renderers)

                    val results = mutableListOf<MoodChipResult>()
                    val seen = HashSet<String>()
                    for (chip in renderers) {
                        val title = extractRunsText(chip.optJSONObject("text"))
                        if (title.isBlank() || title.equals("Podcasts", ignoreCase = true)) continue
                        val params = chip.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("browseEndpoint")
                            ?.optString("params")
                            ?.trim()
                            .orEmpty()
                        if (params.isBlank() || !seen.add(title.lowercase(Locale.ROOT))) continue
                        results.add(MoodChipResult(title = title, params = params))
                    }
                    results
                } catch (_: Exception) {
                    emptyList()
                }
            }
        } ?: emptyList()
    }

    /**
     * Fetches curated tracks for a selected YouTube Music Home Mood chip (`FEmusic_home` + `params`).
     * Some moods (e.g. Workout, Sad, Focus, Sleep) return curated playlists (`VLRDCLAK5uy_...`)
     * instead of direct track rows; when direct tracks are sparse, we automatically expand the
     * top mood playlists so every chip returns a full playable list.
     */
    fun getMoodTracks(params: String, limit: Int = 24): List<TrackResult> {
        val cleanParams = params.trim()
        if (cleanParams.isBlank()) return emptyList()
        return runBlocking {
            withTimeoutOrNull(14_000L) {
                try {
                    val response = innerTube.browse(
                        client = YouTubeClient.WEB_REMIX,
                        browseId = "FEmusic_home",
                        params = cleanParams,
                        setLogin = false
                    )
                    if (!response.status.isSuccess()) return@withTimeoutOrNull emptyList()
                    val body = response.bodyAsText()
                    if (body.isBlank()) return@withTimeoutOrNull emptyList()
                    val root = JSONObject(body)

                    val combined = mutableListOf<TrackResult>()
                    val seenIds = HashSet<String>()
                    fun merge(items: List<TrackResult>) {
                        for (t in items) {
                            if (combined.size >= limit) break
                            if (seenIds.add(t.id)) combined.add(t)
                        }
                    }

                    merge(parseResponsiveTracks(root, limit, "YouTube Music"))

                    if (combined.size < 14) {
                        val cards = mutableListOf<JSONObject>()
                        collectObjectsByKey(root, "musicTwoRowItemRenderer", cards)
                        val playlistBrowseIds = mutableListOf<String>()
                        val seenPl = HashSet<String>()
                        for (card in cards) {
                            val plId = card.optJSONObject("navigationEndpoint")
                                ?.optJSONObject("browseEndpoint")
                                ?.optString("browseId")
                                ?.trim()
                                .orEmpty()
                            if (plId.startsWith("VL") && seenPl.add(plId)) {
                                playlistBrowseIds.add(plId)
                                if (playlistBrowseIds.size >= 2) break
                            }
                        }
                        for (plId in playlistBrowseIds) {
                            if (combined.size >= limit) break
                            try {
                                val plResp = innerTube.browse(
                                    client = YouTubeClient.WEB_REMIX,
                                    browseId = plId,
                                    setLogin = false
                                )
                                if (!plResp.status.isSuccess()) continue
                                val plBody = plResp.bodyAsText()
                                if (plBody.isBlank()) continue
                                merge(parseResponsiveTracks(JSONObject(plBody), limit, "YouTube Music"))
                            } catch (_: Exception) {}
                        }
                    }
                    combined
                } catch (_: Exception) {
                    emptyList()
                }
            }
        } ?: emptyList()
    }

    /**
     * Fetches regional Trending songs from YouTube Music Charts (`FEmusic_charts`), falling back
     * to Explore (`FEmusic_explore`) if Charts returns fewer items.
     */
    fun getTrendingTracks(limit: Int = 20): List<TrackResult> {
        return runBlocking {
            withTimeoutOrNull(12_000L) {
                val results = mutableListOf<TrackResult>()
                val seenIds = HashSet<String>()
                suspend fun pull(browseId: String) {
                    try {
                        val response = innerTube.browse(
                            client = YouTubeClient.WEB_REMIX,
                            browseId = browseId,
                            setLogin = false
                        )
                        if (!response.status.isSuccess()) return
                        val body = response.bodyAsText()
                        if (body.isBlank()) return
                        for (t in parseResponsiveTracks(JSONObject(body), limit, "Trending")) {
                            if (results.size >= limit) break
                            if (seenIds.add(t.id)) results.add(t)
                        }
                    } catch (_: Exception) {}
                }
                pull("FEmusic_charts")
                if (results.size < 8) {
                    pull("FEmusic_explore")
                }
                results
            }
        } ?: emptyList()
    }

    private fun parseResponsiveTracks(
        root: JSONObject,
        limit: Int,
        defaultAlbum: String
    ): List<TrackResult> {
        val renderers = mutableListOf<JSONObject>()
        collectObjectsByKey(root, "musicResponsiveListItemRenderer", renderers)

        val results = mutableListOf<TrackResult>()
        val seenIds = HashSet<String>()
        for (item in renderers) {
            val flexCols = item.optJSONArray("flexColumns") ?: continue
            val firstColRuns = flexCols.optJSONObject(0)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs")

            val videoId = item.optJSONObject("playlistItemData")?.optString("videoId")?.trim()
                ?.takeIf { it.length == 11 }
                ?: firstColRuns?.optJSONObject(0)
                    ?.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optString("videoId")
                    ?.trim()
                    ?.takeIf { it.length == 11 }
                ?: item.optJSONObject("overlay")
                    ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("musicPlayButtonRenderer")
                    ?.optJSONObject("playNavigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optString("videoId")
                    ?.trim()
                    ?.takeIf { it.length == 11 }
                ?: continue

            if (!seenIds.add(videoId)) continue

            val title = extractRunsText(
                flexCols.optJSONObject(0)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")
            )
            if (title.isBlank()) continue

            val subtitle = extractRunsText(
                flexCols.optJSONObject(1)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")
            )
            val (artist, album, durationMs) = parseSubtitleMetadata(subtitle, defaultAlbum)
            val thumbs = item.optJSONObject("thumbnail")
                ?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
            val artworkUrl = pickBestThumbFromArray(thumbs, videoId)
            results.add(
                TrackResult(
                    id = "https://music.youtube.com/watch?v=$videoId",
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    artworkUrl = artworkUrl
                )
            )
            if (results.size >= limit) break
        }
        return results
    }

    /**
     * Fetches Metrolist-style Up Next / Radio related tracks via InnerTubeX `next()` (`RDAMVM<id>`).
     */
    fun getRelatedTracks(trackUrlOrId: String, limit: Int = 20): List<TrackResult> {
        val seedVideoId = extractVideoId(trackUrlOrId) ?: return emptyList()
        return runBlocking {
            withTimeoutOrNull(10_000L) {
                fetchRadioByVideoId(seedVideoId, limit)
            }
        } ?: emptyList()
    }

    private fun computeStreamExpiryMs(streamUrl: String, nowMs: Long): Long {
        val defaultExpiry = nowMs + STREAM_CACHE_TTL_MS
        val expireSec = Regex("[?&]expire=(\\d+)").find(streamUrl)?.groupValues?.getOrNull(1)?.toLongOrNull()
            ?: return defaultExpiry
        val urlExpiryMs = expireSec * 1000L - STREAM_EXPIRE_SAFETY_MARGIN_MS
        return minOf(defaultExpiry, urlExpiryMs).coerceAtLeast(nowMs + 60_000L)
    }

    /**
     * Resolves an audio stream using Metrolist's InnerTubeX engine (multi-client fallback catalog,
     * QuackJS signature/n-parameter deciphering, live stream validation, and IOS_PRODUCER support
     * for Made-for-Kids and restricted tracks).
     */
    fun resolveAudioStream(trackUrlOrId: String, forceRefresh: Boolean = false): ResolvedAudio? {
        val videoId = extractVideoId(trackUrlOrId) ?: return null
        val nowMs = System.currentTimeMillis()
        if (forceRefresh) {
            streamCache.remove(videoId)
            okHttpClient.connectionPool.evictAll()
        } else {
            streamCache[videoId]?.let { cached ->
                if (nowMs < cached.expiresAtMs) {
                    return cached.resolved
                } else {
                    streamCache.remove(videoId)
                }
            }
        }

        val hints = ContentHints(wantVideo = false).withStreamCapabilities(
            allowHls = true,
            allowSabr = false,
            allowBoundedRange = false,
            allowProgressive = true,
            allowWebmVideo = true
        )

        var stream = runBlocking {
            withTimeoutOrNull(18_000L) {
                innerTubeExtractor.extract(
                    videoId = videoId,
                    hints = hints,
                    audioQuality = AudioQuality.HIGH
                )
            }
        }
        if (stream == null) {
            // Evict any stale/blackholed HTTP/2 sockets from the pool and retry once on a fresh TCP socket.
            okHttpClient.connectionPool.evictAll()
            stream = runBlocking {
                withTimeoutOrNull(14_000L) {
                    innerTubeExtractor.extract(
                        videoId = videoId,
                        hints = hints,
                        audioQuality = AudioQuality.HIGH
                    )
                }
            }
        }
        if (stream == null) {
            okHttpClient.connectionPool.evictAll()
            return null
        }

        val primaryUrl = stream.audioUrl.trim()
        if (primaryUrl.isBlank()) return null

        val userAgent = stream.headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value?.takeIf { it.isNotBlank() }
            ?: DEFAULT_USER_AGENT

        val meta = stream.mediaMetadata
        val durationMs = (meta?.durationSeconds ?: 0L).coerceAtLeast(0L) * 1000L

        val bestThumb = meta?.thumbnails
            ?.filter { it.url.isNotBlank() }
            ?.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }
            ?.url
            ?.let { upgradeThumbnailUrl(it) }
            ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        val resolved = ResolvedAudio(
            streamUrl = primaryUrl,
            fallbackUrl = null,
            userAgent = userAgent,
            durationMs = durationMs,
            artworkUrl = bestThumb,
            title = meta?.title?.trim().orEmpty(),
            artist = meta?.author?.trim().orEmpty()
        )
        if (streamCache.size >= STREAM_CACHE_MAX_SIZE) {
            val oldestKey = streamCache.entries.minByOrNull { it.value.cachedAtMs }?.key
            if (oldestKey != null) streamCache.remove(oldestKey)
        }
        val cacheNow = System.currentTimeMillis()
        streamCache[videoId] = CachedAudio(
            resolved = resolved,
            cachedAtMs = cacheNow,
            expiresAtMs = computeStreamExpiryMs(primaryUrl, cacheNow)
        )
        return resolved
    }
}
