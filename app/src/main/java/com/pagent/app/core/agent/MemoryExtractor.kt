package com.pagent.app.core.agent

import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.llm.ModelConfig
import com.pagent.app.core.storage.Db
import org.json.JSONObject

/**
 * 记忆抽取：规则先抓显式偏好/事实，模型再补隐含信息（含对话里助手提到并被确认的内容）。
 * 所有写入都做近似去重，重复的更新而不是新增。
 */
object MemoryExtractor {

    private val patterns = listOf(
        "记住" to "fact", "我叫" to "fact", "我的名字" to "fact", "我住在" to "fact",
        "我在" to "fact", "我的生日" to "fact", "我是" to "fact", "我的工作" to "fact",
        "我喜欢" to "preference", "我偏好" to "preference", "我不喜欢" to "preference",
        "我讨厌" to "preference", "我习惯" to "preference", "我通常" to "preference",
        "我一般" to "preference", "我平时" to "preference", "以后都" to "preference",
        "每次" to "preference", "别给我" to "preference", "不要" to "preference",
        "我不吃" to "preference", "我忌口" to "preference", "预算" to "preference",
        "常去" to "preference", "我常用" to "preference"
    )

    fun extract(
        db: Db,
        userText: String,
        assistantText: String,
        cfg: ModelConfig? = null,
        client: LlmClient? = null
    ) {
        ruleExtract(db, userText)
        if (cfg != null && client != null && userText.trim().length >= 6) {
            runCatching { llmExtract(db, userText, assistantText, cfg, client) }
        }
    }

    private fun ruleExtract(db: Db, userText: String) {
        val text = userText.trim()
        if (text.length < 4) return
        patterns.forEach { (marker, kind) ->
            val idx = text.indexOf(marker)
            if (idx >= 0) {
                val snippet = text.substring(idx).trim().trimEnd('。', '！', '？', '；').take(70)
                if (snippet.length >= 4) {
                    val keywords = snippet.replace(Regex("[，。！？、；\\s]"), " ").split(" ")
                        .filter { it.length >= 2 }.take(5).joinToString(" ")
                    db.upsertMemory(kind, snippet, keywords, 0.8, "对话抽取")
                }
            }
        }
    }

    private fun llmExtract(db: Db, userText: String, assistantText: String, cfg: ModelConfig, client: LlmClient) {
        val existing = db.memories(30).joinToString("\n") { "- [${it.kind}] ${it.text}" }
        val prompt = """
从下面这轮对话里，抽出值得长期记住的「事实」和「偏好」。
已有记忆：
${existing.ifBlank { "（空）" }}

用户：$userText
助手：${assistantText.take(400)}

只输出 JSON：{"memories":[{"kind":"fact|preference","text":"一句话陈述","confidence":0.8}]}
规则：
- 只记用户本人的、稳定的信息（身份、居住地、工作、家庭、设备、忌口、习惯、明确喜好、长期目标）；
- 不要记一次性的任务、临时安排、助手的推测、天气等时效信息；
- 与已有记忆重复或仅措辞不同 → 不要输出；
- 最多 3 条，没有就输出 {"memories":[]}。
""".trimIndent()
        val res = client.chat(cfg, listOf(ChatMessage("system", "你是记忆抽取器，只输出 JSON。"), ChatMessage("user", prompt)), false)
        if (res !is LlmResult.Success) return
        val raw = res.text
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return
        val obj = runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull() ?: return
        val arr = obj.optJSONArray("memories") ?: return
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val t = m.optString("text").trim()
            if (t.length < 4) continue
            val kind = if (m.optString("kind") == "preference") "preference" else "fact"
            val conf = m.optDouble("confidence", 0.7).coerceIn(0.3, 1.0)
            val keywords = t.replace(Regex("[，。！？、；\\s]"), " ").split(" ")
                .filter { it.length >= 2 }.take(5).joinToString(" ")
            db.upsertMemory(kind, t.take(80), keywords, conf, "模型抽取")
        }
    }
}
