package com.jk.serverextension

import android.content.Context

object ServerConfig {
    private const val PREFS_NAME = "jk_server_ext_prefs"
    private const val KEY_PORT = "port"
    private const val KEY_MUSIC_ENABLED = "music_enabled"
    private const val KEY_VIDEO_ENABLED = "video_enabled"

    const val DEFAULT_PORT = 8096

    fun getPort(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PORT, DEFAULT_PORT)
            .coerceIn(1024, 65535)

    fun setPort(context: Context, port: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PORT, port.coerceIn(1024, 65535))
            .apply()
    }

    fun isMusicEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MUSIC_ENABLED, true)

    fun setMusicEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MUSIC_ENABLED, enabled)
            .apply()
    }

    fun isVideoEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_VIDEO_ENABLED, true)

    fun setVideoEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_VIDEO_ENABLED, enabled)
            .apply()
    }
}
