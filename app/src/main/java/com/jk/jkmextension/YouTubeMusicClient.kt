package com.jk.jkmextension

import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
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
        val durationMs: Long,
        val artworkUrl: String
    )

    private fun ensureInit() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                NewPipe.init(OkHttpDownloader.instance, Localization.DEFAULT)
                initialized = true
            }
        }
    }

    private fun pickBestThumbnail(images: List<Image>?): String {
        if (images.isNullOrEmpty()) return ""
        return images
            .sortedByDescending { it.width * it.height }
            .firstOrNull { !it.url.isNullOrBlank() }
            ?.url
            .orEmpty()
    }

    fun searchSongs(query: String, limit: Int = 20): List<TrackResult> {
        ensureInit()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val ytService = ServiceList.YouTube
        val musicItems = runSearch(ytService, trimmed, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), limit)
        if (musicItems.isNotEmpty()) return musicItems

        // Fallback to general search if music_songs filter returned nothing.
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
                        artworkUrl = pickBestThumbnail(item.thumbnails)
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

        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        val progressiveAudio = info.audioStreams
            .filter { !it.content.isNullOrBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }

        // Prefer highest-bitrate M4A/MP4A or WebM/Opus progressive HTTP audio stream.
        val chosen = progressiveAudio
            .sortedWith(
                compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                    it.format?.suffix.equals("m4a", ignoreCase = true)
                }.thenByDescending { it.averageBitrate }
            )
            .firstOrNull()
            ?: info.audioStreams.firstOrNull { !it.content.isNullOrBlank() }
            ?: return null

        val streamUrl = chosen.content?.trim().orEmpty()
        if (streamUrl.isBlank()) return null

        val durationMs = if (info.duration > 0L) info.duration * 1000L else 0L
        return ResolvedAudio(
            streamUrl = streamUrl,
            durationMs = durationMs,
            artworkUrl = pickBestThumbnail(info.thumbnails)
        )
    }
}
