package com.pagent.app.platform

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.agent.AgentQueue

class ProactiveService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var lastPost = 0L

    private val tick = object : Runnable {
        override fun run() {
            val app = this@ProactiveService.applicationContext
            // 到点的任务全部入队，按优先级排队执行，不再同步阻塞常驻循环
            runCatching {
                val now = System.currentTimeMillis()
                com.pagent.app.core.storage.Db(app).dueTasks(now).forEach { t ->
                    TaskRunner.enqueue(app, t.id)
                }
            }
            AgentQueue.submit(AgentQueue.Pri.PROACTIVE, "主动检查（短信/邮件/日程/闹钟）", "proactive-tick") { checkpoint ->
                if (checkpoint()) return@submit
                runCatching {
                    val summary = ProactiveEngine.check(app)
                    if (summary != null && System.currentTimeMillis() - lastPost > 20 * 60 * 1000) {
                        lastPost = System.currentTimeMillis()
                        Notifications.postAlert(app, "有新的情况需要你看一眼", summary)
                    }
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
            // 事件唤醒：立即入队检查，和定时 tick 共用 dedupKey，短时间内多次触发只跑一次
            val app = applicationContext
            AgentQueue.submit(AgentQueue.Pri.PROACTIVE, "事件唤醒检查", "proactive-tick") { checkpoint ->
                if (checkpoint()) return@submit
                runCatching { ProactiveEngine.check(app)?.let { Notifications.postAlert(app, "新情况", it) } }
            }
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
