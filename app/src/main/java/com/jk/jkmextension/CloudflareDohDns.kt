package com.jk.jkmextension

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * IPv4-first Cloudflare DNS-over-HTTPS (1.1.1.1 / 1.0.0.1) resolver with TTL cache and automatic
 * fallback to IPv4-prioritized system DNS.
 *
 * Eliminates Airtel 5G / dual-stack cellular IPv6-vs-IPv4 mismatches (HTTP 403 on IP-locked
 * googlevideo.com URLs) and ISP DNS throttling/hijacking, while still working on IPv6-only
 * networks or networks that block 1.1.1.1.
 */
object CloudflareDohDns : Dns {

    private const val DOH_HOST = "cloudflare-dns.com"
    private const val DOH_ENDPOINT = "https://$DOH_HOST/dns-query"
    private const val MIN_TTL_MS = 60_000L
    private const val MAX_TTL_MS = 600_000L

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    private val bootstrapDns = Dns { host ->
        if (host.equals(DOH_HOST, ignoreCase = true)) {
            listOf(
                InetAddress.getByAddress(host, byteArrayOf(1, 1, 1, 1)),
                InetAddress.getByAddress(host, byteArrayOf(1, 0, 0, 1))
            )
        } else {
            Dns.SYSTEM.lookup(host)
        }
    }

    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(bootstrapDns)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.trim().lowercase()
        if (host.isEmpty() || host == "localhost" || isLiteralIp(host)) {
            return Dns.SYSTEM.lookup(hostname)
        }

        val now = System.currentTimeMillis()
        cache[host]?.takeIf { it.expiresAtMs > now && it.addresses.isNotEmpty() }?.let {
            return it.addresses
        }

        // 1. Prefer IPv4 (A) via Cloudflare DoH so signed stream URLs bind to stable IPv4.
        val ipv4 = queryDoh(host, "A")
        if (ipv4 != null && ipv4.first.isNotEmpty()) {
            cache[host] = CacheEntry(ipv4.first, now + ipv4.second)
            return ipv4.first
        }

        // 2. Fall back to IPv6 (AAAA) via Cloudflare DoH for IPv6-only hosts.
        val ipv6 = queryDoh(host, "AAAA")
        if (ipv6 != null && ipv6.first.isNotEmpty()) {
            cache[host] = CacheEntry(ipv6.first, now + ipv6.second)
            return ipv6.first
        }

        // 3. Final fallback: system DNS sorted with IPv4 first (handles networks blocking 1.1.1.1).
        val sys = Dns.SYSTEM.lookup(hostname)
        val sorted = sys.sortedBy { addr ->
            when (addr) {
                is Inet4Address -> 0
                is Inet6Address -> 1
                else -> 2
            }
        }
        if (sorted.isNotEmpty()) {
            cache[host] = CacheEntry(sorted, now + MIN_TTL_MS)
        }
        return sorted
    }

    private fun queryDoh(host: String, type: String): Pair<List<InetAddress>, Long>? {
        return try {
            val encoded = URLEncoder.encode(host, "UTF-8")
            val req = Request.Builder()
                .url("$DOH_ENDPOINT?name=$encoded&type=$type")
                .header("Accept", "application/dns-json")
                .get()
                .build()
            dohClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return null
                val json = JSONObject(body)
                if (json.optInt("Status", -1) != 0) return null
                val answers = json.optJSONArray("Answer") ?: return null
                val wantedType = if (type == "A") 1 else 28
                val addrs = ArrayList<InetAddress>(answers.length())
                var minTtlSec = 300L
                for (i in 0 until answers.length()) {
                    val ans = answers.optJSONObject(i) ?: continue
                    if (ans.optInt("type", -1) != wantedType) continue
                    val data = ans.optString("data", "").trim()
                    if (data.isEmpty()) continue
                    val ttl = ans.optLong("TTL", 300L)
                    if (ttl in 1L until minTtlSec) minTtlSec = ttl
                    try {
                        val raw = InetAddress.getByName(data)
                        addrs.add(InetAddress.getByAddress(host, raw.address))
                    } catch (_: Throwable) {
                    }
                }
                if (addrs.isEmpty()) null
                else addrs to (minTtlSec * 1000L).coerceIn(MIN_TTL_MS, MAX_TTL_MS)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun isLiteralIp(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { p ->
            val n = p.toIntOrNull()
            n != null && n in 0..255
        }
    }
}
