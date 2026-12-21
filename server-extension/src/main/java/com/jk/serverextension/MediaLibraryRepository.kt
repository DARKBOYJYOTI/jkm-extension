package com.jk.serverextension

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * MediaStore-backed library repository for JK Media Server.
 * Exposes ONLY numeric MediaStore IDs to clients (never raw filesystem paths)
 * and automatically respects JK Media Player's blacklisted folders & files.
 */
class MediaLibraryRepository(private val context: Context) {

    data class TrackEntry(
        val id: Long,
        val title: String,
        val artist: String,
        val album: String,
        val albumId: Long,
        val durationMs: Long,
        val sizeBytes: Long,
        val mimeType: String,
        val folder: String,
        val dateAdded: Long,
        val contentUri: Uri,
        val dataPath: String
    )

    data class VideoEntry(
        val id: Long,
        val title: String,
        val folder: String,
        val durationMs: Long,
        val sizeBytes: Long,
        val width: Int,
        val height: Int,
        val mimeType: String,
        val dateAdded: Long,
        val contentUri: Uri,
        val dataPath: String,
        val hasSubtitle: Boolean
    )

    private val artCache = object : LruCache<String, ByteArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    @Volatile private var cachedTracks: List<TrackEntry> = emptyList()
    @Volatile private var cachedVideos: List<VideoEntry> = emptyList()
    @Volatile private var tracksById: Map<Long, TrackEntry> = emptyMap()
    @Volatile private var videosById: Map<Long, VideoEntry> = emptyMap()
    @Volatile private var lastScanMs: Long = 0L

    companion object {
        private const val CACHE_TTL_MS = 12_000L

        fun hasMediaPermissions(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED ||
                    context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            } else {
                context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
        }
    }

    private fun ensureFresh(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && lastScanMs > 0L && now - lastScanMs < CACHE_TTL_MS) return
        synchronized(this) {
            if (!force && lastScanMs > 0L && System.currentTimeMillis() - lastScanMs < CACHE_TTL_MS) return
            val sync = PlayerSyncBridge.getSyncState(context, forceRefresh = force)
            val tracks = scanAudio(sync)
            val videos = scanVideos(sync)
            cachedTracks = tracks
            cachedVideos = videos
            tracksById = tracks.associateBy { it.id }
            videosById = videos.associateBy { it.id }
            lastScanMs = System.currentTimeMillis()
        }
    }

    fun getTracks(forceRefresh: Boolean = false): List<TrackEntry> {
        ensureFresh(forceRefresh)
        return cachedTracks
    }

    fun getVideos(forceRefresh: Boolean = false): List<VideoEntry> {
        ensureFresh(forceRefresh)
        return cachedVideos
    }

    fun findTrack(id: Long): TrackEntry? {
        ensureFresh()
        return tracksById[id]
    }

    fun findVideo(id: Long): VideoEntry? {
        ensureFresh()
        return videosById[id]
    }

    private fun scanAudio(sync: PlayerSyncBridge.PlayerSyncState): List<TrackEntry> {
        val hasAudio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        if (!hasAudio) return emptyList()

        val minDurationMs = if (sync.available && sync.filterShortAudio) 30_000L else 5_000L
        val result = ArrayList<TrackEntry>(256)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATA
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= $minDurationMs"
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)

                while (cursor.moveToNext()) {
                    val path = cursor.getString(dataCol).orEmpty()
                    if (PlayerSyncBridge.isPathBlacklisted(
                            path,
                            sync.musicBlacklistedFolders,
                            sync.musicBlacklistedFiles
                        )
                    ) {
                        continue
                    }
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown Track"
                    val rawArtist = cursor.getString(artistCol).orEmpty()
                    val artist = if (rawArtist.isBlank() || rawArtist == "<unknown>") "Unknown Artist" else rawArtist
                    val rawAlbum = cursor.getString(albumCol).orEmpty()
                    val album = if (rawAlbum.isBlank() || rawAlbum == "<unknown>") "Unknown Album" else rawAlbum
                    val albumId = cursor.getLong(albumIdCol)
                    val duration = cursor.getLong(durCol).coerceAtLeast(0L)
                    val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    val mime = cursor.getString(mimeCol)?.takeIf { it.isNotBlank() } ?: "audio/mpeg"
                    val dateAdded = cursor.getLong(dateCol)
                    val folder = File(path).parentFile?.name?.takeIf { it.isNotBlank() } ?: "Music"
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

                    result.add(
                        TrackEntry(
                            id = id,
                            title = title,
                            artist = artist,
                            album = album,
                            albumId = albumId,
                            durationMs = duration,
                            sizeBytes = size,
                            mimeType = mime,
                            folder = folder,
                            dateAdded = dateAdded,
                            contentUri = uri,
                            dataPath = path
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }
        return result
    }

    private fun scanVideos(sync: PlayerSyncBridge.PlayerSyncState): List<VideoEntry> {
        val hasVideo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        } else {
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        if (!hasVideo) return emptyList()

        val result = ArrayList<VideoEntry>(128)
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DATA
        )
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val displayCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)

                while (cursor.moveToNext()) {
                    val path = cursor.getString(dataCol).orEmpty()
                    if (PlayerSyncBridge.isPathBlacklisted(
                            path,
                            sync.videoBlacklistedFolders,
                            sync.videoBlacklistedFiles
                        )
                    ) {
                        continue
                    }
                    val id = cursor.getLong(idCol)
                    val displayName = cursor.getString(displayCol).orEmpty()
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() }
                        ?: displayName.substringBeforeLast('.').ifBlank { "Video" }
                    val duration = cursor.getLong(durCol).coerceAtLeast(0L)
                    val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    val width = cursor.getInt(widthCol).coerceAtLeast(0)
                    val height = cursor.getInt(heightCol).coerceAtLeast(0)
                    val mime = cursor.getString(mimeCol)?.takeIf { it.isNotBlank() } ?: "video/mp4"
                    val dateAdded = cursor.getLong(dateCol)
                    val folder = File(path).parentFile?.name?.takeIf { it.isNotBlank() } ?: "Videos"
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    val hasSub = hasQuickSiblingSubtitle(path)

                    result.add(
                        VideoEntry(
                            id = id,
                            title = title,
                            folder = folder,
                            durationMs = duration,
                            sizeBytes = size,
                            width = width,
                            height = height,
                            mimeType = mime,
                            dateAdded = dateAdded,
                            contentUri = uri,
                            dataPath = path,
                            hasSubtitle = hasSub
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }
        return result
    }

    fun getAudioArtworkBytes(trackId: Long): ByteArray? {
        val key = "a_$trackId"
        artCache.get(key)?.let { return it }
        val track = findTrack(trackId) ?: return null
        val bytes = loadThumbnailJpeg(track.contentUri, 512, 512)
            ?: loadAlbumArtFallback(track.albumId)
            ?: return null
        artCache.put(key, bytes)
        return bytes
    }

    fun getVideoThumbnailBytes(videoId: Long): ByteArray? {
        val key = "v_$videoId"
        artCache.get(key)?.let { return it }
        val video = findVideo(videoId) ?: return null
        val bytes = loadThumbnailJpeg(video.contentUri, 640, 360) ?: return null
        artCache.put(key, bytes)
        return bytes
    }

    private fun loadThumbnailJpeg(uri: Uri, width: Int, height: Int): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            val bmp = context.contentResolver.loadThumbnail(uri, Size(width, height), null)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 84, out)
            bmp.recycle()
            out.toByteArray()
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadAlbumArtFallback(albumId: Long): ByteArray? {
        if (albumId <= 0L) return null
        return try {
            val artUri = ContentUris.withAppendedId(
                Uri.parse("content://media/external/audio/albumart"),
                albumId
            )
            context.contentResolver.openInputStream(artUri)?.use { it.readBytes() }
        } catch (_: Throwable) {
            null
        }
    }

    fun getVideoSubtitleWebVtt(
        videoId: Long,
        extIndex: Int? = null,
        embeddedTrackIndex: Int? = null,
        ffmpegSubIndex: Int? = null
    ): String? {
        val video = findVideo(videoId) ?: return null
        if (ffmpegSubIndex != null) {
            return VideoTrackExtractor.extractEmbeddedSubtitleWebVttByFfmpeg(
                context,
                videoId,
                video.contentUri,
                video.dataPath,
                ffmpegSubIndex
            )
        }
        if (embeddedTrackIndex != null) {
            return VideoTrackExtractor.extractEmbeddedSubtitleWebVtt(
                context,
                videoId,
                video.contentUri,
                embeddedTrackIndex
            )
        }
        val siblings = VideoTrackExtractor.findSiblingSubtitleFiles(video.dataPath)
        val subFile = siblings.getOrNull(extIndex ?: 0) ?: return null
        return try {
            val raw = subFile.readText(Charsets.UTF_8)
            if (subFile.extension.equals("vtt", ignoreCase = true)) {
                raw
            } else {
                convertSrtToWebVtt(raw)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun hasQuickSiblingSubtitle(videoPath: String): Boolean {
        if (videoPath.isBlank()) return false
        val vf = File(videoPath)
        val parent = vf.parentFile ?: return false
        val base = vf.nameWithoutExtension
        return File(parent, "$base.srt").exists() || File(parent, "$base.vtt").exists()
    }

    private fun convertSrtToWebVtt(srt: String): String {
        val normalized = srt.replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n")
        val timeRegex = Regex("""(\d{2}:\d{2}:\d{2}),(\d{3})\s*-->\s*(\d{2}:\d{2}:\d{2}),(\d{3})""")
        val converted = timeRegex.replace(normalized) { m ->
            "${m.groupValues[1]}.${m.groupValues[2]} --> ${m.groupValues[3]}.${m.groupValues[4]}"
        }
        return "WEBVTT\n\n$converted"
    }

    fun trackToJson(t: TrackEntry): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("title", t.title)
        put("artist", t.artist)
        put("album", t.album)
        put("albumId", t.albumId)
        put("durationMs", t.durationMs)
        put("sizeBytes", t.sizeBytes)
        put("mimeType", t.mimeType)
        put("folder", t.folder)
        put("dateAdded", t.dateAdded)
        put("artUrl", "/api/v1/art/audio/${t.id}")
        put("streamUrl", "/api/v1/stream/audio/${t.id}")
    }

    fun videoToJson(v: VideoEntry): JSONObject = JSONObject().apply {
        put("id", v.id)
        put("title", v.title)
        put("folder", v.folder)
        put("durationMs", v.durationMs)
        put("sizeBytes", v.sizeBytes)
        put("width", v.width)
        put("height", v.height)
        put("mimeType", v.mimeType)
        put("dateAdded", v.dateAdded)
        put("hasSubtitle", v.hasSubtitle)
        put("thumbUrl", "/api/v1/art/video/${v.id}")
        put("streamUrl", "/api/v1/stream/video/${v.id}")
        if (v.hasSubtitle) {
            put("subtitleUrl", "/api/v1/subtitles/video/${v.id}")
        }
    }

    fun tracksToJsonArray(tracks: List<TrackEntry>): JSONArray =
        JSONArray().apply { tracks.forEach { put(trackToJson(it)) } }

    fun videosToJsonArray(videos: List<VideoEntry>): JSONArray =
        JSONArray().apply { videos.forEach { put(videoToJson(it)) } }
}
