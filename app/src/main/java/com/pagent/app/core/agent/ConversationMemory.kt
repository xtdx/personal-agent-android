package com.pagent.app.core.agent

import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.llm.ModelConfig
import com.pagent.app.core.storage.Db
import java.util.concurrent.Executors

/**
 * 超长历史压缩：最近 window 条原文保留，更早的内容压成一段摘要滚动累积。
 * 压缩在后台线程执行，不影响当轮回复。
 */
object ConversationMemory {
    const val WINDOW = 16          // 原文窗口（条）
    const val TRIGGER_EXTRA = 8    // 超出窗口多少条才触发压缩

    private val io = Executors.newSingleThreadExecutor()

    /** 拼装历史：摘要（若有）+ window 条原文 */
    fun buildMessages(db: Db, convId: Long, window: Int = WINDOW): List<ChatMessage> {
        val all = db.messages(convId)
        val sum = db.summary(convId)
        val msgs = mutableListOf<ChatMessage>()
        if (sum != null && sum.first.isNotBlank()) {
            msgs.add(ChatMessage("user", "【早前对话的压缩摘要，按事实使用，不要逐字复述】\n${sum.first}"))
            msgs.add(ChatMessage("assistant", "收到，我会把摘要当作已确认的背景。"))
        }
        val tail = if (sum == null) all.takeLast(window) else all.filter { it.id > sum.second }.takeLast(window)
        tail.forEach { m ->
            when (m.role) {
                "user" -> msgs.add(ChatMessage("user", m.content, null))
                "assistant" -> msgs.add(ChatMessage("assistant", m.content))
                "tool" -> msgs.add(ChatMessage("user", "工具结果：${m.content}"))
            }
        }
        return msgs
    }

    fun maybeCompressAsync(db: Db, convId: Long, cfg: ModelConfig?, client: LlmClient, window: Int = WINDOW) {
        if (cfg == null) return
        io.execute { runCatching { compress(db, convId, cfg, client, window) } }
    }

    private fun compress(db: Db, convId: Long, cfg: ModelConfig, client: LlmClient, window: Int) {
        val all = db.messages(convId)
        if (all.size <= window + TRIGGER_EXTRA) return
        val sum = db.summary(convId)
        val cutoffId = sum?.second ?: 0L
        val old = all.dropLast(window).filter { it.id > cutoffId }
        if (old.size < 4) return

        val prev = sum?.first.orEmpty()
        val dialogue = old.joinToString("\n") { m ->
            val role = when (m.role) {
                "user" -> "用户"
                "assistant" -> "助手"
                else -> "工具"
            }.let { it }
            "$role：${m.content.take(300)}"
        }.take(6000)

        val prompt = """
把下面这段对话压缩成一段长期可用的摘要，供后续对话当背景。

${if (prev.isBlank()) "" else "已有摘要：\n$prev\n\n新增对话：\n"}$dialogue

要求：
- 300–600 字，中文，条目化（用「-」），不要寒暄；
- 必留：用户的身份/偏好/明确决定、正在进行的任务及状态、未解决的问题、关键工具结论与数据；
- 丢弃：寒暄、重复内容、临时天气等时效信息、助手的客套话；
- 与已有摘要合并，去掉过时或已被推翻的旧结论；
- 只输出摘要正文，不要标题，不要解释。
""".trimIndent()

        val res = client.chat(cfg, listOf(ChatMessage("system", "你是对话摘要器，只输出摘要正文。"), ChatMessage("user", prompt)), false)
        if (res !is LlmResult.Success) return
        val text = res.text.trim().take(1200)
        if (text.length < 20) return
        db.saveSummary(convId, text, old.last().id)
    }
}
