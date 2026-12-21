package com.jk.serverextension

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFmpegKitConfig
import com.antonkarpenko.ffmpegkit.FFmpegSession
import com.antonkarpenko.ffmpegkit.FFprobeKit
import com.antonkarpenko.ffmpegkit.ReturnCode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Inspects local video files using Android's built-in MediaExtractor to expose:
 * - Audio tracks (language, codec, channels, browser compatibility)
 * - External & embedded subtitle tracks (converted on demand to WebVTT)
 * - Audio track remux (AAC/MP3/Opus -> fast M4A copy) and AC3/EAC3 -> AAC transcode fallback
 *   so dual-audio movies and unsupported browser audio codecs play cleanly in web browsers.
 */
object VideoTrackExtractor {

    private val BROWSER_SUPPORTED_AUDIO_MIMES = setOf(
        "audio/mp4a-latm",
        "audio/mpeg",
        "audio/opus",
        "audio/vorbis",
        "audio/flac",
        "audio/raw"
    )

    private val MUXER_COPY_AUDIO_MIMES = setOf(
        "audio/mp4a-latm",
        "audio/mpeg"
    )

    private val SUBTITLE_MIMES = setOf(
        "application/x-subrip",
        "text/vtt",
        "text/x-ssa",
        "text/x-ass",
        "application/ttml+xml"
    )

    private val BITMAP_SUBTITLE_CODECS = setOf(
        "hdmv_pgs_subtitle",
        "pgssub",
        "dvd_subtitle",
        "dvdsub",
        "dvb_subtitle",
        "dvbsub",
        "xsub"
    )

    private fun resolveFfmpegInputPath(context: Context, contentUri: Uri, dataPath: String): String? {
        return try {
            if (dataPath.isNotBlank() && File(dataPath).canRead()) {
                dataPath
            } else {
                FFmpegKitConfig.getSafParameterForRead(context, contentUri)
            }
        } catch (_: Throwable) {
            null
        }
    }

    data class ExtractedAudioResult(
        val file: File,
        val mimeType: String
    )

    class LiveAudioPipe(
        val pipePath: String,
        private val session: FFmpegSession
    ) {
        @Volatile private var closed = false
        fun close() {
            if (closed) return
            closed = true
            try { FFmpegKit.cancel(session.sessionId) } catch (_: Throwable) {}
            try { FFmpegKitConfig.closeFFmpegPipe(pipePath) } catch (_: Throwable) {}
        }
    }

    fun isDirectCopyAudioTrack(context: Context, contentUri: Uri, trackIndex: Int): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, contentUri, null)
            if (trackIndex < 0 || trackIndex >= extractor.trackCount) return false
            val mime = extractor.getTrackFormat(trackIndex).getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT).orEmpty()
            mime in MUXER_COPY_AUDIO_MIMES
        } catch (_: Throwable) {
            false
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    /**
     * Starts an instant-start single-stream live Fragmented MP4 remux:
     * - Copies the original video stream untouched (`-c:v copy`, 0% video CPU)
     * - Transcodes ONLY the selected audio track (E-AC3/AC3/DTS/Opus/etc.) to stereo AAC 192k
     * - Streams live fMP4 directly into a named Unix pipe for native `<video>` playback
     *   with zero autoplay blocking and 100% lip-sync.
     */
    fun startLiveRemuxMp4Pipe(
        context: Context,
        contentUri: Uri,
        dataPath: String,
        audioTrackIndex: Int,
        startSec: Double
    ): LiveAudioPipe? {
        val extractor = MediaExtractor()
        var audioOrdinal = 0
        var isHevc = false
        try {
            extractor.setDataSource(context, contentUri, null)
            for (i in 0 until extractor.trackCount) {
                val m = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT).orEmpty()
                if (m.contains("hevc") || m.contains("h265")) {
                    isHevc = true
                }
                if (audioTrackIndex >= 0 && i < audioTrackIndex && m.startsWith("audio/")) {
                    audioOrdinal++
                }
            }
        } catch (_: Throwable) {
            audioOrdinal = 0
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }

        val inputPath = try {
            if (dataPath.isNotBlank() && File(dataPath).canRead()) {
                dataPath
            } else {
                FFmpegKitConfig.getSafParameterForRead(context, contentUri)
            }
        } catch (_: Throwable) {
            null
        }
        if (inputPath.isNullOrBlank()) return null

        val pipePath = FFmpegKitConfig.registerNewFFmpegPipe(context) ?: return null
        val args = mutableListOf("-y", "-nostdin", "-loglevel", "warning", "-fflags", "+genpts")
        if (startSec > 0.05) {
            // -noaccurate_seek forces both copied video AND transcoded audio to start
            // from the exact same keyframe timestamp, preventing audio-ahead-of-video drift.
            args.add("-noaccurate_seek")
            args.add("-ss")
            args.add(String.format(Locale.US, "%.2f", startSec))
        }
        args.addAll(
            listOf(
                "-i", inputPath,
                "-map", "0:v:0",
                "-map", "0:a:$audioOrdinal?",
                "-c:v", "copy"
            )
        )
        if (isHevc) {
            args.addAll(listOf("-tag:v", "hvc1"))
        }
        args.addAll(
            listOf(
                "-af", "aresample=async=1",
                "-c:a", "aac",
                "-ac", "2",
                "-ar", "48000",
                "-b:a", "192k",
                "-max_muxing_queue_size", "1024",
                "-avoid_negative_ts", "make_zero",
                "-f", "mp4",
                "-movflags", "frag_keyframe+empty_moov+default_base_moof+negative_cts_offsets",
                pipePath
            )
        )
        return try {
            val session = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray()) { completed ->
                if (!ReturnCode.isSuccess(completed.returnCode) && !ReturnCode.isCancel(completed.returnCode)) {
                    android.util.Log.w("JKFFmpeg", "Live remux failed (${completed.returnCode}): ${completed.failStackTrace ?: completed.output}")
                }
            }
            LiveAudioPipe(pipePath, session)
        } catch (t: Throwable) {
            android.util.Log.w("JKFFmpeg", "startLiveRemuxMp4Pipe error", t)
            try { FFmpegKitConfig.closeFFmpegPipe(pipePath) } catch (_: Throwable) {}
            null
        }
    }

    /**
     * Starts an instant-start live FFmpeg transcode (E-AC3/AC3/DTS/TrueHD/Opus/FLAC -> live MP3)
     * into a named Unix pipe so the browser starts playing sound within ~0.5s with zero full-file wait.
     */
    fun startLiveAudioPipe(
        context: Context,
        contentUri: Uri,
        dataPath: String,
        trackIndex: Int,
        startSec: Double
    ): LiveAudioPipe? {
        val extractor = MediaExtractor()
        val audioOrdinal = try {
            extractor.setDataSource(context, contentUri, null)
            if (trackIndex < 0 || trackIndex >= extractor.trackCount) return null
            var ord = 0
            for (i in 0 until trackIndex) {
                val m = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT).orEmpty()
                if (m.startsWith("audio/")) ord++
            }
            ord
        } catch (_: Throwable) {
            0
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }

        val inputPath = try {
            if (dataPath.isNotBlank() && File(dataPath).canRead()) {
                dataPath
            } else {
                FFmpegKitConfig.getSafParameterForRead(context, contentUri)
            }
        } catch (_: Throwable) {
            null
        }
        if (inputPath.isNullOrBlank()) return null

        val pipePath = FFmpegKitConfig.registerNewFFmpegPipe(context) ?: return null
        val args = mutableListOf("-y", "-nostdin")
        if (startSec > 0.05) {
            args.add("-ss")
            args.add(String.format(Locale.US, "%.2f", startSec))
        }
        args.addAll(
            listOf(
                "-i", inputPath,
                "-map", "0:a:$audioOrdinal",
                "-vn", "-sn", "-dn",
                "-ac", "2",
                "-ar", "48000",
                "-c:a", "libmp3lame",
                "-b:a", "192k",
                "-f", "mp3",
                pipePath
            )
        )
        return try {
            val session = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray()) { }
            LiveAudioPipe(pipePath, session)
        } catch (_: Throwable) {
            try { FFmpegKitConfig.closeFFmpegPipe(pipePath) } catch (_: Throwable) {}
            null
        }
    }

    fun inspectVideoTracks(
        context: Context,
        videoId: Long,
        contentUri: Uri,
        dataPath: String
    ): JSONObject {
        val audioArr = JSONArray()
        val subArr = JSONArray()

        // 1. External sibling subtitle files (.vtt / .srt / .en.srt / .hi.srt etc.)
        findSiblingSubtitleFiles(dataPath).forEachIndexed { idx, file ->
            val langLabel = parseLanguageFromSubtitleName(file, dataPath)
            subArr.put(
                JSONObject().apply {
                    put("id", "ext_$idx")
                    put("label", langLabel)
                    put("language", langLabel)
                    put("source", "external")
                    put("url", "/api/v1/subtitles/video/$videoId?ext=$idx")
                }
            )
        }

        // 1b. Embedded text subtitles via FFprobeKit (reliably detects MKV/MP4 SRT, ASS/SSA, VTT, mov_text)
        var ffprobeFoundSubs = false
        val ffInput = resolveFfmpegInputPath(context, contentUri, dataPath)
        if (!ffInput.isNullOrBlank()) {
            try {
                val probe = FFprobeKit.executeWithArguments(
                    arrayOf("-v", "quiet", "-print_format", "json", "-show_streams", "-select_streams", "s", ffInput)
                )
                if (ReturnCode.isSuccess(probe.returnCode) && !probe.output.isNullOrBlank()) {
                    val root = JSONObject(probe.output)
                    val streams = root.optJSONArray("streams")
                    if (streams != null) {
                        for (sIdx in 0 until streams.length()) {
                            val st = streams.optJSONObject(sIdx) ?: continue
                            val codec = st.optString("codec_name", "").lowercase(Locale.ROOT)
                            if (codec in BITMAP_SUBTITLE_CODECS) continue
                            val tags = st.optJSONObject("tags")
                            val rawLang = tags?.optString("language", "")?.trim().orEmpty()
                            val rawTitle = tags?.optString("title", "")?.trim().orEmpty()
                            val langDisplay = formatLanguageLabel(rawLang)
                            val label = when {
                                rawTitle.isNotEmpty() && langDisplay.isNotEmpty() &&
                                    !rawTitle.contains(langDisplay, ignoreCase = true) -> "$langDisplay — $rawTitle"
                                rawTitle.isNotEmpty() -> rawTitle
                                langDisplay.isNotEmpty() -> "$langDisplay (Embedded)"
                                else -> "Subtitle ${sIdx + 1} (Embedded)"
                            }
                            subArr.put(
                                JSONObject().apply {
                                    put("id", "ffsub_$sIdx")
                                    put("trackIndex", sIdx)
                                    put("label", label)
                                    put("language", rawLang.ifBlank { "und" })
                                    put("source", "embedded")
                                    put("url", "/api/v1/subtitles/video/$videoId?ffsub=$sIdx")
                                }
                            )
                            ffprobeFoundSubs = true
                        }
                    }
                }
            } catch (_: Throwable) {}
        }

        // 2. Embedded tracks via MediaExtractor (Audio tracks + fallback subtitle discovery)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, contentUri, null)
            val count = extractor.trackCount
            var audioOrder = 0
            var subOrder = 0
            for (i in 0 until count) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT) ?: continue
                val rawLang = if (fmt.containsKey(MediaFormat.KEY_LANGUAGE)) {
                    fmt.getString(MediaFormat.KEY_LANGUAGE).orEmpty().trim()
                } else {
                    ""
                }
                val langDisplay = formatLanguageLabel(rawLang)

                if (mime.startsWith("audio/")) {
                    audioOrder++
                    val channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else {
                        2
                    }
                    val sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    } else {
                        48000
                    }
                    val codecShort = shortCodecName(mime)
                    val chLabel = when (channels) {
                        1 -> "Mono"
                        2 -> "Stereo"
                        6 -> "5.1"
                        8 -> "7.1"
                        else -> "${channels}ch"
                    }
                    val label = if (langDisplay.isNotEmpty()) {
                        "$langDisplay ($codecShort • $chLabel)"
                    } else {
                        "Audio $audioOrder ($codecShort • $chLabel)"
                    }
                    val browserSupported = mime in BROWSER_SUPPORTED_AUDIO_MIMES
                    audioArr.put(
                        JSONObject().apply {
                            put("index", i)
                            put("order", audioOrder - 1)
                            put("language", rawLang.ifBlank { "und" })
                            put("label", label)
                            put("mime", mime)
                            put("codec", codecShort)
                            put("channels", channels)
                            put("sampleRate", sampleRate)
                            put("browserSupported", browserSupported)
                            put("streamUrl", "/api/v1/stream/video/$videoId/audio/$i")
                        }
                    )
                } else if (!ffprobeFoundSubs && (mime in SUBTITLE_MIMES || mime.startsWith("text/"))) {
                    subOrder++
                    val label = if (langDisplay.isNotEmpty()) {
                        "$langDisplay (Embedded)"
                    } else {
                        "Subtitle $subOrder (Embedded)"
                    }
                    subArr.put(
                        JSONObject().apply {
                            put("id", "emb_$i")
                            put("trackIndex", i)
                            put("label", label)
                            put("language", rawLang.ifBlank { "und" })
                            put("source", "embedded")
                            put("url", "/api/v1/subtitles/video/$videoId?embedded=$i")
                        }
                    )
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }

        return JSONObject().apply {
            put("audioTracks", audioArr)
            put("subtitleTracks", subArr)
        }
    }

    fun findSiblingSubtitleFiles(videoPath: String): List<File> {
        if (videoPath.isBlank()) return emptyList()
        val videoFile = File(videoPath)
        val parent = videoFile.parentFile ?: return emptyList()
        val base = videoFile.nameWithoutExtension
        val files = parent.listFiles() ?: return emptyList()
        return files
            .filter { f ->
                f.isFile && f.canRead() &&
                    (f.extension.equals("vtt", true) || f.extension.equals("srt", true)) &&
                    (f.nameWithoutExtension.equals(base, true) ||
                        f.nameWithoutExtension.startsWith("$base.", true))
            }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    fun extractEmbeddedSubtitleWebVttByFfmpeg(
        context: Context,
        videoId: Long,
        contentUri: Uri,
        dataPath: String,
        subOrder: Int
    ): String? {
        if (subOrder < 0) return null
        val cacheDir = File(context.cacheDir, "jk_server_subs").apply { mkdirs() }
        val cacheFile = File(cacheDir, "v_${videoId}_ffsub_${subOrder}.vtt")
        if (cacheFile.exists() && cacheFile.length() > 8) {
            return try { cacheFile.readText(Charsets.UTF_8) } catch (_: Throwable) { null }
        }

        val inputPath = resolveFfmpegInputPath(context, contentUri, dataPath) ?: return null
        val tmpFile = File(cacheDir, "v_${videoId}_ffsub_${subOrder}_${System.nanoTime()}.vtt")
        return try {
            val args = arrayOf(
                "-y", "-nostdin", "-hide_banner", "-loglevel", "error",
                "-i", inputPath,
                "-vn", "-an",
                "-map", "0:s:$subOrder",
                "-f", "webvtt",
                tmpFile.absolutePath
            )
            val session = FFmpegKit.executeWithArguments(args)
            if (ReturnCode.isSuccess(session.returnCode) && tmpFile.exists() && tmpFile.length() > 8) {
                val text = tmpFile.readText(Charsets.UTF_8)
                try {
                    if (cacheFile.exists()) cacheFile.delete()
                    if (!tmpFile.renameTo(cacheFile)) {
                        cacheFile.writeText(text, Charsets.UTF_8)
                        tmpFile.delete()
                    }
                } catch (_: Throwable) {}
                text
            } else {
                try { tmpFile.delete() } catch (_: Throwable) {}
                null
            }
        } catch (_: Throwable) {
            try { tmpFile.delete() } catch (_: Throwable) {}
            null
        }
    }

    fun extractEmbeddedSubtitleWebVtt(
        context: Context,
        videoId: Long,
        contentUri: Uri,
        trackIndex: Int
    ): String? {
        val cacheDir = File(context.cacheDir, "jk_server_subs").apply { mkdirs() }
        val cacheFile = File(cacheDir, "v_${videoId}_sub_${trackIndex}.vtt")
        if (cacheFile.exists() && cacheFile.length() > 8) {
            return try { cacheFile.readText(Charsets.UTF_8) } catch (_: Throwable) { null }
        }

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, contentUri, null)
            if (trackIndex < 0 || trackIndex >= extractor.trackCount) return null
            val fmt = extractor.getTrackFormat(trackIndex)
            val mime = fmt.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT).orEmpty()
            extractor.selectTrack(trackIndex)

            val sb = StringBuilder("WEBVTT\n\n")
            val buf = ByteBuffer.allocate(64 * 1024)
            var cueCount = 0
            while (cueCount < 10_000) {
                buf.clear()
                val size = extractor.readSampleData(buf, 0)
                if (size <= 0) break
                val startUs = extractor.sampleTime.coerceAtLeast(0L)
                val bytes = ByteArray(size)
                buf.get(bytes)
                val rawText = String(bytes, Charsets.UTF_8).trim()
                extractor.advance()
                val nextStartUs = extractor.sampleTime
                val endUs = if (nextStartUs > startUs && nextStartUs - startUs < 8_000_000L) {
                    nextStartUs - 50_000L
                } else {
                    startUs + 3_500_000L
                }
                val cleaned = cleanEmbeddedSubtitleText(rawText, mime)
                if (cleaned.isNotBlank()) {
                    sb.append(formatVttTimestamp(startUs))
                        .append(" --> ")
                        .append(formatVttTimestamp(endUs))
                        .append('\n')
                        .append(cleaned)
                        .append("\n\n")
                    cueCount++
                }
            }
            if (cueCount == 0) return null
            val result = sb.toString()
            try { cacheFile.writeText(result, Charsets.UTF_8) } catch (_: Throwable) {}
            result
        } catch (_: Throwable) {
            null
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    /**
     * Extracts or transcodes the selected audio track into a browser-playable `.m4a` file in cacheDir.
     * - For AAC / MP3: instant MediaMuxer packet copy (zero re-encoding).
     * - For AC3 / EAC3 / Opus / Vorbis / DTS: decodes via Android MediaCodec and encodes to AAC M4A.
     */
    fun getOrExtractAudioTrack(
        context: Context,
        videoId: Long,
        contentUri: Uri,
        dataPath: String,
        trackIndex: Int
    ): ExtractedAudioResult? {
        val cacheDir = File(context.cacheDir, "jk_server_audio").apply { mkdirs() }
        pruneCacheIfNeeded(cacheDir, maxBytes = 240L * 1024L * 1024L)
        val outFile = File(cacheDir, "v_${videoId}_a_${trackIndex}.m4a")
        if (outFile.exists() && outFile.length() > 1024L) {
            return ExtractedAudioResult(outFile, "audio/mp4")
        }

        val tmpFile = File(cacheDir, "v_${videoId}_a_${trackIndex}.tmp.m4a")
        if (tmpFile.exists()) tmpFile.delete()

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, contentUri, null)
            if (trackIndex < 0 || trackIndex >= extractor.trackCount) return null
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT).orEmpty()
            if (!mime.startsWith("audio/")) return null

            var audioOrdinal = 0
            for (i in 0 until trackIndex) {
                val m = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.lowercase(Locale.ROOT).orEmpty()
                if (m.startsWith("audio/")) audioOrdinal++
            }

            val ok = if (mime in MUXER_COPY_AUDIO_MIMES) {
                remuxAudioTrackToM4a(extractor, trackIndex, format, tmpFile)
            } else {
                transcodeAudioWithFfmpeg(context, contentUri, dataPath, audioOrdinal, tmpFile) ||
                    transcodeAudioTrackToAacM4a(extractor, trackIndex, format, mime, tmpFile)
            }
            if (ok && tmpFile.exists() && tmpFile.length() > 1024L) {
                if (outFile.exists()) outFile.delete()
                tmpFile.renameTo(outFile)
                ExtractedAudioResult(outFile, "audio/mp4")
            } else {
                tmpFile.delete()
                null
            }
        } catch (_: Throwable) {
            tmpFile.delete()
            null
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    private fun transcodeAudioWithFfmpeg(
        context: Context,
        contentUri: Uri,
        dataPath: String,
        audioOrdinal: Int,
        outFile: File
    ): Boolean {
        return try {
            val inputPath = if (dataPath.isNotBlank() && File(dataPath).canRead()) {
                dataPath
            } else {
                FFmpegKitConfig.getSafParameterForRead(context, contentUri)
            }
            if (inputPath.isNullOrBlank()) return false
            val args = arrayOf(
                "-y",
                "-i", inputPath,
                "-map", "0:a:$audioOrdinal",
                "-vn",
                "-sn",
                "-dn",
                "-ac", "2",
                "-ar", "48000",
                "-c:a", "aac",
                "-b:a", "160k",
                "-movflags", "+faststart",
                outFile.absolutePath
            )
            val session = FFmpegKit.executeWithArguments(args)
            ReturnCode.isSuccess(session.returnCode) && outFile.exists() && outFile.length() > 1024L
        } catch (_: Throwable) {
            false
        }
    }

    private fun remuxAudioTrackToM4a(
        extractor: MediaExtractor,
        trackIndex: Int,
        format: MediaFormat,
        outFile: File
    ): Boolean {
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        return try {
            extractor.selectTrack(trackIndex)
            val dstTrack = muxer.addTrack(format)
            muxer.start()
            started = true
            val buf = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val sampleSize = extractor.readSampleData(buf, 0)
                if (sampleSize < 0) break
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                info.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(dstTrack, buf, info)
                extractor.advance()
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            try {
                if (started) muxer.stop()
            } catch (_: Throwable) {
            }
            try { muxer.release() } catch (_: Throwable) {}
        }
    }

    private fun transcodeAudioTrackToAacM4a(
        extractor: MediaExtractor,
        trackIndex: Int,
        inputFormat: MediaFormat,
        inputMime: String,
        outFile: File
    ): Boolean {
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            decoder = MediaCodec.createDecoderByType(inputMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                48000
            }
            val inChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                2
            }
            val encChannels = inChannels.coerceIn(1, 2)

            val encFormat = MediaFormat.createAudioFormat("audio/mp4a-latm", sampleRate, encChannels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
            }
            encoder = MediaCodec.createEncoderByType("audio/mp4a-latm")
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerTrack = -1

            extractor.selectTrack(trackIndex)
            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decodeDone = false
            var encodeDone = false

            while (!encodeDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        val size = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decodeDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000)
                    if (outIdx >= 0) {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (outBuf != null && decInfo.size > 0) {
                            outBuf.position(decInfo.offset)
                            outBuf.limit(decInfo.offset + decInfo.size)
                            val pcm = if (inChannels > 2) {
                                downmixPcm16ToStereo(outBuf, inChannels)
                            } else {
                                ByteArray(decInfo.size).also { outBuf.get(it) }
                            }
                            feedEncoderPcm(encoder, pcm, decInfo.presentationTimeUs, false)
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (isEos) {
                            feedEncoderPcm(encoder, ByteArray(0), decInfo.presentationTimeUs, true)
                            decodeDone = true
                        }
                    }
                }

                while (true) {
                    val encIdx = encoder.dequeueOutputBuffer(encInfo, 2_000)
                    if (encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            muxerTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    } else if (encIdx >= 0) {
                        val encBuf = encoder.getOutputBuffer(encIdx)
                        val isConfig = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isConfig && encBuf != null && encInfo.size > 0 && muxerStarted) {
                            encBuf.position(encInfo.offset)
                            encBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxerTrack, encBuf, encInfo)
                        }
                        encoder.releaseOutputBuffer(encIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encodeDone = true
                            break
                        }
                    } else {
                        break
                    }
                }
            }
            muxerStarted
        } catch (_: Throwable) {
            false
        } finally {
            try { decoder?.stop() } catch (_: Throwable) {}
            try { decoder?.release() } catch (_: Throwable) {}
            try { encoder?.stop() } catch (_: Throwable) {}
            try { encoder?.release() } catch (_: Throwable) {}
            try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
        }
    }

    private fun feedEncoderPcm(
        encoder: MediaCodec,
        pcm: ByteArray,
        ptsUs: Long,
        eos: Boolean
    ) {
        var offset = 0
        do {
            val inIdx = encoder.dequeueInputBuffer(10_000)
            if (inIdx < 0) continue
            val buf = encoder.getInputBuffer(inIdx) ?: break
            buf.clear()
            if (pcm.isEmpty() && eos) {
                encoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                return
            }
            val chunk = minOf(buf.capacity(), pcm.size - offset)
            buf.put(pcm, offset, chunk)
            offset += chunk
            val flags = if (eos && offset >= pcm.size) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
            encoder.queueInputBuffer(inIdx, 0, chunk, ptsUs, flags)
        } while (offset < pcm.size)
    }

    private fun downmixPcm16ToStereo(src: ByteBuffer, channels: Int): ByteArray {
        val sampleCount = src.remaining() / (2 * channels)
        val out = ByteArray(sampleCount * 4)
        var outPos = 0
        for (i in 0 until sampleCount) {
            val lLo = src.get().toInt() and 0xFF
            val lHi = src.get().toInt()
            val rLo = src.get().toInt() and 0xFF
            val rHi = src.get().toInt()
            var cSample = 0
            if (channels >= 3) {
                val cLo = src.get().toInt() and 0xFF
                val cHi = src.get().toInt()
                cSample = ((cHi shl 8) or cLo) / 2
            }
            for (skip in 3 until channels) {
                src.get(); src.get()
            }
            val l = (((lHi shl 8) or lLo) + cSample).coerceIn(-32768, 32767)
            val r = (((rHi shl 8) or rLo) + cSample).coerceIn(-32768, 32767)
            out[outPos++] = (l and 0xFF).toByte()
            out[outPos++] = ((l shr 8) and 0xFF).toByte()
            out[outPos++] = (r and 0xFF).toByte()
            out[outPos++] = ((r shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun pruneCacheIfNeeded(dir: File, maxBytes: Long) {
        try {
            val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
            var total = files.sumOf { it.length() }
            for (f in files) {
                if (total <= maxBytes) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        } catch (_: Throwable) {
        }
    }

    private fun cleanEmbeddedSubtitleText(raw: String, mime: String): String {
        var text = raw.replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n")
        if (mime.contains("ssa") || mime.contains("ass")) {
            // ASS dialogue lines have 8 comma-separated prefix fields before text
            val parts = text.split(',', limit = 9)
            if (parts.size == 9) text = parts[8]
            text = text.replace(Regex("""\{[^}]*\}"""), "")
                .replace("\\N", "\n")
                .replace("\\n", "\n")
        }
        return text.trim()
    }

    private fun formatVttTimestamp(us: Long): String {
        val totalMs = (us / 1000L).coerceAtLeast(0L)
        val h = totalMs / 3_600_000L
        val m = (totalMs % 3_600_000L) / 60_000L
        val s = (totalMs % 60_000L) / 1000L
        val ms = totalMs % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", h, m, s, ms)
    }

    private fun parseLanguageFromSubtitleName(file: File, videoPath: String): String {
        val base = File(videoPath).nameWithoutExtension
        val subBase = file.nameWithoutExtension
        val suffix = if (subBase.length > base.length && subBase.startsWith("$base.", true)) {
            subBase.substring(base.length + 1).trim()
        } else {
            ""
        }
        val formatted = formatLanguageLabel(suffix)
        return if (formatted.isNotEmpty()) "$formatted (External)" else "Subtitles (External)"
    }

    private fun formatLanguageLabel(code: String): String {
        val c = code.trim().lowercase(Locale.ROOT)
        if (c.isBlank() || c == "und" || c == "unknown") return ""
        return when (c) {
            "en", "eng", "english" -> "English"
            "hi", "hin", "hindi" -> "Hindi"
            "bn", "ben", "bengali" -> "Bengali"
            "ja", "jpn", "japanese" -> "Japanese"
            "ko", "kor", "korean" -> "Korean"
            "es", "spa", "spanish" -> "Spanish"
            "fr", "fre", "fra", "french" -> "French"
            "de", "ger", "deu", "german" -> "German"
            "ta", "tam", "tamil" -> "Tamil"
            "te", "tel", "telugu" -> "Telugu"
            "pa", "pan", "punjabi" -> "Punjabi"
            else -> Locale(c).displayLanguage.takeIf { it.isNotBlank() && it != c }
                ?: c.replaceFirstChar { it.uppercaseChar() }
        }
    }

    private fun shortCodecName(mime: String): String = when {
        mime.contains("mp4a") -> "AAC"
        mime.contains("eac3") -> "E-AC3"
        mime.contains("ac3") -> "AC3"
        mime.contains("dts") -> "DTS"
        mime.contains("opus") -> "Opus"
        mime.contains("vorbis") -> "Vorbis"
        mime.contains("flac") -> "FLAC"
        mime.contains("mpeg") -> "MP3"
        else -> mime.substringAfter('/').uppercase(Locale.ROOT)
    }
}
