package com.jk.serverextension

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * Translucent permission & battery optimization helper launched by JK Media Player.
 */
class ServerPermissionActivity : Activity() {

    companion object {
        private const val REQ_CODE = 5102
        const val EXTRA_AUTO_START = "extra_auto_start"
        const val EXTRA_REQUEST_BATTERY_OPT = "extra_request_battery_opt"
    }

    @SuppressLint("BatteryLife")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent.getBooleanExtra(EXTRA_REQUEST_BATTERY_OPT, false)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                !MediaServerForegroundService.isBatteryOptimizationIgnored(applicationContext)
            ) {
                try {
                    val req = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(req)
                } catch (_: Throwable) {
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (_: Throwable) {
                    }
                }
            }
            finish()
            return
        }

        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_VIDEO)
            }
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }

        if (needed.isEmpty()) {
            if (intent.getBooleanExtra(EXTRA_AUTO_START, true) && ServerConfig.hasCustomPassword(applicationContext)) {
                MediaServerForegroundService.startServer(applicationContext)
            }
            finish()
        } else {
            requestPermissions(needed.toTypedArray(), REQ_CODE)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CODE &&
            MediaLibraryRepository.hasMediaPermissions(applicationContext) &&
            intent.getBooleanExtra(EXTRA_AUTO_START, true) &&
            ServerConfig.hasCustomPassword(applicationContext)
        ) {
            MediaServerForegroundService.startServer(applicationContext)
        }
        finish()
    }
}
