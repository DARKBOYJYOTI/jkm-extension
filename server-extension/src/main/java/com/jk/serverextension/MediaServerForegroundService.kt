package com.jk.serverextension

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

class MediaServerForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "jk_media_server_channel"
        private const val NOTIFICATION_ID = 4108
        const val ACTION_START = "com.jk.serverextension.ACTION_START"
        const val ACTION_STOP = "com.jk.serverextension.ACTION_STOP"
        const val ACTION_REFRESH_NOTIFICATION = "com.jk.serverextension.ACTION_REFRESH"

        @Volatile
        private var engineInstance: MediaServerEngine? = null

        @Volatile
        private var mdnsInstance: MdnsResponder? = null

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

        fun startServer(context: Context) {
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
                nm?.cancelAll()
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
                    val mdns = MdnsResponder(applicationContext)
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
            nm?.cancelAll()
        } catch (_: Throwable) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        try { mdnsInstance?.stop() } catch (_: Throwable) {}
        mdnsInstance = null
        try { engineInstance?.stop() } catch (_: Throwable) {}
        engineInstance = null
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIFICATION_ID)
            nm?.cancelAll()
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
        val hasPass = ServerConfig.hasCustomPassword(applicationContext)
        val authLabel = if (hasPass) "Password protected" else "PIN: ${ServerSecurityManager.getPin()}"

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
            .setContentText("$localUrl  •  $authLabel")
            .setStyle(
                Notification.BigTextStyle()
                    .bigText("$localUrl\n$ipUrl  •  $authLabel")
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
