package com.jk.jkmextension

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object YouTubeMusicClient {

    @Volatile
    private var initialized = false

    private val searchPool = Executors.newCachedThreadPool()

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

                val primaryUrl = primary?.content?.trim().orEmpty()
                if (primaryUrl.isNotBlank()) {
                    val fallbackUrl = ranked
                        .firstOrNull { it.content != primaryUrl && it.format?.suffix != primary?.format?.suffix }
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
                }
                break
            } catch (e: Exception) {
                lastException = e
                val msg = e.message.orEmpty()
                val isUnplayable = e is ContentNotAvailableException ||
                    msg.contains("UNPLAYABLE", ignoreCase = true) ||
                    msg.contains("not available", ignoreCase = true)
                if (isUnplayable) {
                    // Don't waste ~1s retrying the same VISIONOS/ANDROID_VR client on Made-for-Kids
                    // or client-restricted tracks; jump straight to the IOS/ANDROID Innertube fallback.
                    break
                }
                if (attempt == 0) {
                    try { Thread.sleep(250L) } catch (_: InterruptedException) {}
                }
            }
        }

        // Fallback for Made-for-Kids / client-restricted tracks where NewPipeExtractor's default
        // VISIONOS/ANDROID_VR clients return UNPLAYABLE ("This video is not available").
        val videoId = extractVideoId(url)
        if (!videoId.isNullOrBlank()) {
            val fallbackResolved = resolveViaInnertubeFallback(videoId)
            if (fallbackResolved != null) return fallbackResolved
        }

        if (lastException != null) throw lastException
        return null
    }

    private data class InnertubeClientConfig(
        val clientName: String,
        val clientVersion: String,
        val userAgent: String,
        val allowMuxedProgressive: Boolean,
        val extraFields: Map<String, Any>
    )

    private data class InnertubeAudioFormat(
        val url: String,
        val isMp4: Boolean,
        val bitrate: Int,
        val approxDurationMs: Long
    )

    private val fallbackClients = listOf(
        InnertubeClientConfig(
            clientName = "IOS",
            clientVersion = "20.10.4",
            userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            allowMuxedProgressive = false,
            extraFields = mapOf(
                "deviceMake" to "Apple",
                "deviceModel" to "iPhone16,2",
                "osName" to "iPhone",
                "osVersion" to "18.3.2.22D82"
            )
        ),
        InnertubeClientConfig(
            clientName = "ANDROID",
            clientVersion = "20.10.38",
            userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
            allowMuxedProgressive = false,
            extraFields = mapOf(
                "osName" to "Android",
                "osVersion" to "14",
                "androidSdkVersion" to 34
            )
        ),
        // Metrolist-style tokenless fallback: IOS_PRODUCER requires no PO token and serves
        // progressive itag=18 even on Made-for-Kids videos where IOS/ANDROID adaptive audio 403s.
        InnertubeClientConfig(
            clientName = "IOS_PRODUCER",
            clientVersion = "0.101.2",
            userAgent = "com.google.ios.youtube.producer/0.101.2 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            allowMuxedProgressive = true,
            extraFields = mapOf(
                "deviceMake" to "Apple",
                "deviceModel" to "iPhone16,2",
                "osName" to "iPhone",
                "osVersion" to "18.3.2.22D82"
            )
        )
    )

    /**
     * Validates a candidate CDN URL with a plain GET (no Range header, matching LibVLC's
     * initial HTTP request) and immediately closes after headers. YouTube's CDN often allows
     * `Range: bytes=0-1` (206) on PO-token-gated IOS/ANDROID URLs while returning 403 to a
     * normal GET — so probing without Range catches those 403s accurately and rotates to
     * IOS_PRODUCER.
     */
    private fun probeStreamPlayable(url: String, userAgent: String): Boolean {
        return try {
            val probeReq = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", userAgent)
                .build()
            OkHttpDownloader.instance.httpClient.newCall(probeReq).execute().use { resp ->
                resp.code == 200 || resp.code == 206
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveViaInnertubeFallback(videoId: String): ResolvedAudio? {
        val locale = Locale.getDefault()
        val hl = locale.language.ifBlank { "en" }
        val gl = locale.country.ifBlank { "US" }
        val jsonMediaType = "application/json; charset=utf-8".toMediaType()

        for (cfg in fallbackClients) {
            try {
                val clientObj = JSONObject().apply {
                    put("clientName", cfg.clientName)
                    put("clientVersion", cfg.clientVersion)
                    put("hl", hl)
                    put("gl", gl)
                    for ((k, v) in cfg.extraFields) put(k, v)
                }
                val payload = JSONObject().apply {
                    put("videoId", videoId)
                    put("context", JSONObject().put("client", clientObj))
                }.toString()

                val request = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .post(payload.toRequestBody(jsonMediaType))
                    .header("User-Agent", cfg.userAgent)
                    .header("Accept-Language", "$hl-$gl,$hl;q=0.9")
                    .build()

                OkHttpDownloader.instance.httpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val bodyStr = resp.body?.string().orEmpty()
                    if (bodyStr.isBlank()) return@use

                    val root = JSONObject(bodyStr)
                    val status = root.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
                    if (!status.equals("OK", ignoreCase = true)) return@use

                    val streamingData = root.optJSONObject("streamingData") ?: return@use
                    val audioFormats = mutableListOf<InnertubeAudioFormat>()

                    val adaptive = streamingData.optJSONArray("adaptiveFormats")
                    if (adaptive != null) {
                        for (i in 0 until adaptive.length()) {
                            val fmt = adaptive.optJSONObject(i) ?: continue
                            val mime = fmt.optString("mimeType").orEmpty()
                            if (!mime.startsWith("audio/", ignoreCase = true)) continue
                            val streamUrl = fmt.optString("url").trim()
                            if (streamUrl.isBlank()) continue
                            audioFormats.add(
                                InnertubeAudioFormat(
                                    url = streamUrl,
                                    isMp4 = mime.contains("mp4", ignoreCase = true),
                                    bitrate = fmt.optInt("bitrate", fmt.optInt("averageBitrate", 0)),
                                    approxDurationMs = fmt.optString("approxDurationMs").toLongOrNull() ?: 0L
                                )
                            )
                        }
                    }

                    if (audioFormats.isEmpty() && cfg.allowMuxedProgressive) {
                        val muxed = streamingData.optJSONArray("formats")
                        if (muxed != null) {
                            for (i in 0 until muxed.length()) {
                                val fmt = muxed.optJSONObject(i) ?: continue
                                val streamUrl = fmt.optString("url").trim()
                                if (streamUrl.isBlank()) continue
                                val mime = fmt.optString("mimeType").orEmpty()
                                audioFormats.add(
                                    InnertubeAudioFormat(
                                        url = streamUrl,
                                        isMp4 = mime.contains("mp4", ignoreCase = true),
                                        bitrate = fmt.optInt("bitrate", fmt.optInt("averageBitrate", 0)),
                                        approxDurationMs = fmt.optString("approxDurationMs").toLongOrNull() ?: 0L
                                    )
                                )
                            }
                        }
                    }
                    if (audioFormats.isEmpty()) return@use

                    val ranked = audioFormats.sortedWith(
                        compareByDescending<InnertubeAudioFormat> { it.isMp4 }
                            .thenByDescending { it.bitrate }
                    )
                    val primary = ranked.first()
                    if (!probeStreamPlayable(primary.url, cfg.userAgent)) {
                        return@use
                    }

                    val fallback = ranked.firstOrNull { it.url != primary.url && it.isMp4 != primary.isMp4 }
                        ?: ranked.firstOrNull { it.url != primary.url }

                    val videoDetails = root.optJSONObject("videoDetails")
                    val lengthSec = videoDetails?.optString("lengthSeconds")?.toLongOrNull() ?: 0L
                    val durationMs = if (lengthSec > 0L) lengthSec * 1000L else primary.approxDurationMs

                    var bestThumb = ""
                    var bestArea = -1
                    val thumbs = videoDetails?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    if (thumbs != null) {
                        for (i in 0 until thumbs.length()) {
                            val t = thumbs.optJSONObject(i) ?: continue
                            val tUrl = t.optString("url").trim()
                            if (tUrl.isBlank()) continue
                            val area = t.optInt("width", 0) * t.optInt("height", 0)
                            if (area >= bestArea) {
                                bestArea = area
                                bestThumb = tUrl
                            }
                        }
                    }
                    val artworkUrl = if (bestThumb.isNotBlank()) {
                        upgradeThumbnailUrl(bestThumb)
                    } else {
                        "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
                    }

                    return ResolvedAudio(
                        streamUrl = primary.url,
                        fallbackUrl = fallback?.url,
                        userAgent = cfg.userAgent,
                        durationMs = durationMs,
                        artworkUrl = artworkUrl
                    )
                }
            } catch (_: Exception) {
                // Try next Innertube fallback client
            }
        }
        return null
    }
}
