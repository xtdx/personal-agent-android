package com.pagent.app.platform

import android.app.AlarmManager
import android.content.Context
import android.provider.Telephony
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.agent.Prompts
import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.storage.Db
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ProactiveEngine {

    fun check(context: Context): String? {
        val settings = SettingsStore(context)
        val db = Db(context)
        val lines = mutableListOf<String>()
        val now = System.currentTimeMillis()

        // 1. 新短信（有权限读库；无权限则用通知监听兜底）
        val lastSms = settings.watermark("sms")
        if (lastSms > 0) {
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_SMS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) {
                runCatching {
                    val c = context.contentResolver.query(
                        Telephony.Sms.Inbox.CONTENT_URI,
                        arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
                        Telephony.Sms.DATE.toString() + ">?", arrayOf(lastSms.toString()), Telephony.Sms.DATE.toString() + " ASC"
                    )
                    c?.use {
                        var i = 0
                        while (it.moveToNext() && i < 5) {
                            lines.add("新短信 " + it.getString(0) + "：" + (it.getString(1)?.take(60) ?: ""))
                            i++
                        }
                    }
                }
            } else {
                runCatching {
                    db.notificationsSince(lastSms, 6).filter { PlatformTools.isSmsPackage(it.first) }
                        .take(3).forEach { lines.add("新短信（通知） " + it.second + "：" + it.third.take(60)) }
                }
            }
        }
        settings.setWatermark("sms", now)

        // 2. 未读邮件（最多每 30 分钟查一次，避免频繁 IMAP）
        val cfgMail = settings.mailConfig()
        if (cfgMail != null && now - settings.watermark("mail") > 30 * 60 * 1000) {
            val unseen = PlatformTools.mailUnseen(cfgMail, 5)
            if (!unseen.contains("没有未读") && !unseen.contains("失败") && !unseen.contains("未配置")) {
                lines.add("未读邮件：\n$unseen")
            }
            settings.setWatermark("mail", now)
        }

        // 3. 近期日程（2 小时内）
        runCatching {
            val r = PlatformTools.calendarList(context, 1, 5)
            if (!r.contains("权限") && !r.contains("没有日程")) {
                lines.add("近期日程：\n$r")
            }
        }

        // 4. 快到点的闹钟
        runCatching {
            db.nextAlarmWithin(60 * 60 * 1000)?.let {
                lines.add("闹钟：${it.label} ${"%02d:%02d".format(it.hour, it.minute)}（1 小时内）")
            }
        }

        if (lines.isEmpty()) return null

        val base = "【主动提醒 ${SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())}】\n" + lines.joinToString("\n")
        val cfg = settings.load()
        if (cfg == null) return base
        return try {
            val res = LlmClient().chat(cfg, listOf(
                ChatMessage("system", "你是用户的私人助理。根据这些新情况，用两三句话给出最值得做的一件事或最该注意的一点，直接说，不要寒暄，不要分点，不要用表情。"),
                ChatMessage("user", base.take(1500))
            ))
            if (res is LlmResult.Success) base + "\n\n建议：" + res.text.take(300) else base
        } catch (e: Exception) {
            base
        }
    }
}
