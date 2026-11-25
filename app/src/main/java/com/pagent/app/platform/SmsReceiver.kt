package com.pagent.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val svc = Intent(context, ProactiveService::class.java).setAction(ProactiveService.ACTION_CHECK_NOW)
        runCatching { ContextCompat.startForegroundService(context, svc) }
    }
}
