package com.pagent.app.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object TaskScheduler {
    private fun pi(context: Context, id: Long): PendingIntent = PendingIntent.getBroadcast(
        context, (id and 0x7fffffff).toInt() + 100,
        Intent(context, TaskAlarmReceiver::class.java).putExtra("task_id", id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun schedule(context: Context, id: Long, atMillis: Long) {
        if (atMillis <= 0) return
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

    /** 开机或重装后把所有已设触发的任务重新挂上 */
    fun rescheduleAll(context: Context, db: com.pagent.app.core.storage.Db) {
        val now = System.currentTimeMillis()
        db.tasks().filter { it.triggerAt > 0 }.forEach { t ->
            val at = if (t.triggerAt > now) t.triggerAt else nextOccurrence(t.triggerAt, t.repeatRule, now)
            if (at > 0) {
                db.updateTask(t.id, triggerAt = at)
                schedule(context, t.id, at)
            }
        }
    }

    /** 计算下一次触发时间：daily 08:00 → 下一个该时刻；空/once → 0 */
    fun nextOccurrence(triggerAt: Long, repeatRule: String, now: Long = System.currentTimeMillis()): Long {
        if (repeatRule.isBlank() || repeatRule == "once") return 0L
        val hour: Int
        val minute: Int
        if (repeatRule == "daily") {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = triggerAt }
            hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
            minute = cal.get(java.util.Calendar.MINUTE)
        } else {
            val parts = repeatRule.replace("daily", "").trim().split(":")
            hour = parts.getOrNull(0)?.toIntOrNull() ?: return 0L
            minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
        }
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, hour)
            set(java.util.Calendar.MINUTE, minute)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= now) cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }
}
