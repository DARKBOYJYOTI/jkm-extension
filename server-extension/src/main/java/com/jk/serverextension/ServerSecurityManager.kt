package com.jk.serverextension

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Security & session manager for JK Media Server:
 * - Salted SHA-256 constant-time Server Password authentication.
 * - Per-IP progressive brute-force / dictionary attack rate limiter (5 failed attempts -> 2m / 5m / 15m lockout).
 * - Unauthenticated request flood / scan protection (anti-DDoS on login & rejected traffic only;
 *   never throttles authenticated browsing).
 * - Calm security notification on first block + automatic server pause if repeated attempts continue.
 * - 256-bit random Bearer / HttpOnly-cookie session tokens per paired client.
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
        var windowStartMs: Long,
        var lockoutUntilMs: Long = 0L,
        var lockoutStrikes: Int = 0,
        var blockedWhileLockedCount: Int = 0
    )

    private data class UnauthBurstBucket(
        var count: Int,
        var windowStartMs: Long,
        var blockUntilMs: Long = 0L,
        var floodStrikes: Int = 0
    )

    private val random = SecureRandom()
    private val sessionsByToken = ConcurrentHashMap<String, PairedDevice>()
    private val sessionsById = ConcurrentHashMap<String, PairedDevice>()
    private val failedAttempts = ConcurrentHashMap<String, FailureBucket>()
    private val unauthBursts = ConcurrentHashMap<String, UnauthBurstBucket>()

    private val globalLock = Any()
    private var globalFailedWindowStartMs = 0L
    private var globalFailedCount = 0
    private var lastWarningNotifAtMs = 0L
    private var warningAlreadySent = false
    private var autoShutdownTriggered = false

    private const val MAX_FAILURES_PER_WINDOW = 5
    private const val FAILURE_WINDOW_MS = 120_000L          // 2 min failure window
    private const val UNAUTH_BURST_WINDOW_MS = 10_000L      // 10s unauthenticated flood window
    private const val MAX_UNAUTH_PER_10S = 25               // >25 unauth/login hits in 10s = flood
    private const val UNAUTH_FLOOD_BLOCK_MS = 60_000L       // 60s flood block
    private const val WARNING_DEBOUNCE_MS = 60_000L
    private const val AUTO_STOP_LOCKED_HITS = 8             // Continued hits while locked out
    private const val AUTO_STOP_GLOBAL_FAILS = 20           // Distributed LAN dictionary attack

    sealed class PairResult {
        data class Success(val device: PairedDevice) : PairResult()
        data class RateLimited(val retryAfterSeconds: Long, val serverPaused: Boolean = false) : PairResult()
        data object InvalidPassword : PairResult()
    }

    data class FloodCheckResult(
        val blocked: Boolean,
        val retryAfterSeconds: Long = 0L
    )

    fun resetThreatCounters() {
        synchronized(failedAttempts) { failedAttempts.clear() }
        synchronized(unauthBursts) { unauthBursts.clear() }
        synchronized(globalLock) {
            globalFailedWindowStartMs = 0L
            globalFailedCount = 0
            lastWarningNotifAtMs = 0L
            warningAlreadySent = false
            autoShutdownTriggered = false
        }
    }

    /**
     * Checks & records unauthenticated/rejected traffic per IP (anti-DDoS / scanner guard).
     * Never called for authenticated sessions.
     */
    fun checkUnauthenticatedFlood(context: Context, clientIp: String): FloodCheckResult {
        val now = System.currentTimeMillis()
        val ipKey = clientIp.ifBlank { "unknown" }
        var triggerWarn = false
        var triggerShutdown = false
        var retrySec = 0L

        synchronized(unauthBursts) {
            val bucket = unauthBursts[ipKey]
            if (bucket != null && bucket.blockUntilMs > now) {
                bucket.count++
                retrySec = ((bucket.blockUntilMs - now) / 1000L).coerceAtLeast(1L)
                // Continued hammering while already blocked -> auto-pause server
                if (bucket.count >= MAX_UNAUTH_PER_10S + 15) {
                    triggerShutdown = true
                }
                return@synchronized
            }

            if (bucket == null || now - bucket.windowStartMs >= UNAUTH_BURST_WINDOW_MS) {
                val prevStrikes = bucket?.floodStrikes ?: 0
                unauthBursts[ipKey] = UnauthBurstBucket(
                    count = 1,
                    windowStartMs = now,
                    blockUntilMs = 0L,
                    floodStrikes = prevStrikes
                )
            } else {
                bucket.count++
                if (bucket.count > MAX_UNAUTH_PER_10S) {
                    bucket.floodStrikes++
                    bucket.blockUntilMs = now + UNAUTH_FLOOD_BLOCK_MS
                    retrySec = (UNAUTH_FLOOD_BLOCK_MS / 1000L)
                    if (bucket.floodStrikes >= 2) {
                        triggerShutdown = true
                    } else {
                        triggerWarn = true
                    }
                }
            }
        }

        if (triggerShutdown) {
            triggerAutoShutdownOnce(context, ipKey)
        } else if (triggerWarn) {
            triggerWarningOnce(context, ipKey)
        }
        return FloodCheckResult(blocked = retrySec > 0L, retryAfterSeconds = retrySec)
    }

    fun pairWithPassword(
        context: Context,
        submittedPassword: String,
        deviceName: String,
        clientIp: String
    ): PairResult {
        val now = System.currentTimeMillis()
        val ipKey = clientIp.ifBlank { "unknown" }
        var triggerWarn = false
        var triggerShutdown = false

        synchronized(failedAttempts) {
            val bucket = failedAttempts[ipKey]
            if (bucket != null) {
                if (bucket.lockoutUntilMs > now) {
                    bucket.blockedWhileLockedCount++
                    val retrySec = ((bucket.lockoutUntilMs - now) / 1000L).coerceAtLeast(1L)
                    if (bucket.blockedWhileLockedCount >= AUTO_STOP_LOCKED_HITS || bucket.lockoutStrikes >= 2) {
                        triggerShutdown = true
                    }
                    if (triggerShutdown) {
                        triggerAutoShutdownOnce(context, ipKey)
                        return PairResult.RateLimited(retrySec, serverPaused = true)
                    }
                    return PairResult.RateLimited(retrySec, serverPaused = false)
                }
                if (now - bucket.windowStartMs >= FAILURE_WINDOW_MS && bucket.lockoutUntilMs == 0L) {
                    bucket.count = 0
                    bucket.windowStartMs = now
                }
            }
        }

        val valid = ServerConfig.hasCustomPassword(context) &&
            ServerConfig.verifyCustomPassword(context, submittedPassword)

        if (!valid) {
            var retrySec = 0L
            synchronized(failedAttempts) {
                val existing = failedAttempts[ipKey]
                val bucket = if (existing == null) {
                    FailureBucket(1, now).also { failedAttempts[ipKey] = it }
                } else {
                    if (now - existing.windowStartMs >= FAILURE_WINDOW_MS && existing.lockoutUntilMs <= now) {
                        existing.count = 1
                        existing.windowStartMs = now
                        existing.lockoutUntilMs = 0L
                        existing.blockedWhileLockedCount = 0
                    } else {
                        existing.count++
                    }
                    existing
                }

                if (bucket.count >= MAX_FAILURES_PER_WINDOW) {
                    bucket.lockoutStrikes++
                    val lockDurationMs = when (bucket.lockoutStrikes) {
                        1 -> 120_000L   // 2 min
                        2 -> 300_000L   // 5 min
                        else -> 900_000L // 15 min
                    }
                    bucket.lockoutUntilMs = now + lockDurationMs
                    bucket.count = 0
                    bucket.windowStartMs = now
                    bucket.blockedWhileLockedCount = 0
                    retrySec = (lockDurationMs / 1000L).coerceAtLeast(1L)
                    if (bucket.lockoutStrikes >= 2) {
                        triggerShutdown = true
                    } else {
                        triggerWarn = true
                    }
                }
            }

            synchronized(globalLock) {
                if (now - globalFailedWindowStartMs >= FAILURE_WINDOW_MS) {
                    globalFailedWindowStartMs = now
                    globalFailedCount = 1
                } else {
                    globalFailedCount++
                    if (globalFailedCount >= AUTO_STOP_GLOBAL_FAILS) {
                        triggerShutdown = true
                    }
                }
            }

            if (triggerShutdown) {
                triggerAutoShutdownOnce(context, ipKey)
                return PairResult.RateLimited(retrySec.coerceAtLeast(120L), serverPaused = true)
            }
            if (triggerWarn) {
                triggerWarningOnce(context, ipKey)
                return PairResult.RateLimited(retrySec.coerceAtLeast(120L), serverPaused = false)
            }
            return PairResult.InvalidPassword
        }

        synchronized(failedAttempts) {
            failedAttempts.remove(ipKey)
        }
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

    private fun triggerWarningOnce(context: Context, clientIp: String) {
        val now = System.currentTimeMillis()
        val shouldNotify = synchronized(globalLock) {
            if (autoShutdownTriggered) false
            else if (warningAlreadySent && now - lastWarningNotifAtMs < WARNING_DEBOUNCE_MS) false
            else {
                warningAlreadySent = true
                lastWarningNotifAtMs = now
                true
            }
        }
        if (shouldNotify) {
            MediaServerForegroundService.notifySecurityWarning(context.applicationContext, clientIp)
        }
    }

    private fun triggerAutoShutdownOnce(context: Context, clientIp: String) {
        val shouldStop = synchronized(globalLock) {
            if (autoShutdownTriggered) false
            else {
                autoShutdownTriggered = true
                true
            }
        }
        if (shouldStop) {
            MediaServerForegroundService.stopServerForSecurity(context.applicationContext, clientIp)
        }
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

    private fun generateRandomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        val sb = StringBuilder(byteCount * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
