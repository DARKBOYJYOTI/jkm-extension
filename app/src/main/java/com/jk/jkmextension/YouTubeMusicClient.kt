package com.jk.jkmextension

import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object YouTubeMusicClient {

    @Volatile
    private var initialized = false

    private val searchPool = Executors.newFixedThreadPool(2)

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

    private fun extractVideoId(url: String): String? {
        val vParam = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(url)?.groupValues?.getOrNull(1)
        if (!vParam.isNullOrBlank()) return vParam
        val shortMatch = Regex("youtu\\.be/([A-Za-z0-9_-]{11})").find(url)?.groupValues?.getOrNull(1)
        return shortMatch?.takeIf { it.isNotBlank() }
    }

    private fun resolutionRank(level: Image.ResolutionLevel?): Int = when (level) {
        Image.ResolutionLevel.HIGH -> 3
        Image.ResolutionLevel.MEDIUM -> 2
        Image.ResolutionLevel.LOW -> 1
        else -> 0
    }

    /**
     * Picks the most reliable high-quality thumbnail (handling NewPipeExtractor's WIDTH_UNKNOWN = -1)
     * and falls back to YouTube's guaranteed hqdefault thumbnail if the extractor returned none.
     */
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
        // 544x544 is YouTube Music's guaranteed crisp cover size (never 404s like w1080 on older tracks).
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
    fun searchSongs(query: String, limit: Int = 24): List<TrackResult> {
        ensureInit()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val ytService = ServiceList.YouTube
        val musicFuture = searchPool.submit(Callable {
            runSearch(ytService, trimmed, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "YouTube Music", 12)
        })
        val videoFuture = searchPool.submit(Callable {
            runSearch(ytService, trimmed, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "YouTube", 12)
        })

        val musicItems = try { musicFuture.get(15, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() }
        val videoItems = try { videoFuture.get(15, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() }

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

    fun resolveAudioStream(trackUrlOrId: String): ResolvedAudio? {
        ensureInit()
        val url = if (trackUrlOrId.startsWith("http://") || trackUrlOrId.startsWith("https://")) {
            trackUrlOrId
        } else {
            "https://music.youtube.com/watch?v=$trackUrlOrId"
        }

        var lastException: Exception? = null
        for (attempt in 0..1) {
            try {
                val info = StreamInfo.getInfo(ServiceList.YouTube, url)
                val progressiveAudio = info.audioStreams
                    .filter { !it.content.isNullOrBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }

                val ranked = progressiveAudio.sortedWith(
                    compareByDescending<AudioStream> {
                        it.format?.suffix.equals("m4a", ignoreCase = true)
                    }.thenByDescending { it.averageBitrate }
                )

                val primary = ranked.firstOrNull()
                    ?: info.audioStreams.firstOrNull { !it.content.isNullOrBlank() }
                    ?: return null

                val primaryUrl = primary.content?.trim().orEmpty()
                if (primaryUrl.isBlank()) return null

                val fallbackUrl = ranked
                    .firstOrNull { it.content != primaryUrl && it.format?.suffix != primary.format?.suffix }
                    ?.content?.trim()?.takeIf { it.isNotBlank() }
                    ?: ranked.firstOrNull { it.content != primaryUrl }?.content?.trim()?.takeIf { it.isNotBlank() }

                val durationMs = if (info.duration > 0L) info.duration * 1000L else 0L
                return ResolvedAudio(
                    streamUrl = primaryUrl,
                    fallbackUrl = fallbackUrl,
                    userAgent = OkHttpDownloader.USER_AGENT,
                    durationMs = durationMs,
                    artworkUrl = pickOptimalThumbnail(info.thumbnails, url)
                )
            } catch (e: Exception) {
                lastException = e
                if (attempt == 0) {
                    try { Thread.sleep(250L) } catch (_: InterruptedException) {}
                }
            }
        }
        if (lastException != null) throw lastException
        return null
    }
}
