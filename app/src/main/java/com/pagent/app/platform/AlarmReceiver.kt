package com.pagent.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pagent.app.core.storage.Db

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra("label") ?: "闹钟"
        val id = intent.getLongExtra("id", 0L)
        val hour = intent.getIntExtra("hour", 7)
        val minute = intent.getIntExtra("minute", 0)
        Notifications.postAlert(context, "闹钟：$label", "现在是 ${"%02d:%02d".format(hour, minute)}", 3000 + id.toInt())
        // 明日同一时间继续
        PlatformTools.scheduleAlarm(context, id, hour, minute, label)
        runCatching { Db(context).setAlarmEnabled(id, true) }
    }
}
