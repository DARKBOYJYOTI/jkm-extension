package com.jk.jkmextension

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val hostInstalled = isHostInstalled()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0D0E14"))
            setPadding(dp(24), dp(36), dp(24), dp(36))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161822"))
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.parseColor("#2A2D3E"))
            }
        }

        val title = TextView(this).apply {
            text = "JKM Extension"
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }

        val subtitle = TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME} • Extension API v1"
            setTextColor(Color.parseColor("#FA2D48"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(14))
        }

        val status = TextView(this).apply {
            text = if (hostInstalled) {
                "JK Media Player detected. Open JK Music → Search → Online, or manage this extension in Settings → Extensions."
            } else {
                "JK Media Player (com.jk.mediaplayer) was not detected on this device. Install JK Media Player first to use this extension."
            }
            setTextColor(Color.parseColor("#B5BACB"))
            textSize = 14f
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, 0, 0, dp(20))
        }

        val actionBtn = Button(this).apply {
            text = if (hostInstalled) "Open JK Music" else "Close"
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FA2D48"))
                cornerRadius = dp(14).toFloat()
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener {
                if (hostInstalled) {
                    val launch = packageManager.getLaunchIntentForPackage(HOST_PACKAGE)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                    }
                } else {
                    finish()
                }
            }
        }

        card.addView(title)
        card.addView(subtitle)
        card.addView(status)
        card.addView(actionBtn)
        root.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        setContentView(root)
    }

    private fun isHostInstalled(): Boolean {
        return try {
            packageManager.getPackageInfo(HOST_PACKAGE, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val HOST_PACKAGE = "com.jk.mediaplayer"
    }
}
