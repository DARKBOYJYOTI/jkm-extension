package com.jk.serverextension

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

class MediaServerForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "jk_media_server_channel"
        private const val SECURITY_CHANNEL_ID = "jk_media_server_security_channel"
        private const val NOTIFICATION_ID = 4108
        private const val SECURITY_NOTIFICATION_ID = 4109
        const val ACTION_START = "com.jk.serverextension.ACTION_START"
        const val ACTION_STOP = "com.jk.serverextension.ACTION_STOP"
        const val ACTION_REFRESH_NOTIFICATION = "com.jk.serverextension.ACTION_REFRESH"

        @Volatile
        private var engineInstance: MediaServerEngine? = null

        @Volatile
        private var mdnsInstance: MdnsResponder? = null

        @Volatile
        private var wakeLock: PowerManager.WakeLock? = null

        @Volatile
        private var wifiLock: WifiManager.WifiLock? = null

        val isRunning: Boolean
            get() = engineInstance?.isRunning == true

        fun getUrl(context: Context): String {
            val port = engineInstance?.activePort ?: ServerConfig.getPort(context)
            return "http://${MediaServerEngine.getLocalIpAddress()}:$port"
        }

        fun getLocalUrl(context: Context): String {
            val port = engineInstance?.activePort ?: ServerConfig.getPort(context)
            return "http://${ServerConfig.MDNS_HOST}:$port"
        }

        fun getActivePort(context: Context): Int =
            engineInstance?.activePort ?: ServerConfig.getPort(context)

        fun isBatteryOptimizationIgnored(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
            return try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            } catch (_: Throwable) {
                false
            }
        }

        fun startServer(context: Context) {
            ServerSecurityManager.resetThreatCounters()
            val intent = Intent(context, MediaServerForegroundService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopServer(context: Context) {
            releaseLocks()
            try {
                mdnsInstance?.stop()
                mdnsInstance = null
            } catch (_: Throwable) {
            }
            try {
                engineInstance?.stop()
                engineInstance = null
            } catch (_: Throwable) {
            }
            try {
                val nm = context.getSystemService(NotificationManager::class.java)
                nm?.cancel(NOTIFICATION_ID)
            } catch (_: Throwable) {
            }
            try {
                val stopIntent = Intent(context, MediaServerForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                context.stopService(stopIntent)
            } catch (_: Throwable) {
            }
        }

        fun notifySecurityWarning(context: Context, clientIp: String) {
            try {
                val appCtx = context.applicationContext
                ensureSecurityChannel(appCtx)
                val nm = appCtx.getSystemService(NotificationManager::class.java) ?: return
                val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Notification.Builder(appCtx, SECURITY_CHANNEL_ID)
                } else {
                    @Suppress("DEPRECATION")
                    Notification.Builder(appCtx)
                }
                val ipLabel = clientIp.ifBlank { "a device on your network" }
                val msg = "Blocked repeated login attempts from $ipLabel. Your server is still protected; if this continues, Media Server will pause automatically."
                val notif = builder
                    .setSmallIcon(R.drawable.ic_extension_foreground)
                    .setContentTitle("Unusual login activity on Media Server")
                    .setContentText("Blocked repeated attempts from $ipLabel")
                    .setStyle(Notification.BigTextStyle().bigText(msg))
                    .setAutoCancel(true)
                    .build()
                nm.notify(SECURITY_NOTIFICATION_ID, notif)
            } catch (_: Throwable) {
            }
        }

        fun stopServerForSecurity(context: Context, clientIp: String) {
            val appCtx = context.applicationContext
            stopServer(appCtx)
            try {
                ensureSecurityChannel(appCtx)
                val nm = appCtx.getSystemService(NotificationManager::class.java) ?: return
                val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Notification.Builder(appCtx, SECURITY_CHANNEL_ID)
                } else {
                    @Suppress("DEPRECATION")
                    Notification.Builder(appCtx)
                }
                val ipLabel = clientIp.ifBlank { "a device on your network" }
                val msg = "Repeated unauthorized attempts continued from $ipLabel, so Media Server was paused automatically for safety. You can turn it back on anytime in Settings."
                val notif = builder
                    .setSmallIcon(R.drawable.ic_extension_foreground)
                    .setContentTitle("Media Server paused for safety")
                    .setContentText("Auto-paused due to repeated attempts from $ipLabel")
                    .setStyle(Notification.BigTextStyle().bigText(msg))
                    .setAutoCancel(true)
                    .build()
                nm.notify(SECURITY_NOTIFICATION_ID, notif)
            } catch (_: Throwable) {
            }
        }

        private fun ensureSecurityChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                val channel = NotificationChannel(
                    SECURITY_CHANNEL_ID,
                    "Media Server Security",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Alerts when repeated unauthorized login attempts are blocked."
                    setShowBadge(true)
                }
                nm.createNotificationChannel(channel)
            }
        }

        fun refreshNotification(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, MediaServerForegroundService::class.java).apply {
                action = ACTION_REFRESH_NOTIFICATION
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }

        @SuppressLint("WakelockTimeout")
        private fun acquireLocks(context: Context) {
            try {
                if (wakeLock == null) {
                    val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    wakeLock = pm?.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "JKMediaServer::BackgroundWakeLock"
                    )?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (wakeLock?.isHeld != true) {
                    wakeLock?.acquire()
                }
            } catch (_: Throwable) {
            }
            try {
                if (wifiLock == null) {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm?.createWifiLock(mode, "JKMediaServer::WifiLock")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiLock?.isHeld != true) {
                    wifiLock?.acquire()
                }
            } catch (_: Throwable) {
            }
        }

        private fun releaseLocks() {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            } catch (_: Throwable) {
            }
            wakeLock = null
            try {
                if (wifiLock?.isHeld == true) {
                    wifiLock?.release()
                }
            } catch (_: Throwable) {
            }
            wifiLock = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEngineAndSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_NOTIFICATION -> {
                if (isRunning) {
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(NOTIFICATION_ID, buildNotification())
                } else {
                    stopEngineAndSelf()
                }
                return START_STICKY
            }
            else -> {
                ensureChannel()
                val notification = buildNotification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                acquireLocks(applicationContext)
                val port = ServerConfig.getPort(applicationContext)
                if (engineInstance == null || engineInstance?.isRunning != true) {
                    val engine = MediaServerEngine(applicationContext)
                    try {
                        engine.start(port)
                        engineInstance = engine
                    } catch (_: Throwable) {
                        stopEngineAndSelf()
                        return START_NOT_STICKY
                    }
                }
                if (mdnsInstance == null) {
                    val mdns = MdnsResponder(applicationContext, hostLabel = "jkm")
                    mdns.start(port)
                    mdnsInstance = mdns
                }
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIFICATION_ID, buildNotification())
                return START_STICKY
            }
        }
    }

    private fun stopEngineAndSelf() {
        releaseLocks()
        try {
            mdnsInstance?.stop()
        } catch (_: Throwable) {
        }
        mdnsInstance = null
        try {
            engineInstance?.stop()
        } catch (_: Throwable) {
        }
        engineInstance = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIFICATION_ID)
        } catch (_: Throwable) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        releaseLocks()
        try { mdnsInstance?.stop() } catch (_: Throwable) {}
        mdnsInstance = null
        try { engineInstance?.stop() } catch (_: Throwable) {}
        engineInstance = null
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIFICATION_ID)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JK Media Server",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while JK Media Server is streaming on local Wi-Fi."
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val localUrl = getLocalUrl(applicationContext)
        val ipUrl = getUrl(applicationContext)

        val stopIntent = Intent(this, MediaServerForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setSmallIcon(R.drawable.ic_extension_foreground)
            .setContentTitle("JK Media Server Active")
            .setContentText("$localUrl  •  Password protected")
            .setStyle(
                Notification.BigTextStyle()
                    .bigText("$localUrl\n$ipUrl  •  Password protected")
            )
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Stop Server",
                    stopPending
                ).build()
            )
            .build()
    }
}
