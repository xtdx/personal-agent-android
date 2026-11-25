package com.pagent.app.core.profile

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.agent.MailClient
import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.storage.Db
import com.pagent.app.platform.PlatformTools
import org.json.JSONArray
import org.json.JSONObject

data class ProfileResult(val profile: String, val memories: List<Pair<String, String>>, val source: String)

class ProfileBuilder(private val context: Context, private val db: Db, private val settings: SettingsStore) {

    fun collectRaw(): String {
        val sb = StringBuilder()
        val basic = settings.profileBasics()
        if (basic.isNotBlank()) sb.append("用户自述：").append(basic).append("\n")

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
            val contacts = mutableListOf<String>()
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                null, null, Telephony.Sms.DATE + " DESC"
            )?.use { c ->
                var i = 0
                while (c.moveToNext() && i < 30) {
                    val addr = c.getString(0) ?: ""
                    contacts.add(addr)
                    if (i < 12) sb.append("短信[").append(addr).append("]：").append(c.getString(1)?.take(60)).append("\n")
                    i++
                }
            }
            if (contacts.isNotEmpty()) {
                val top = contacts.groupingBy { it }.eachCount().entries
                    .sortedByDescending { it.value }.take(3)
                    .joinToString("、") { it.key + "(" + it.value + "条)" }
                sb.append("短信联系人频次：").append(top).append("（共 ").append(contacts.size).append(" 条）\n")
            }
        } else {
            sb.append("（无短信权限）\n")
        }

        sb.append("日程：").append(PlatformTools.calendarList(context, 14, 10)).append("\n")

        val mail = settings.mailConfig()
        if (mail != null) {
            sb.append("邮件：").append(MailClient(mail).list(8).take(500)).append("\n")
        }

        sb.append("闹钟：").append(PlatformTools.alarmList(db)).append("\n")
        return sb.toString().take(6000)
    }

    fun build(): ProfileResult {
        saveBaselineFromRules()
        val cfg = settings.load()
        val raw = collectRaw()
        if (cfg != null) {
            val res = LlmClient().chat(cfg, listOf(ChatMessage("system", SYSTEM), ChatMessage("user", raw)))
            if (res is LlmResult.Success) {
                parse(res.text)?.let {
                    save(it)
                    return it.copy(source = "model")
                }
            }
        }
        val fallback = fallbackProfile(raw)
        save(fallback)
        return fallback.copy(source = "rule")
    }

    private fun saveBaselineFromRules() {
        val basic = settings.profileBasics()
        if (basic.isNotBlank()) db.addMemory("fact", basic, "自述", 0.9, "注册初始化")
    }

    private fun fallbackProfile(raw: String): ProfileResult {
        val mems = mutableListOf<Pair<String, String>>()
        val lines = raw.lines()
        val smsLine = lines.firstOrNull { it.startsWith("短信联系人频次") }
        val calLines = lines.count { it.contains("｜") && it.contains("-") }
        val alarmLine = lines.firstOrNull { it.startsWith("闹钟") }
        smsLine?.let { mems.add("fact" to it.removePrefix("短信联系人频次：").take(60)) }
        if (calLines > 0) mems.add("fact" to "近两周有 $calLines 条日程安排")
        alarmLine?.takeIf { !it.contains("没有") }?.let {
            mems.add("preference" to it.removePrefix("闹钟：").take(50))
        }
        val profile = buildString {
            append("本地数据画像：")
            smsLine?.let { append(it.removePrefix("短信联系人频次：")).append("；") }
            if (calLines > 0) append("近两周 ").append(calLines).append(" 条日程；")
            append("数据均在本机处理。")
        }.take(300)
        return ProfileResult(profile, mems, "rule")
    }

    private fun parse(text: String): ProfileResult? {
        val s = text.indexOf('{')
        val e = text.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        return try {
            val o = JSONObject(text.substring(s, e + 1))
            val profile = o.optString("profile").take(400)
            val arr = o.optJSONArray("memories") ?: JSONArray()
            val mems = mutableListOf<Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val t = m.optString("text")
                if (t.isNotBlank()) mems.add(m.optString("kind", "fact") to t.take(80))
            }
            if (profile.isBlank() && mems.isEmpty()) null else ProfileResult(profile, mems, "model")
        } catch (ex: Exception) {
            null
        }
    }

    private fun save(r: ProfileResult) {
        if (r.profile.isNotBlank()) db.saveProfile(r.profile)
        r.memories.forEach { (kind, text) ->
            db.addMemory(if (kind == "preference") "preference" else "fact", text, text.take(12), 0.85, "初始化画像")
        }
    }

    companion object {
        private val SYSTEM = """
你是用户画像分析器。根据用户本机的短信、日程、邮件、闹钟摘要，生成画像与记忆点。
只输出一个 JSON：
{"profile":"150字以内的画像：身份线索、生活节奏、关注领域、沟通偏好","memories":[{"kind":"fact","text":"不超过40字的具体信息"},{"kind":"preference","text":"..."}]}
要求：
- 记忆点 6 到 12 条，必须是数据中能推出的事实，不要编造姓名、住址、金额。
- 不要输出任何隐私敏感原文，只给抽象结论。
- 不要输出 JSON 以外的文字。
        """.trimIndent()
    }
}
