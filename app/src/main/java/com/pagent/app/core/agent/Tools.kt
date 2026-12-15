package com.pagent.app.core.agent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.sandbox.Sandbox
import com.pagent.app.platform.PlatformTools
import com.pagent.app.core.storage.Db
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class Tools(
    private val context: Context,
    private val db: Db,
    private val sandbox: Sandbox,
    private val settings: SettingsStore
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 部分网络/站点对 HTTP/2 会直接掐连接，失败后用 HTTP/1.1 再试一次 */
    private val http1 by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .build()
    }

    data class Spec(val name: String, val desc: String, val args: String, val tier: Int = 1)

    fun readOnly(name: String): Boolean = name in READ_ONLY

    /** 由 AgentRuntime 注入：主 agent 派生子智能体时调用 */
    @Volatile
    var subAgentRunner: ((String) -> String)? = null

    fun specs(): List<Spec> = listOf(
        Spec("time_now", "获取当前时间", "无参数", 0),
        Spec("fs_list", "列出沙箱目录内容", "path: 目录，默认 .", 0),
        Spec("fs_read", "读取沙箱内文本文件", "path: 文件路径", 0),
        Spec("fs_write", "在沙箱内写入文本文件", "path, content", 0),
        Spec("shell", "在沙箱执行受限命令（ls/cat/echo 等白名单）", "cmd: 完整命令", 0),
        Spec("http_get", "发起 GET 请求并返回文本（可读 API、网页）", "url", 0),
        Spec("weather", "查询某个城市今天的天气与温度（免密钥）", "city: 城市名，如 北京", 0),
        Spec("sms_list", "读取手机短信收件箱（需短信权限）", "limit: 条数，默认 10"),
        Spec("mail_list", "通过 IMAP 读取最近邮件（需在设置中配置邮箱）", "limit: 条数，默认 5"),
        Spec("mail_read", "按序号读取邮件正文", "index: mail_list 返回的序号"),
        Spec("wechat_recent", "读取微信最近通知消息（需通知使用权限）", "limit: 条数，默认 10"),
        Spec("memory_search", "检索关于用户的长期记忆", "query: 关键词", 0),
        Spec("skill_read", "读取某个技能的完整说明以按步骤执行", "name: 技能名", 0),
        Spec("wechat_send", "在当前打开的微信聊天窗口发送一条消息（需无障碍服务）", "text: 内容"),
        Spec("spawn_subagent", "把一件耗上下文的活交给子智能体独立完成，只带回结论（适合多步检索、比对、汇总）", "brief: 完整任务说明（目标、范围、验收标准）", 0),
        Spec("tool_load", "加载某个扩展工具的参数说明（渐进式加载用）", "name: 工具名", 0),
        Spec("web_search", "百度搜索，返回标题列表", "query: 关键词, limit: 条数"),
        Spec("sms_send", "发送短信", "to: 号码, text: 内容"),
        Spec("mail_send", "发送邮件（需配置 SMTP）", "to, subject, body"),
        Spec("mail_unseen", "列出未读邮件", "limit: 条数，默认 10"),
        Spec("calendar_list", "列出未来若干天的日程", "days: 天数默认7, limit: 条数"),
        Spec("calendar_create", "创建日程", "title, begin: yyyy-MM-dd HH:mm, duration: 分钟, location"),
        Spec("alarm_list", "列出自建闹钟", "无参数"),
        Spec("alarm_create", "创建闹钟（每日重复）", "label, hour: 0-23, minute: 0-59"),
        Spec("alarm_delete", "删除闹钟", "id: 闹钟 ID"),
        Spec("installed_apps", "列出已安装应用", "limit: 条数默认 120"),
        Spec("history_grep", "从历史任务记录里检索：原始请求 / 工具调用 / 回复都会命中", "query: 关键词, limit: 条数默认 8", 0),
        Spec("request_permission", "申请系统权限（需用户确认后才会弹出系统框）", "name: sms/sms_send/calendar/notification/mic/contacts", 0),
        Spec(
            "monitor_add",
            "创建条件监控：条件成立时才提醒你（盯降价、库存、网页更新）。比定时任务省电省 token",
            "title, url, path（JSON 字段路径如 data.price，留空表示盯整页变化）, " +
                "op（>/</>=/<=/==/!=/contains/not_contains）, value（阈值）, interval_min（默认 60，最小 15）",
            0
        ),
        Spec("monitor_list", "列出正在运行的监控及其最近观测值", "无参数", 0),
        Spec("monitor_remove", "删除一个监控", "id: monitor_list 返回的编号", 0)
    )

    fun dynamicSpecs(): List<Spec> {
        val out = mutableListOf<Spec>()
        db.skills(true).forEach { s ->
            runCatching {
                val arr = JSONArray(s.toolsJson.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val t = arr.optJSONObject(i) ?: continue
                    val n = t.optString("name")
                    if (n.isNotBlank()) out.add(Spec(n, "${t.optString("description")}（来自技能 ${s.name}）", "见技能说明"))
                }
            }
        }
        return out
    }

    fun hasTool(name: String): Boolean = specs().any { it.name == name } || dynamicSpecs().any { it.name == name }

    private fun runSkillTool(name: String, args: JSONObject): String {
        db.skills(true).forEach { s ->
            runCatching {
                val arr = JSONArray(s.toolsJson.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val t = arr.optJSONObject(i) ?: continue
                    if (t.optString("name") == name) {
                        if (t.optString("type", "http") == "shell") {
                            val cmd = t.optString("command").replace("..", "")
                            return sandbox.exec(cmd)
                        }
                        var url = t.optString("url")
                        val keys = args.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            url = url.replace("{$k}", args.optString(k))
                        }
                        val method = t.optString("method", "GET").uppercase()
                        return httpCall(method, url, args.optString("body"))
                    }
                }
            }
        }
        return "未知工具：$name"
    }

    private fun httpCall(method: String, url: String, body: String): String {
        if (!url.startsWith("http")) return "技能工具地址不合法：$url"
        return try {
            val builder = Request.Builder().url(url).header("User-Agent", "PA-Android")
            if (method == "POST") {
                builder.post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            } else {
                builder.get()
            }
            http.newCall(builder.build()).execute().use { r ->
                "HTTP ${r.code}\n${r.body?.string().orEmpty().take(3000)}"
            }
        } catch (e: Exception) {
            "技能工具调用失败：${e.message}"
        }
    }

    /** 需要用户明确同意的操作：改文件、执行命令、对外发送、申请权限 */
    private val dangerous = setOf(
        "fs_write", "shell", "sms_send", "mail_send", "wechat_send",
        "calendar_create", "alarm_create", "alarm_delete", "request_permission"
    )

    fun requiresConfirm(name: String): Boolean = name in dangerous

    fun describe(name: String, args: JSONObject): String = when (name) {
        "fs_write" -> "写入文件：${args.optString("path")}\n内容 ${args.optString("content").length} 字符：\n" +
            args.optString("content").take(120)
        "shell" -> "执行命令：${args.optString("cmd")}"
        "sms_send" -> "发送短信给 ${args.optString("to")}\n内容：${args.optString("text").take(120)}"
        "mail_send" -> "发送邮件\n收件人：${args.optString("to")}\n主题：${args.optString("subject")}\n正文：" +
            args.optString("body").take(120)
        "wechat_send" -> "用微信发送：${args.optString("text").take(120)}"
        "calendar_create" -> "创建日程：${args.optString("title")} 于 ${args.optString("begin")}"
        "alarm_create" -> "创建闹钟：${args.optString("label")} " +
            String.format("%02d:%02d", args.optInt("hour", 7), args.optInt("minute", 0))
        "alarm_delete" -> "删除闹钟 id=${args.optLong("id", -1)}"
        "request_permission" -> "申请系统权限：${args.optString("name")}"
        else -> "调用工具 $name：${args.toString().take(120)}"
    }

    fun execute(name: String, args: JSONObject): String = when (name) {
        "time_now" -> SimpleDateFormat("yyyy-MM-dd HH:mm:ss EEEE", Locale.CHINA).format(Date())
        "fs_list" -> sandbox.list(args.optString("path", "."))
        "fs_read" -> sandbox.read(args.optString("path"))
        "fs_write" -> sandbox.write(args.optString("path"), args.optString("content"))
        "shell" -> sandbox.exec(args.optString("cmd"))
        "http_get" -> httpGet(args.optString("url"))
        "weather" -> weather(args.optString("city"))
        "sms_list" -> PlatformTools.smsRecent(context, db, args.optInt("limit", 10))
        "sms_send" -> PlatformTools.sendSms(context, args.optString("to"), args.optString("text"))
        "web_search" -> PlatformTools.search(args.optString("query"), args.optInt("limit", 8))
        "mail_send" -> PlatformTools.mailSend(
            settings.mailConfig(), args.optString("to"), args.optString("subject"), args.optString("body")
        )
        "mail_unseen" -> PlatformTools.mailUnseen(settings.mailConfig(), args.optInt("limit", 10))
        "calendar_list" -> PlatformTools.calendarList(context, args.optInt("days", 7), args.optInt("limit", 10))
        "calendar_create" -> PlatformTools.calendarCreate(
            context, args.optString("title"), args.optString("begin"),
            args.optInt("duration", 60), args.optString("location")
        )
        "alarm_list" -> PlatformTools.alarmList(db)
        "alarm_create" -> PlatformTools.alarmCreate(
            context, db, args.optString("label"), args.optInt("hour", 7), args.optInt("minute", 0)
        )
        "alarm_delete" -> PlatformTools.alarmDelete(context, db, args.optLong("id", -1))
        "request_permission" -> PlatformTools.requestPermission(args.optString("name"))
        "installed_apps" -> PlatformTools.installedApps(context, args.optInt("limit", 120))
        "spawn_subagent" -> {
            val brief = args.optString("brief").ifBlank { args.optString("task") }
            val runner = subAgentRunner
            when {
                brief.isBlank() -> "缺少 brief：请写清子任务的目标、范围和验收标准"
                runner == null -> "当前上下文不支持子智能体，请自己完成"
                else -> runner(brief)
            }
        }
        "tool_load" -> {
            val n = args.optString("name")
            val spec = specs().firstOrNull { it.name == n } ?: dynamicSpecs().firstOrNull { it.name == n }
            if (spec == null) "没有该工具：$n" else "- ${spec.name}(${spec.args})：${spec.desc}"
        }
        "mail_list" -> MailClient(settings.mailConfig()).list(args.optInt("limit", 5))
        "mail_read" -> MailClient(settings.mailConfig()).read(args.optInt("index", 1))
        "wechat_recent" -> db.notifications(args.optInt("limit", 10), "tencent.mm")
            .joinToString("\n") { "${it.second}：${it.third}" }.ifBlank { "暂无微信通知记录" }
        "memory_search" -> {
            val q = args.optString("query")
            val mem = db.searchMemories(q, 6).joinToString("\n") { "- [记忆] ${it.text}" }
            val rec = historyGrep(q, 4)
            listOf(mem, rec).filter { it.isNotBlank() }.joinToString("\n").ifBlank { "没有相关记忆" }
        }
        "history_grep" -> historyGrep(args.optString("query"), args.optInt("limit", 8))
        "wechat_send" -> {
            val svc = com.pagent.app.platform.WeChatAccessibilityService.instance
            val text = args.optString("text")
            when {
                svc == null -> "无障碍服务未开启，请先在系统设置中启用"
                text.isBlank() -> "内容为空"
                svc.sendMessage(text) -> "已发送：$text"
                else -> "发送失败：当前界面没有找到输入框或发送按钮，请先打开对应聊天"
            }
        }
        "monitor_add" -> {
            val url = args.optString("url").trim()
            when {
                !url.startsWith("http") -> "地址必须以 http 开头：$url"
                else -> {
                    val id = com.pagent.app.platform.MonitorEngine.create(
                        context, db,
                        title = args.optString("title").ifBlank { "监控 $url" },
                        url = url,
                        path = args.optString("path"),
                        op = args.optString("op", ">").ifBlank { ">" },
                        value = args.optString("value"),
                        intervalMin = args.optInt("interval_min", 60)
                    )
                    val m = db.monitorById(id)
                    "已创建监控 #$id：${com.pagent.app.core.monitor.Monitor.describe(m?.rule() ?: com.pagent.app.core.monitor.Monitor.Rule(url))}，" +
                        "每 ${m?.intervalMin ?: 60} 分钟检查一次。基线：${m?.lastValue.orEmpty()}"
                }
            }
        }
        "monitor_list" -> {
            val list = db.monitors().filter { it.active }
            if (list.isEmpty()) "暂无监控。需要盯价格、库存或网页变化时用 monitor_add 创建"
            else list.joinToString("\n") { m ->
                "#${m.id} ${m.title}｜${com.pagent.app.core.monitor.Monitor.describe(m.rule())}｜" +
                    "每 ${m.intervalMin} 分钟｜已命中 ${m.hits} 次｜最近：${m.lastValue.ifBlank { "尚未检查" }}"
            }
        }
        "monitor_remove" -> {
            val id = args.optLong("id", -1L)
            val m = db.monitorById(id)
            if (m == null) "没有该监控：$id"
            else {
                com.pagent.app.platform.MonitorScheduler.cancel(context, id)
                db.deleteMonitor(id)
                "已删除监控 #$id（${m.title}），不再检查"
            }
        }
        "skill_read" -> db.skills(true).firstOrNull { it.name == args.optString("name") }
            ?.let { "技能 ${it.name}\n${it.body}\n\n工具定义：${it.toolsJson}" } ?: "没有该技能"
        else -> runSkillTool(name, args)
    }

    private fun historyGrep(query: String, limit: Int): String {
        if (query.isBlank()) return "关键词为空"
        val recs = db.grepTaskRecords(query, limit)
        val msgHits = db.grepMessages(query, 3)
        if (recs.isEmpty() && msgHits.isEmpty()) return "历史记录里没有匹配「$query」的内容"
        val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
        return recs.joinToString("\n") { r ->
            val task = db.taskById(r.taskId)
            "〔任务 #${r.taskId}${task?.let { "：${it.title}" } ?: ""}｜${fmt.format(java.util.Date(r.createdAt))}〕\n" +
                "原始请求：${r.request.take(120)}\n" +
                (if (r.toolLog.isBlank()) "" else "工具：${r.toolLog.take(400)}\n") +
                "回复：${r.reply.take(200)}"
        } + if (msgHits.isEmpty()) "" else "\n〔对话片段命中〕" + msgHits.joinToString("\n") { "${it.first}：${it.second.take(120)}" }
    }

    private fun httpGet(url: String): String {
        if (!url.startsWith("http")) return "仅支持 http/https"
        return try {
            http.newCall(Request.Builder().url(url).header("User-Agent", "PA-Android").build()).execute().use { r ->
                val body = r.body?.string().orEmpty()
                val text = body.take(3000)
                "HTTP ${r.code}\n$text"
            }
        } catch (e: Exception) {
            "请求失败：${e.message}"
        }
    }

    private fun weather(city: String): String {
        if (city.isBlank()) return "请提供城市名"
        return try {
            val geo = JSONObject(
                http.newCall(
                    Request.Builder().url("https://geocoding-api.open-meteo.com/v1/search?name=${java.net.URLEncoder.encode(city, "UTF-8")}&count=1&language=zh&format=json").build()
                ).execute().use { it.body?.string().orEmpty() }
            )
            val loc = geo.optJSONArray("results")?.optJSONObject(0) ?: return "找不到城市：$city"
            val lat = loc.optDouble("latitude")
            val lon = loc.optDouble("longitude")
            val name = loc.optString("name", city)
            val fc = JSONObject(
                http.newCall(
                    Request.Builder().url("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=1").build()
                ).execute().use { it.body?.string().orEmpty() }
            )
            val cur = fc.optJSONObject("current") ?: JSONObject()
            val daily = fc.optJSONObject("daily") ?: JSONObject()
            val code = cur.optInt("weather_code", -1)
            "$name 当前 ${cur.optDouble("temperature_2m")}°C，${weatherText(code)}，湿度 ${cur.optInt("relative_humidity_2m")}%，风速 ${cur.optDouble("wind_speed_10m")} km/h；今日 ${daily.optJSONArray("temperature_2m_min")?.optDouble(0)}~${daily.optJSONArray("temperature_2m_max")?.optDouble(0)}°C，降水概率 ${daily.optJSONArray("precipitation_probability_max")?.optInt(0)}%。"
        } catch (e: Exception) {
            "天气查询失败：${e.message}"
        }
    }

    private fun weatherText(code: Int): String = when (code) {
        0 -> "晴"; 1, 2 -> "多云"; 3 -> "阴"; 45, 48 -> "有雾"
        in 51..57 -> "毛毛雨"; in 61..67 -> "下雨"; in 71..77 -> "下雪"
        in 80..82 -> "阵雨"; in 95..99 -> "雷雨"; else -> "天气未知"
    }

    private fun smsList(limit: Int): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return "缺少短信读取权限，请在系统设置中授予"
        }
        val sb = StringBuilder()
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            null, null, Telephony.Sms.DATE + " DESC"
        )?.use { c ->
            var i = 0
            while (c.moveToNext() && i < limit) {
                sb.append("${c.getString(0)}｜${c.getString(1)?.take(80)}｜${c.getLong(2)}\n")
                i++
            }
        }
        return sb.toString().ifBlank { "收件箱为空" }
    }

    fun sandboxDir(): File = sandbox.workDir

    companion object {
        /** 只读工具白名单：子智能体只允许调用这些 */
        private val READ_ONLY = setOf(
            "time_now", "fs_list", "fs_read", "http_get", "weather", "web_search",
            "sms_list", "mail_list", "mail_read", "mail_unseen", "calendar_list",
            "alarm_list", "installed_apps", "memory_search", "history_grep",
            "skill_read", "tool_load", "wechat_recent", "monitor_list"
        )

        fun isReadOnly(name: String): Boolean = name in READ_ONLY
    }
}

class MailClient(private val cfg: SettingsStore.MailConfig?) {
    companion object {
        fun openStore(c: SettingsStore.MailConfig): javax.mail.Store {
            val props = java.util.Properties().apply {
                put("mail.store.protocol", "imaps")
                put("mail.imaps.host", c.host)
                put("mail.imaps.port", c.port.toString())
                put("mail.imaps.ssl.enable", "true")
                put("mail.imaps.connectiontimeout", "15000")
                put("mail.imaps.timeout", "20000")
            }
            val session = javax.mail.Session.getInstance(props, null)
            val store = session.getStore("imaps")
            store.connect(c.host, c.port, c.user, c.password)
            return store
        }
    }

    private fun open(): javax.mail.Store = openStore(cfg!!)
    fun list(limit: Int): String {
        if (cfg == null) return "未配置邮箱，请先在设置中填写 IMAP 服务器与账号"
        return try {
            open().use { store ->
                val inbox = store.getFolder("INBOX")
                inbox.open(javax.mail.Folder.READ_ONLY)
                val count = inbox.messageCount
                val sb = StringBuilder()
                val start = maxOf(1, count - limit + 1)
                for (i in start..count) {
                    val m = inbox.getMessage(i)
                    sb.append("[$i] ${m.subject}｜${m.from?.joinToString()?.take(40)}｜${m.sentDate}\n")
                }
                sb.toString()
            }
        } catch (e: Exception) {
            "IMAP 读取失败：${e.message}"
        }
    }

    fun read(index: Int): String {
        if (cfg == null) return "未配置邮箱"
        return try {
            open().use { store ->
                val inbox = store.getFolder("INBOX")
                inbox.open(javax.mail.Folder.READ_ONLY)
                val msg = inbox.getMessage(index)
                "主题：${msg.subject}\n发件人：${msg.from?.joinToString()}\n时间：${msg.sentDate}\n\n${extractText(msg)}".take(3000)
            }
        } catch (e: Exception) {
            "IMAP 读取失败：${e.message}"
        }
    }

    private fun extractText(msg: javax.mail.Message): String = try {
        val content = msg.content
        if (content is String) content else msg.contentType.orEmpty()
    } catch (e: Exception) { "(无法解析正文)" }
}
