package com.jk.jkmextension

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Lightweight manifest-advertised discovery service for JK Media Player.
 * Actual queries and stream resolution execute through [JkmExtensionProvider].
 */
class JkmExtensionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
