package com.pagent.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.storage.Db

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { TaskScheduler.rescheduleAll(context, Db(context)) }
        runCatching { MonitorScheduler.rescheduleAll(context, Db(context)) }
        if (SettingsStore(context).alwaysOn) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, ProactiveService::class.java))
            }
        }
    }
}
