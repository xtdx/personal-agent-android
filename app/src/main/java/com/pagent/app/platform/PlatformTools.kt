package com.pagent.app.platform

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.agent.MailClient
import com.pagent.app.core.storage.Db
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

object PlatformTools {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // ---------- 网络搜索（百度免费页面接口）----------
    /** 搜索：Bing RSS（主）→ 百度页 → 必应网页 → 360（兜底） */
    fun search(query: String, limit: Int = 8): String {
        if (query.isBlank()) return "请提供搜索词"
        val enc = java.net.URLEncoder.encode(query, "UTF-8")
        val n = limit.coerceIn(3, 15)
        val tried = mutableListOf<String>()

        // 1. Bing RSS：结构化、无需密钥
        for (host in listOf("cn.bing.com", "www.bing.com")) {
            tried.add(host)
            val xml = fetchText("https://$host/search?format=rss&q=$enc&count=$n")
            if (xml != null) {
                val items = parseRss(xml)
                if (items.isNotEmpty()) return formatResults(items)
            }
        }

        // 2. 百度结果页
        tried.add("baidu")
        fetchText("https://www.baidu.com/s?ie=utf-8&wd=$enc&rn=$n")?.let { html ->
            val items = parseBaidu(html, n)
            if (items.isNotEmpty()) return formatItems(items)
        }

        // 3. 必应网页
        tried.add("bing-html")
        fetchText("https://cn.bing.com/search?q=$enc&count=$n")?.let { html ->
            val items = parseGeneric(html, n)
            if (items.isNotEmpty()) return formatItems(items)
        }

        // 4. 360
        tried.add("360")
        fetchText("https://www.so.com/s?q=$enc")?.let { html ->
            val items = parseGeneric(html, n)
            if (items.isNotEmpty()) return formatItems(items)
        }

        return "搜索失败（已尝试 ${tried.joinToString("/")}）。可能是网络不可用或被运营商拦截；可改用 http_get 直接抓取已知网址。"
    }

    private fun fetchText(url: String): String? = try {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/118.0 Mobile Safari/537.36")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.5")
            .build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val body = r.body?.string().orEmpty()
            if (body.length < 200 && body.contains("Object moved")) {
                val m = Regex("href=\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                if (m != null) return fetchText(m.replace("&amp;", "&"))
            }
            body
        }
    } catch (e: Exception) {
        null
    }

    private data class Hit(val title: String, val link: String, val desc: String)

    private fun parseRss(xml: String): List<Hit> {
        val out = mutableListOf<Hit>()
        Regex("<item>([\\s\\S]*?)</item>").findAll(xml).forEach { m ->
            val block = m.groupValues[1]
            val title = pick(block, "title")
            val link = pick(block, "link")
            if (title.isNotBlank() && link.isNotBlank()) out.add(Hit(title, link, pick(block, "description")))
        }
        return out
    }

    private fun pick(block: String, tag: String): String {
        val raw = Regex("<$tag[^>]*>([\\s\\S]*?)</$tag>").find(block)?.groupValues?.get(1).orEmpty()
        return raw.replace("<![CDATA[", "").replace("]]>", "")
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&nbsp;", " ")
            .trim()
    }

    private fun formatResults(items: List<Hit>): String {
        val sb = StringBuilder()
        items.take(10).forEachIndexed { i, h ->
            sb.append(i + 1).append(". ").append(h.title).append('\n')
            sb.append("   ").append(h.link).append('\n')
            if (h.desc.isNotBlank()) sb.append("   ").append(h.desc.take(160)).append('\n')
        }
        return sb.toString().trim()
    }

    private fun formatItems(items: List<String>): String =
        items.joinToString("\n") + "\n（以上仅标题，需要细节请用 http_get 打开链接）"

    private fun parseGeneric(html: String, limit: Int): List<String> {
        val out = mutableListOf<String>()
        listOf(
            Regex("<h2[^>]*>[\\s\\S]*?<a[^>]*>([\\s\\S]*?)</a>"),
            Regex("<a[^>]*class=\"result__a\"[^>]*>([\\s\\S]*?)</a>"),
            Regex("<h3[^>]*>[\\s\\S]*?<a[^>]*>([\\s\\S]*?)</a>")
        ).forEach { re ->
            re.findAll(html).forEach { m ->
                val title = m.groupValues[1].replace(Regex("<[^>]+>"), "").replace("&nbsp;", " ").trim()
                if (title.length in 4..90 && out.none { it.contains(title) } && out.size < limit) {
                    out.add("${out.size + 1}. $title")
                }
            }
            if (out.size >= limit) return@forEach
        }
        return out
    }

    private fun parseBaidu(html: String, limit: Int): List<String> {
        val out = mutableListOf<String>()
        val titleRegex = Regex("<h3[^>]*>([\\s\\S]*?)</h3>")
        for (m in titleRegex.findAll(html)) {
            val block = m.groupValues[1]
            val title = block.replace(Regex("<[^>]+>"), "").replace("&nbsp;", " ").trim()
            if (title.length in 4..80 && out.none { it.contains(title) }) {
                out.add("${out.size + 1}. $title")
            }
            if (out.size >= limit) break
        }
        return out
    }

    // ---------- 短信 ----------
    fun sendSms(context: Context, to: String, text: String): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return "缺少发送短信权限，请在系统设置中授予"
        }
        if (to.isBlank() || text.isBlank()) return "收件人或内容为空"
        return try {
            val sm = if (android.os.Build.VERSION.SDK_INT >= 31)
                context.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
            val parts = sm.divideMessage(text)
            if (parts.size <= 1) sm.sendTextMessage(to, null, text, null, null)
            else sm.sendMultipartTextMessage(to, null, parts, null, null)
            "已发送给 $to（${text.length} 字）"
        } catch (e: Exception) {
            "短信发送失败：${e.message}"
        }
    }

    /** 由 Activity 注入，用于在用户确认后真正弹出系统授权框 */
    @Volatile
    var permissionRequester: ((Array<String>) -> Unit)? = null

    fun requestPermission(kind: String): String {
        val perms = when (kind.lowercase()) {
            "sms", "read_sms" -> arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
            "sms_send", "send_sms" -> arrayOf(Manifest.permission.SEND_SMS)
            "calendar" -> arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            "notification" -> arrayOf("android.permission.POST_NOTIFICATIONS")
            "mic", "record_audio" -> arrayOf(Manifest.permission.RECORD_AUDIO)
            "contacts" -> arrayOf(Manifest.permission.READ_CONTACTS)
            else -> return "未知权限类型：$kind（可用 sms / sms_send / calendar / notification / mic / contacts）"
        }
        val h = permissionRequester ?: return "当前没有可用的界面，无法弹出系统授权框，请到设置页手动开启"
        h(perms)
        return "已发起系统授权请求，请在系统弹窗中点击“允许”"
    }

    /** 读取短信：优先系统短信库，无权限或返回空时回退到通知监听捕获的内容。 */
    fun smsRecent(context: Context, db: Db, limit: Int = 10): String {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            val sb = StringBuilder()
            var count = 0
            runCatching {
                context.contentResolver.query(
                    Telephony.Sms.Inbox.CONTENT_URI,
                    arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                    null, null, Telephony.Sms.DATE + " DESC"
                )?.use { c ->
                    while (c.moveToNext() && count < limit) {
                        sb.append(c.getString(0)).append("｜").append(c.getString(1)?.take(80)).append("\n")
                        count++
                    }
                }
            }
            if (count > 0) return sb.toString()
        }
        val notes = db.notifications(limit * 3).filter { isSmsPackage(it.first) }.take(limit)
        if (notes.isEmpty()) {
            return if (granted) "短信库为空；也没有捕获到短信通知。请确认通知使用权已开启，并在收到新短信后再试。"
            else "未获得短信读取权限。已启用通知监听作为替代，只能看到开启后收到的新短信。"
        }
        return "（来源：通知监听，仅含开启后收到的新短信）\n" + notes.joinToString("\n") { "${it.second}｜${it.third.take(80)}" }
    }

    fun smsUnreadCount(context: Context): Int {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return 0
        var n = 0
        context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.READ), "${Telephony.Sms.READ}=0", null, null)?.use { c -> n = c.count }
        return n
    }

    fun isSmsPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("mms") || p.contains("messaging") || p.contains("sms")
    }

    // ---------- 日程 ----------
    private fun hasCalendarRead(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun calendarList(context: Context, days: Int = 7, limit: Int = 10): String {
        if (!hasCalendarRead(context)) return "缺少日历读取权限，请在系统设置中授予"
        val start = System.currentTimeMillis() - 60_000L
        val end = start + days.toLong() * 24 * 3600 * 1000
        val sb = StringBuilder()
        val uri = CalendarContract.Events.CONTENT_URI
        context.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Events._ID, CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.EVENT_LOCATION),
            "${CalendarContract.Events.DTSTART}>=? AND ${CalendarContract.Events.DTSTART}<=?",
            arrayOf(start.toString(), end.toString()),
            "${CalendarContract.Events.DTSTART} ASC"
        )?.use { c ->
            var i = 0
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
            while (c.moveToNext() && i < limit) {
                val title = c.getString(1) ?: "(无标题)"
                val s = fmt.format(Date(c.getLong(2)))
                val e = if (c.isNull(3)) "" else "-" + fmt.format(Date(c.getLong(3)))
                val loc = c.getString(4) ?: ""
                sb.append("${c.getLong(0)}｜$title｜$s$e${if (loc.isNotBlank()) "｜$loc" else ""}\n")
                i++
            }
        }
        return sb.toString().ifBlank { "未来 $days 天没有日程" }
    }

    fun calendarCreate(context: Context, title: String, beginIso: String, durationMin: Int, location: String): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "缺少日历写入权限，请在系统设置中授予"
        }
        if (title.isBlank()) return "标题为空"
        val calId = writableCalendarId(context) ?: return "没有可写入的日历账户，请先在系统日历中添加一个账户"
        val start = parseTime(beginIso) ?: (System.currentTimeMillis() + 3600_000)
        val tz = TimeZone.getDefault().id
        val cv = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, start + durationMin.toLong() * 60_000)
            put(CalendarContract.Events.EVENT_TIMEZONE, tz)
            if (location.isNotBlank()) put(CalendarContract.Events.EVENT_LOCATION, location)
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, cv) ?: return "写入失败"
        return "已创建日程：$title｜${SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(start))}（ID ${ContentUris.parseId(uri)}）"
    }

    private fun writableCalendarId(context: Context): Long? {
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.IS_PRIMARY),
            null, null, null
        )?.use { c ->
            var fallback: Long? = null
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val level = c.getInt(1)
                val primary = c.getInt(2)
                if (level >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) {
                    if (primary == 1) return id
                    if (fallback == null) fallback = id
                }
            }
            if (fallback != null) return fallback
        }
        return null
    }

    private fun parseTime(s: String): Long? {
        if (s.isBlank()) return null
        val patterns = listOf("yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm", "MM-dd HH:mm")
        for (p in patterns) {
            try {
                val fmt = SimpleDateFormat(p, Locale.CHINA).apply { isLenient = true }
                val d = fmt.parse(s) ?: continue
                val cal = Calendar.getInstance()
                val parsed = Calendar.getInstance().apply { time = d }
                if (p == "MM-dd HH:mm") parsed.set(Calendar.YEAR, cal.get(Calendar.YEAR))
                return parsed.timeInMillis
            } catch (e: Exception) { }
        }
        return null
    }

    // ---------- 闹钟 ----------
    fun alarmList(db: Db): String {
        val list = db.alarms()
        if (list.isEmpty()) return "没有自建闹钟"
        return list.joinToString("\n") { "${it.id}｜${it.label}｜%02d:%02d｜${if (it.enabled) "启用" else "停用"}".format(it.hour, it.minute) }
    }

    fun alarmCreate(context: Context, db: Db, label: String, hour: Int, minute: Int): String {
        if (hour !in 0..23 || minute !in 0..59) return "时间不合法"
        val id = db.addAlarm(label.ifBlank { "闹钟" }, hour, minute)
        scheduleAlarm(context, id, hour, minute, label.ifBlank { "闹钟" })
        return "已创建闹钟：${"%02d:%02d".format(hour, minute)} ${label}"
    }

    fun alarmDelete(context: Context, db: Db, id: Long): String {
        val alarm = db.alarms().firstOrNull { it.id == id } ?: return "闹钟不存在：$id"
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pending(context, alarm.id, alarm.hour, alarm.minute, alarm.label))
        db.deleteAlarm(id)
        return "已删除闹钟：${alarm.label}"
    }

    fun scheduleAlarm(context: Context, id: Long, hour: Int, minute: Int, label: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pending(context, id, hour, minute, label))
        } catch (e: SecurityException) {
            am.set(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pending(context, id, hour, minute, label))
        }
    }

    private fun pending(context: Context, id: Long, hour: Int, minute: Int, label: String): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra("label", label); putExtra("id", id); putExtra("hour", hour); putExtra("minute", minute)
        }
        return PendingIntent.getBroadcast(context, id.toInt(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    // ---------- 已安装应用 ----------
    fun installedApps(context: Context, limit: Int = 120): String {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val sb = StringBuilder()
        apps.take(limit).forEach { a ->
            val label = runCatching { pm.getApplicationLabel(a).toString() }.getOrDefault(a.packageName)
            sb.append("$label｜${a.packageName}\n")
        }
        return "共 ${apps.size} 个应用（显示前 ${minOf(limit, apps.size)} 个）\n$sb"
    }

    // ---------- 邮件（发信 / 未读）----------
    fun mailSend(cfg: SettingsStore.MailConfig?, to: String, subject: String, body: String): String {
        if (cfg == null) return "未配置邮箱，请先在设置中填写 IMAP/SMTP"
        if (to.isBlank()) return "收件人为空"
        return try {
            val props = java.util.Properties().apply {
                put("mail.smtp.host", cfg.smtpHost)
                put("mail.smtp.port", cfg.smtpPort.toString())
                put("mail.smtp.auth", "true")
                put("mail.smtp.ssl.enable", "true")
                put("mail.smtp.connectiontimeout", "15000")
                put("mail.smtp.timeout", "20000")
            }
            val session = javax.mail.Session.getInstance(props, object : javax.mail.Authenticator() {
                override fun getPasswordAuthentication() = javax.mail.PasswordAuthentication(cfg.user, cfg.password)
            })
            val msg = javax.mail.internet.MimeMessage(session).apply {
                setFrom(javax.mail.internet.InternetAddress(cfg.user))
                setRecipients(javax.mail.Message.RecipientType.TO, javax.mail.internet.InternetAddress.parse(to))
                setSubject(subject.ifBlank { "(无主题)" })
                setText(body, "utf-8")
                setSentDate(Date())
            }
            javax.mail.Transport.send(msg)
            "邮件已发送给 $to"
        } catch (e: Exception) {
            "发信失败：${e.message}"
        }
    }

    fun mailUnseen(cfg: SettingsStore.MailConfig?, limit: Int = 10): String {
        if (cfg == null) return "未配置邮箱"
        return try {
            val store = MailClient.openStore(cfg)
            store.use {
                val inbox = store.getFolder("INBOX")
                inbox.open(javax.mail.Folder.READ_ONLY)
                val unread = inbox.messages.filter { m -> !m.isSet(javax.mail.Flags.Flag.SEEN) }
                unread.takeLast(limit).joinToString("\n") { m -> "未读｜${m.subject}｜${m.from?.joinToString()?.take(30)}" }
                    .ifBlank { "没有未读邮件" }
            }
        } catch (e: Exception) {
            "IMAP 读取失败：${e.message}"
        }
    }
}
