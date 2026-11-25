package com.pagent.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.Executors

class TaskAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("task_id", -1L)
        if (id <= 0) return
        val pending = goAsync()
        Executors.newSingleThreadExecutor().execute {
            try {
                TaskRunner.run(context.applicationContext, id)
            } catch (e: Exception) {
                Notifications.postAlert(context, "任务执行失败", e.message ?: "未知错误", 4000 + id.toInt())
            } finally {
                pending.finish()
            }
        }
    }
}
