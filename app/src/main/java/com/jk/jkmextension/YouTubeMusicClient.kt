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

object YouTubeMusicClient {

    @Volatile
    private var initialized = false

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

    /**
     * Picks a fast, crisp thumbnail (~300–600 px) instead of multi-megabyte 1200+ px images
     * so album art renders quickly in Search, Mini Player, Now Playing, and QS notifications.
     */
    private fun pickOptimalThumbnail(images: List<Image>?): String {
        if (images.isNullOrEmpty()) return ""
        val valid = images.filter { !it.url.isNullOrBlank() }
        if (valid.isEmpty()) return ""

        val medium = valid
            .filter { it.width in 240..640 }
            .sortedByDescending { it.width }
            .firstOrNull()
        if (medium != null) return normalizeArtUrl(medium.url)

        val smallestLarge = valid
            .filter { it.width > 640 }
            .sortedBy { it.width }
            .firstOrNull()
        if (smallestLarge != null) return normalizeArtUrl(smallestLarge.url)

        return normalizeArtUrl(
            valid.sortedByDescending { it.width * it.height }.first().url
        )
    }

    private fun normalizeArtUrl(url: String): String {
        // Resize oversized Googleusercontent thumbnails down to crisp 544x544 for fast loading.
        return if (url.contains("googleusercontent.com") && url.contains("=w")) {
            url.replace(Regex("=w\\d+-h\\d+[^&\\s]*"), "=w544-h544-l90-rj")
        } else {
            url
        }
    }

    fun searchSongs(query: String, limit: Int = 20): List<TrackResult> {
        ensureInit()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val ytService = ServiceList.YouTube
        val musicItems = runSearch(ytService, trimmed, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), limit)
        if (musicItems.isNotEmpty()) return musicItems

        return runSearch(ytService, trimmed, emptyList(), limit)
    }

    private fun runSearch(
        service: org.schabi.newpipe.extractor.StreamingService,
        query: String,
        contentFilters: List<String>,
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
                        album = "Online",
                        durationMs = durationMs,
                        artworkUrl = pickOptimalThumbnail(item.thumbnails)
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

        // Retry once on transient extraction/network failures so first-play clicks succeed reliably.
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

                // Pick a different-format fallback stream (e.g., WebM/Opus if primary is M4A)
                // so the host player can recover automatically if one CDN stream returns 403.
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
                    artworkUrl = pickOptimalThumbnail(info.thumbnails)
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
