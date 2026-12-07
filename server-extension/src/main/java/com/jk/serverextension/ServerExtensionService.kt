package com.jk.serverextension

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Discovery marker service queried by JK Media Player (both JK Music & JK Videos). */
class ServerExtensionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
