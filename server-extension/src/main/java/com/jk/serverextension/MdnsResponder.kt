package com.jk.serverextension

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/**
 * Lightweight zero-dependency mDNS (RFC 6762) responder for `jkmedia.local`
 * plus Android NsdManager `_http._tcp` service broadcast.
 *
 * Allows desktop browsers (Windows 10/11, macOS, Linux) and mobile devices on the same Wi-Fi
 * to open `http://jkmedia.local:<port>` without tracking changing DHCP IP addresses.
 */
class MdnsResponder(
    private val context: Context,
    private val hostLabel: String = "jkmedia"
) {
    companion object {
        private const val MDNS_GROUP = "224.0.0.251"
        private const val MDNS_PORT = 5353
        private const val TYPE_A = 1
        private const val TYPE_ANY = 255
        private const val CLASS_IN = 1
    }

    val hostname: String = "$hostLabel.local"

    @Volatile private var running = false
    private var workerThread: Thread? = null
    private var socket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null

    fun start(port: Int) {
        if (running) return
        running = true
        acquireMulticastLock()
        registerNsdService(port)

        workerThread = Thread({
            try {
                val group = InetAddress.getByName(MDNS_GROUP)
                val sock = MulticastSocket(MDNS_PORT).apply {
                    reuseAddress = true
                    timeToLive = 255
                    soTimeout = 1500
                    joinGroup(group)
                }
                socket = sock

                // Send unsolicited announcement so LAN resolvers cache jkmedia.local immediately
                sendARecordResponse(sock, group, ttlSeconds = 120)

                val buf = ByteArray(1500)
                while (running) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        if (isQueryForOurHost(packet.data, packet.length)) {
                            sendARecordResponse(sock, group, ttlSeconds = 120)
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        // Normal poll timeout so stop() exits promptly
                    } catch (_: Throwable) {
                        if (!running) break
                    }
                }
            } catch (_: Throwable) {
            } finally {
                closeSocket()
            }
        }, "JK-mDNS-Responder").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            val sock = socket
            if (sock != null && !sock.isClosed) {
                val group = InetAddress.getByName(MDNS_GROUP)
                // RFC 6762 goodbye packet (TTL = 0)
                sendARecordResponse(sock, group, ttlSeconds = 0)
            }
        } catch (_: Throwable) {
        }
        closeSocket()
        try {
            workerThread?.interrupt()
        } catch (_: Throwable) {
        }
        workerThread = null
        unregisterNsdService()
        releaseMulticastLock()
    }

    private fun closeSocket() {
        try {
            socket?.close()
        } catch (_: Throwable) {
        }
        socket = null
    }

    private fun acquireMulticastLock() {
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("jk_media_mdns_lock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Throwable) {
        }
        multicastLock = null
    }

    private fun registerNsdService(port: Int) {
        try {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            val info = NsdServiceInfo().apply {
                serviceName = "JK Media Server"
                serviceType = "_http._tcp."
                setPort(port)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            nsdManager = mgr
            nsdListener = listener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Throwable) {
        }
    }

    private fun unregisterNsdService() {
        try {
            val listener = nsdListener
            if (listener != null) {
                nsdManager?.unregisterService(listener)
            }
        } catch (_: Throwable) {
        }
        nsdListener = null
        nsdManager = null
    }

    private fun isQueryForOurHost(data: ByteArray, length: Int): Boolean {
        if (length < 12) return false
        val flags = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        val isResponse = (flags and 0x8000) != 0
        if (isResponse) return false
        val qdCount = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
        if (qdCount <= 0) return false

        var offset = 12
        for (q in 0 until qdCount) {
            val nameResult = readDnsName(data, length, offset) ?: return false
            val qName = nameResult.first.lowercase()
            offset = nameResult.second
            if (offset + 4 > length) return false
            val qType = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
            offset += 4
            if (qName == hostname.lowercase() && (qType == TYPE_A || qType == TYPE_ANY)) {
                return true
            }
        }
        return false
    }

    private fun readDnsName(data: ByteArray, length: Int, startOffset: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var offset = startOffset
        var jumped = false
        var endOffset = startOffset
        var guard = 0
        while (offset < length && guard++ < 64) {
            val len = data[offset].toInt() and 0xFF
            if (len == 0) {
                if (!jumped) endOffset = offset + 1
                return sb.toString() to endOffset
            }
            if ((len and 0xC0) == 0xC0) {
                if (offset + 1 >= length) return null
                val ptr = ((len and 0x3F) shl 8) or (data[offset + 1].toInt() and 0xFF)
                if (!jumped) endOffset = offset + 2
                jumped = true
                offset = ptr
            } else {
                offset++
                if (offset + len > length) return null
                if (sb.isNotEmpty()) sb.append('.')
                sb.append(String(data, offset, len, Charsets.UTF_8))
                offset += len
            }
        }
        return null
    }

    private fun sendARecordResponse(sock: MulticastSocket, group: InetAddress, ttlSeconds: Int) {
        val ipv4 = resolveActiveIpv4Bytes() ?: return
        val out = ByteArrayOutputStream(96)
        // Header: ID=0, Flags=0x8400 (Response + Authoritative), QD=0, AN=1, NS=0, AR=0
        out.write(0x00); out.write(0x00)
        out.write(0x84); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x01)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)

        // Answer Name: jkmedia.local
        for (label in hostname.split('.')) {
            val b = label.toByteArray(Charsets.UTF_8)
            out.write(b.size)
            out.write(b)
        }
        out.write(0x00)

        // Type A (1), Class IN + Cache Flush (0x8001)
        out.write(0x00); out.write(TYPE_A)
        out.write(0x80); out.write(CLASS_IN)

        // TTL (4 bytes)
        out.write((ttlSeconds ushr 24) and 0xFF)
        out.write((ttlSeconds ushr 16) and 0xFF)
        out.write((ttlSeconds ushr 8) and 0xFF)
        out.write(ttlSeconds and 0xFF)

        // RDLENGTH = 4, RDATA = IPv4 bytes
        out.write(0x00); out.write(0x04)
        out.write(ipv4)

        val payload = out.toByteArray()
        val packet = DatagramPacket(payload, payload.size, group, MDNS_PORT)
        sock.send(packet)
    }

    private fun resolveActiveIpv4Bytes(): ByteArray? {
        try {
            val ip = MediaServerEngine.getLocalIpAddress()
            if (ip != "127.0.0.1") {
                val addr = InetAddress.getByName(ip)
                if (addr is Inet4Address) return addr.address
            }
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) return a.address
                }
            }
        } catch (_: Throwable) {
        }
        return null
    }
}
