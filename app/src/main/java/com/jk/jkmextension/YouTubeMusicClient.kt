package com.jk.jkmextension

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.models.YouTubeLocale
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object YouTubeMusicClient {

    @Volatile
    private var initialized = false

    private val searchPool = Executors.newCachedThreadPool()

    private val ktorHttpClient: HttpClient by lazy {
        HttpClient(OkHttp) {
            engine {
                preconfigured = OkHttpDownloader.instance.httpClient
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
                requestTimeoutMillis = 20_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 15_000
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

    data class ResolvedAudio(
        val streamUrl: String,
        val fallbackUrl: String?,
        val userAgent: String,
        val durationMs: Long,
        val artworkUrl: String
    )

    fun warmUp() {
        ensureInit()
        searchPool.execute {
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

    private fun ensureInit() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                NewPipe.init(OkHttpDownloader.instance, Localization.DEFAULT)
                initialized = true
            }
        }
    }

    private fun extractVideoId(urlOrId: String): String? {
        val trimmed = urlOrId.trim()
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(trimmed)) return trimmed
        val vParam = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(trimmed)?.groupValues?.getOrNull(1)
        if (!vParam.isNullOrBlank()) return vParam
        val shortMatch = Regex("youtu\\.be/([A-Za-z0-9_-]{11})").find(trimmed)?.groupValues?.getOrNull(1)
        return shortMatch?.takeIf { it.isNotBlank() }
    }

    private fun resolutionRank(level: Image.ResolutionLevel?): Int = when (level) {
        Image.ResolutionLevel.HIGH -> 3
        Image.ResolutionLevel.MEDIUM -> 2
        Image.ResolutionLevel.LOW -> 1
        else -> 0
    }

    private fun pickOptimalThumbnail(images: List<Image>?, trackUrl: String): String {
        val valid = images?.filter { !it.url.isNullOrBlank() }.orEmpty()
        if (valid.isNotEmpty()) {
            val best = valid.sortedWith(
                compareByDescending<Image> {
                    if (it.width > 0 && it.height > 0) it.width * it.height else 0
                }.thenByDescending { resolutionRank(it.estimatedResolutionLevel) }
            ).first()
            return upgradeThumbnailUrl(best.url)
        }
        val vid = extractVideoId(trackUrl)
        return if (!vid.isNullOrBlank()) "https://i.ytimg.com/vi/$vid/hqdefault.jpg" else ""
    }

    private fun upgradeThumbnailUrl(url: String): String {
        return if (url.contains("googleusercontent.com") && url.contains("=w")) {
            url.replace(Regex("=w\\d+-h\\d+[^&\\s]*"), "=w544-h544-l90-rj")
        } else {
            url
        }
    }

    /**
     * Searches both YouTube Music songs AND general YouTube videos/podcasts in parallel,
     * returning official songs first followed by unique videos/podcasts/mixes.
     */
    fun searchSongs(query: String, limit: Int = 16): List<TrackResult> {
        ensureInit()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val ytService = ServiceList.YouTube
        val musicFuture = searchPool.submit(Callable {
            runSearch(ytService, trimmed, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "YouTube Music", 8)
        })
        val videoFuture = searchPool.submit(Callable {
            runSearch(ytService, trimmed, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "YouTube", 8)
        })

        val musicItems = try { musicFuture.get(10, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() }
        val videoItems = try { videoFuture.get(10, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() }

        val merged = ArrayList<TrackResult>(limit)
        val seenKeys = HashSet<String>()

        for (item in musicItems + videoItems) {
            val dedupKey = extractVideoId(item.id) ?: item.id
            if (seenKeys.add(dedupKey)) {
                merged.add(item)
                if (merged.size >= limit) break
            }
        }
        return merged
    }

    private fun runSearch(
        service: org.schabi.newpipe.extractor.StreamingService,
        query: String,
        contentFilters: List<String>,
        albumLabel: String,
        limit: Int
    ): List<TrackResult> {
        return try {
            val extractor = service.getSearchExtractor(query, contentFilters, "")
            extractor.fetchPage()
            val page = extractor.initialPage
            val results = mutableListOf<TrackResult>()
            for (item in page.items) {
                if (item !is StreamInfoItem) continue
                val url = item.url?.trim().orEmpty()
                val title = item.name?.trim().orEmpty()
                if (url.isBlank() || title.isBlank()) continue
                val durationMs = if (item.duration > 0L) item.duration * 1000L else 0L
                val artist = item.uploaderName?.trim().orEmpty().ifBlank { "Unknown Artist" }
                results.add(
                    TrackResult(
                        id = url,
                        title = title,
                        artist = artist,
                        album = albumLabel,
                        durationMs = durationMs,
                        artworkUrl = pickOptimalThumbnail(item.thumbnails, url)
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
     * Resolves an audio stream using Metrolist's InnerTubeX engine (multi-client fallback catalog,
     * QuackJS signature/n-parameter deciphering, live stream validation, and IOS_PRODUCER support
     * for Made-for-Kids and restricted tracks).
     */
    fun resolveAudioStream(trackUrlOrId: String): ResolvedAudio? {
        val videoId = extractVideoId(trackUrlOrId) ?: return null
        val hints = ContentHints(wantVideo = false).withStreamCapabilities(
            allowHls = true,
            allowSabr = false,
            allowBoundedRange = false,
            allowProgressive = true
        )

        val stream = runBlocking {
            withTimeoutOrNull(13_000L) {
                innerTubeExtractor.extract(
                    videoId = videoId,
                    hints = hints,
                    audioQuality = AudioQuality.HIGH
                )
            }
        } ?: return null

        val primaryUrl = stream.audioUrl.trim()
        if (primaryUrl.isBlank()) return null

        val userAgent = stream.headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value?.takeIf { it.isNotBlank() }
            ?: OkHttpDownloader.USER_AGENT

        val meta = stream.mediaMetadata
        val durationMs = (meta?.durationSeconds ?: 0L).coerceAtLeast(0L) * 1000L

        val bestThumb = meta?.thumbnails
            ?.filter { it.url.isNotBlank() }
            ?.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }
            ?.url
            ?.let { upgradeThumbnailUrl(it) }
            ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return ResolvedAudio(
            streamUrl = primaryUrl,
            fallbackUrl = null,
            userAgent = userAgent,
            durationMs = durationMs,
            artworkUrl = bestThumb
        )
    }
}
