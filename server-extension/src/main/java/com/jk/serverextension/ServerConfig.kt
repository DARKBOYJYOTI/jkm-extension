package com.jk.serverextension

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom

object ServerConfig {
    private const val PREFS_NAME = "jk_server_ext_prefs"
    private const val KEY_PORT = "port"
    private const val KEY_MUSIC_ENABLED = "music_enabled"
    private const val KEY_VIDEO_ENABLED = "video_enabled"
    private const val KEY_PASS_SALT = "password_salt"
    private const val KEY_PASS_HASH = "password_hash"
    private const val KEY_PASS_DISPLAY = "password_display"

    const val DEFAULT_PORT = 8080
    private const val LEGACY_DEFAULT_PORT = 8096
    const val MDNS_HOST = "jkm.local"

    fun getPort(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        if (stored == LEGACY_DEFAULT_PORT) {
            prefs.edit().putInt(KEY_PORT, DEFAULT_PORT).apply()
            return DEFAULT_PORT
        }
        return stored.coerceIn(1024, 65535)
    }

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

    fun hasCustomPassword(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !prefs.getString(KEY_PASS_HASH, null).isNullOrBlank()
    }

    fun setCustomPassword(context: Context, rawPassword: String) {
        val trimmed = rawPassword.trim()
        if (trimmed.length < 4) return
        val saltBytes = ByteArray(16)
        SecureRandom().nextBytes(saltBytes)
        val saltHex = saltBytes.joinToString("") { "%02x".format(it) }
        val hashHex = sha256Hex("$saltHex:$trimmed")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PASS_SALT, saltHex)
            .putString(KEY_PASS_HASH, hashHex)
            .putString(KEY_PASS_DISPLAY, trimmed)
            .apply()
    }

    fun getStoredPasswordForOwner(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PASS_DISPLAY, null)
            .orEmpty()

    fun verifyCustomPassword(context: Context, candidate: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val salt = prefs.getString(KEY_PASS_SALT, null) ?: return false
        val expected = prefs.getString(KEY_PASS_HASH, null) ?: return false
        val actual = sha256Hex("$salt:${candidate.trim()}")
        if (actual.length != expected.length) return false
        var diff = 0
        for (i in actual.indices) {
            diff = diff or (actual[i].code xor expected[i].code)
        }
        return diff == 0
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
