package com.jk.serverextension

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle

/**
 * Translucent permission helper launched by JK Media Player when the user enables
 * JK Media Server for the first time and grants media + notification permissions.
 */
class ServerPermissionActivity : Activity() {

    companion object {
        private const val REQ_CODE = 5102
        const val EXTRA_AUTO_START = "extra_auto_start"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            if (intent.getBooleanExtra(EXTRA_AUTO_START, true)) {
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
            intent.getBooleanExtra(EXTRA_AUTO_START, true)
        ) {
            MediaServerForegroundService.startServer(applicationContext)
        }
        finish()
    }
}
