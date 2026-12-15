package com.pagent.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class MonitorAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("monitor_id", -1L)
        if (id <= 0) return
        val app = context.applicationContext
        // 取数是网络 IO，不能在广播主线程里做
        Thread({ runCatching { MonitorEngine.onAlarm(app, id) } }, "monitor-$id").apply { isDaemon = true }.start()
    }
}
