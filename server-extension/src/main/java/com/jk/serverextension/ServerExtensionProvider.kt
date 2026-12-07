package com.jk.serverextension

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Exported IPC ContentProvider implementing JK Media Server Extension API v1.
 * Controlled directly from JK Music Settings and JK Videos Settings.
 */
class ServerExtensionProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle().apply { putString("error", "No context") }
        return when (method) {
            "info", "status" -> buildStatusBundle(ctx)

            "start" -> {
                if (extras != null) {
                    if (extras.containsKey("music_enabled")) {
                        ServerConfig.setMusicEnabled(ctx, extras.getBoolean("music_enabled", true))
                    }
                    if (extras.containsKey("video_enabled")) {
                        ServerConfig.setVideoEnabled(ctx, extras.getBoolean("video_enabled", true))
                    }
                    if (extras.containsKey("port")) {
                        val p = extras.getInt("port", ServerConfig.DEFAULT_PORT)
                        if (p in 1024..65535) ServerConfig.setPort(ctx, p)
                    }
                }
                if (!ServerConfig.hasCustomPassword(ctx)) {
                    buildStatusBundle(ctx).apply {
                        putBoolean("needs_password", true)
                    }
                } else if (!MediaLibraryRepository.hasMediaPermissions(ctx)) {
                    buildStatusBundle(ctx).apply {
                        putBoolean("needs_permission", true)
                    }
                } else {
                    try {
                        MediaServerForegroundService.startServer(ctx)
                        buildStatusBundle(ctx).apply {
                            putBoolean("running", true)
                        }
                    } catch (_: Throwable) {
                        buildStatusBundle(ctx).apply {
                            putBoolean("needs_permission", true)
                        }
                    }
                }
            }

            "stop" -> {
                MediaServerForegroundService.stopServer(ctx)
                buildStatusBundle(ctx).apply {
                    putBoolean("running", false)
                }
            }

            "set_password" -> {
                val rawPass = arg?.trim().orEmpty()
                if (rawPass.length >= 4) {
                    ServerConfig.setCustomPassword(ctx, rawPass)
                }
                MediaServerForegroundService.refreshNotification(ctx)
                buildStatusBundle(ctx)
            }

            "revoke_device" -> {
                val id = arg?.trim().orEmpty()
                if (id.isNotEmpty()) {
                    ServerSecurityManager.revokeById(id)
                }
                buildStatusBundle(ctx)
            }

            "revoke_all" -> {
                ServerSecurityManager.revokeAll()
                buildStatusBundle(ctx)
            }

            "set_config" -> {
                if (extras != null) {
                    if (extras.containsKey("music_enabled")) {
                        ServerConfig.setMusicEnabled(ctx, extras.getBoolean("music_enabled", true))
                    }
                    if (extras.containsKey("video_enabled")) {
                        ServerConfig.setVideoEnabled(ctx, extras.getBoolean("video_enabled", true))
                    }
                    if (extras.containsKey("port")) {
                        val newPort = extras.getInt("port", ServerConfig.DEFAULT_PORT)
                        if (newPort in 1024..65535 && newPort != ServerConfig.getPort(ctx)) {
                            ServerConfig.setPort(ctx, newPort)
                            if (MediaServerForegroundService.isRunning) {
                                MediaServerForegroundService.stopServer(ctx)
                                MediaServerForegroundService.startServer(ctx)
                            }
                        }
                    }
                }
                buildStatusBundle(ctx)
            }

            else -> Bundle().apply { putString("error", "Unknown method: $method") }
        }
    }

    private fun buildStatusBundle(ctx: Context): Bundle = Bundle().apply {
        putInt("api_version", 1)
        putString("name", "JK Media Server")
        putString("version", BuildConfig.VERSION_NAME)
        putBoolean("running", MediaServerForegroundService.isRunning)
        putString("url", MediaServerForegroundService.getUrl(ctx))
        putString("local_url", MediaServerForegroundService.getLocalUrl(ctx))
        putInt("port", MediaServerForegroundService.getActivePort(ctx))
        putBoolean("has_password", ServerConfig.hasCustomPassword(ctx))
        putString("password_preview", ServerConfig.getStoredPasswordForOwner(ctx))
        putBoolean("music_enabled", ServerConfig.isMusicEnabled(ctx))
        putBoolean("video_enabled", ServerConfig.isVideoEnabled(ctx))
        putBoolean("has_permissions", MediaLibraryRepository.hasMediaPermissions(ctx))
        putBoolean("battery_opt_ignored", MediaServerForegroundService.isBatteryOptimizationIgnored(ctx))
        putString("devices_json", ServerSecurityManager.devicesToJson())
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
