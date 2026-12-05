package com.pagent.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class TaskAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("task_id", -1L)
        if (id <= 0) return
        // 交给统一队列：用户消息可抢占，优先级高的任务先跑
        TaskRunner.enqueue(context.applicationContext, id)
    }
}
