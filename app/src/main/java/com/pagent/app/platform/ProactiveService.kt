package com.pagent.app.platform

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.pagent.app.core.SettingsStore

class ProactiveService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var lastPost = 0L

    private val tick = object : Runnable {
        override fun run() {
            runCatching {
                val summary = ProactiveEngine.check(this@ProactiveService)
                if (summary != null && System.currentTimeMillis() - lastPost > 20 * 60 * 1000) {
                    lastPost = System.currentTimeMillis()
                    Notifications.postAlert(this@ProactiveService, "有新的情况需要你看一眼", summary)
                }
            }
            val interval = SettingsStore(this@ProactiveService).alwaysOnInterval.coerceAtLeast(5) * 60 * 1000L
            if (running) handler.postDelayed(this, interval)
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForeground(1001, Notifications.serviceNotification(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) {
            running = true
            val settings = SettingsStore(this)
            // 首次启动只记录水位，不回补历史
            if (settings.watermark("sms") == 0L) settings.setWatermark("sms", System.currentTimeMillis())
            handler.postDelayed(tick, 3000)
        }
        if (intent?.action == ACTION_CHECK_NOW) {
            handler.post { runCatching { ProactiveEngine.check(this)?.let { Notifications.postAlert(this, "新情况", it) } } }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_CHECK_NOW = "com.pagent.app.CHECK_NOW"
    }
}
