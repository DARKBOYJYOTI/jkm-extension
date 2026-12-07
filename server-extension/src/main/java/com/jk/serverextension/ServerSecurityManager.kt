package com.jk.serverextension

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Security & session manager for JK Media Server:
 * - Cryptographically random 6-digit Pairing PIN (rotatable on demand).
 * - Per-IP brute-force rate limiter (5 failed PIN attempts / 60s window).
 * - 256-bit random Bearer / HttpOnly-cookie session tokens per paired client.
 * - Instant per-device or global session revocation.
 */
object ServerSecurityManager {

    data class PairedDevice(
        val id: String,
        val token: String,
        val deviceName: String,
        val ip: String,
        val createdAt: Long,
        @Volatile var lastSeenAt: Long
    )

    private data class FailureBucket(
        var count: Int,
        var windowStartMs: Long
    )

    private val random = SecureRandom()
    private val sessionsByToken = ConcurrentHashMap<String, PairedDevice>()
    private val sessionsById = ConcurrentHashMap<String, PairedDevice>()
    private val failedAttempts = ConcurrentHashMap<String, FailureBucket>()

    @Volatile
    private var currentPin: String = generatePin()

    private const val MAX_FAILURES_PER_WINDOW = 5
    private const val FAILURE_WINDOW_MS = 60_000L

    fun getPin(): String = currentPin

    fun regeneratePin(): String {
        val next = generatePin()
        currentPin = next
        return next
    }

    sealed class PairResult {
        data class Success(val device: PairedDevice) : PairResult()
        data class RateLimited(val retryAfterSeconds: Long) : PairResult()
        data object InvalidPin : PairResult()
    }

    fun pairWithPin(
        context: android.content.Context,
        submittedCredential: String,
        deviceName: String,
        clientIp: String
    ): PairResult {
        val now = System.currentTimeMillis()
        val ipKey = clientIp.ifBlank { "unknown" }

        synchronized(failedAttempts) {
            val bucket = failedAttempts[ipKey]
            if (bucket != null) {
                val elapsed = now - bucket.windowStartMs
                if (elapsed >= FAILURE_WINDOW_MS) {
                    failedAttempts.remove(ipKey)
                } else if (bucket.count >= MAX_FAILURES_PER_WINDOW) {
                    val retrySec = ((FAILURE_WINDOW_MS - elapsed) / 1000L).coerceAtLeast(1L)
                    return PairResult.RateLimited(retrySec)
                }
            }
        }

        val valid = if (ServerConfig.hasCustomPassword(context)) {
            ServerConfig.verifyCustomPassword(context, submittedCredential)
        } else {
            constantTimeEquals(submittedCredential.trim(), currentPin)
        }

        if (!valid) {
            synchronized(failedAttempts) {
                val existing = failedAttempts[ipKey]
                if (existing == null || now - existing.windowStartMs >= FAILURE_WINDOW_MS) {
                    failedAttempts[ipKey] = FailureBucket(1, now)
                } else {
                    existing.count++
                }
            }
            return PairResult.InvalidPin
        }

        failedAttempts.remove(ipKey)
        val token = generateRandomHex(32)
        val deviceId = generateRandomHex(8)
        val cleanName = deviceName.trim().ifBlank { "Web Browser" }.take(64)
        val device = PairedDevice(
            id = deviceId,
            token = token,
            deviceName = cleanName,
            ip = ipKey,
            createdAt = now,
            lastSeenAt = now
        )
        sessionsByToken[token] = device
        sessionsById[deviceId] = device
        return PairResult.Success(device)
    }

    fun validateToken(token: String?): PairedDevice? {
        if (token.isNullOrBlank()) return null
        val device = sessionsByToken[token.trim()] ?: return null
        device.lastSeenAt = System.currentTimeMillis()
        return device
    }

    fun revokeByToken(token: String?) {
        if (token.isNullOrBlank()) return
        val removed = sessionsByToken.remove(token.trim())
        if (removed != null) {
            sessionsById.remove(removed.id)
        }
    }

    fun revokeById(deviceId: String): Boolean {
        val removed = sessionsById.remove(deviceId) ?: return false
        sessionsByToken.remove(removed.token)
        return true
    }

    fun revokeAll() {
        sessionsByToken.clear()
        sessionsById.clear()
    }

    fun listDevices(): List<PairedDevice> =
        sessionsById.values.sortedByDescending { it.lastSeenAt }

    fun devicesToJson(): String {
        val arr = JSONArray()
        for (d in listDevices()) {
            arr.put(
                JSONObject().apply {
                    put("id", d.id)
                    put("deviceName", d.deviceName)
                    put("ip", d.ip)
                    put("createdAt", d.createdAt)
                    put("lastSeenAt", d.lastSeenAt)
                }
            )
        }
        return arr.toString()
    }

    private fun generatePin(): String {
        val n = 100_000 + random.nextInt(900_000)
        return n.toString()
    }

    private fun generateRandomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        val sb = StringBuilder(byteCount * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }
}
