package com.pagent.app.platform

import android.app.Notification
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import com.pagent.app.core.storage.Db

class NotificationRelayService : NotificationListenerService() {
    private val lastWake = HashMap<String, Long>()

    /** 通知到达即唤醒检查（always-on：平时睡着、有事才醒），同一包名 60s 内只唤醒一次 */
    private fun wakeProactive(pkg: String) {
        val now = System.currentTimeMillis()
        val prev = lastWake[pkg] ?: 0L
        if (now - prev < 60_000L) return
        lastWake[pkg] = now
        runCatching {
            ContextCompat.startForegroundService(
                applicationContext,
                Intent(applicationContext, ProactiveService::class.java).setAction(ProactiveService.ACTION_CHECK_NOW)
            )
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        val extras = n.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        try {
            Db(applicationContext).addNotification(n.packageName, title, text)
            wakeProactive(n.packageName)
        } catch (e: Exception) {
            // 忽略存储失败
        }
    }
}
