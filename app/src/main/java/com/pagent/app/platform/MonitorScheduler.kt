package com.pagent.app.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/** 监控任务的闹钟排期：和普通任务分开，避免 PendingIntent 请求码撞车 */
object MonitorScheduler {

    private fun pi(context: Context, id: Long): PendingIntent = PendingIntent.getBroadcast(
        context, (id and 0x7fffffff).toInt() + 0x500000,
        Intent(context, MonitorAlarmReceiver::class.java).putExtra("monitor_id", id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun schedule(context: Context, id: Long, atMillis: Long) {
        if (atMillis <= 0 || id <= 0) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val p = pi(context, id)
        try {
            val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, p)
        } catch (e: Exception) {
            runCatching { am.set(AlarmManager.RTC_WAKEUP, atMillis, p) }
        }
    }

    fun cancel(context: Context, id: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pi(context, id))
    }

    /** 开机/升级后把所有启用中的监控重新挂上 */
    fun rescheduleAll(context: Context, db: com.pagent.app.core.storage.Db) {
        val now = System.currentTimeMillis()
        db.monitors().filter { it.active }.forEach { m ->
            val due = m.lastCheck + m.intervalMin * 60_000L
            val at = if (due > now) due else now + 10_000L
            runCatching { db.updateMonitor(m.id, state = "active") }
            schedule(context, m.id, at)
        }
    }
}
