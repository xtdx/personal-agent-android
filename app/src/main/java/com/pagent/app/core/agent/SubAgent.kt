package com.pagent.app.core.agent

import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.llm.ModelConfig
import com.pagent.app.core.storage.Db
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 子智能体：主 agent 把"花上下文的重活"丢给它，子 agent 用自己的干净上下文跑，
 * 只把结论带回来。这不增加模型窗口，但近似等效于无限上下文。
 */
object SubAgent {

    private const val MAX_DEPTH = 1
    private const val MAX_STEPS = 6
    private const val MAX_CONCURRENT = 2

    private val depth = ThreadLocal<Int>()
    private val running = AtomicInteger(0)
    private val status = ConcurrentHashMap<String, String>()

    fun statusSnapshot(): List<String> = status.map { (k, v) -> "$k：$v" }

    fun canSpawn(): Boolean = (depth.get() ?: 0) < MAX_DEPTH && running.get() < MAX_CONCURRENT

    /**
     * @param brief 交给子 agent 的完整任务描述（主 agent 自己组织，写清目标、约束、验收）
     * @param checkpoint 中断检查，主 agent 被打断时子 agent 也停
     */
    fun run(
        cfg: ModelConfig,
        brief: String,
        db: Db,
        client: LlmClient,
        tools: Tools,
        checkpoint: () -> Boolean = { false }
    ): String {
        if (!canSpawn()) return "子智能体不可用：已达并发上限或嵌套层级上限（请自己完成）"
        running.incrementAndGet()
        val name = "sub-" + System.currentTimeMillis().toString().takeLast(5)
        status[name] = "启动"
        depth.set((depth.get() ?: 0) + 1)
        try {
            val facts = db.topMemories(6).joinToString("\n") { "- [${it.kind}] ${it.text}" }
            val msgs = mutableListOf<ChatMessage>()
            msgs.add(ChatMessage("system", buildPrompt(facts), null))
            msgs.add(ChatMessage("user", brief))
            var step = 0
            var lastToolText = ""
            while (step < MAX_STEPS) {
                if (checkpoint()) return "子任务被中断（用户有新指令优先处理）"
                status[name] = "第 ${step + 1} 步"
                val res = client.chat(cfg, msgs, false)
                if (res !is LlmResult.Success) return "子任务失败：" + (res as? LlmResult.Failure)?.message.orEmpty()
                val text = res.text.trim()
                val call = parse(text)
                if (call == null) return text.ifBlank { "（子任务无输出）" }
                lastToolText = text
                val (toolName, args) = call
                val out = try {
                    if (!tools.readOnly(toolName)) {
                        "该工具在子智能体中不可用（只读限制），请换用只读工具或说明需要主流程执行"
                    } else tools.execute(toolName, args)
                } catch (e: Exception) {
                    "工具异常：${e.message}"
                }
                msgs.add(ChatMessage("assistant", text))
                // 和主循环一致：标注无结果/失败，长结果落盘只留预览，别把子任务上下文撑满
                val normalized = ToolResult.normalize(toolName, out, null, "sub")
                msgs.add(ChatMessage("user", "工具结果（$toolName）：\n$normalized\n\n目标完成后直接给结论，不要再调用工具。"))
                step++
            }
            if (lastToolText.isNotBlank()) {
                val closing = msgs + ChatMessage("user", "不要调用工具，用 3 句话内给出结论。")
                val r2 = client.chat(cfg, closing, false)
                if (r2 is LlmResult.Success && r2.text.isNotBlank()) return r2.text.trim().take(1200)
            }
            return "子任务达到步数上限，未得出最终结论"
        } finally {
            running.decrementAndGet()
            depth.remove()
            status.remove(name)
        }
    }

    private fun buildPrompt(facts: String): String = buildString {
        append("你是主智能体派出的子智能体，只负责把一件事做透，然后给出结论。\n")
        append("规则：\n")
        append("- 你看不到主对话，只有下面这段任务说明和用户事实，不要反问，自己判断；\n")
        append("- 只能用只读工具（查询、检索、读取），不能发消息、写文件、建日程、改系统；\n")
        append("- 需要写操作时，在结论里说明「建议执行：工具名 + 参数」，由主流程去执行；\n")
        append("- 结论要具体：带数字、时间、名字、链接，不要写「已完成」这种空话；\n")
        append("- 最多 6 步工具调用。\n")
        if (facts.isNotBlank()) append("\n用户已知信息：\n").append(facts).append("\n")
        append("\n工具调用格式：单行 {\"tool\":\"名称\",\"args\":{...}}，除此以外输出自然语言。\n")
        append("可用工具：").append(kOut).append("\n")
    }

    private val kOut = "time_now, fs_list, fs_read, http_get, weather, web_search, sms_list, " +
        "mail_list, mail_read, mail_unseen, calendar_list, alarm_list, installed_apps, " +
        "memory_search, history_grep, skill_read, tool_load"

    private fun parse(text: String): Pair<String, JSONObject>? {
        val line = text.lines().map { it.trim() }.firstOrNull { it.startsWith("{") && it.endsWith("}") }
        if (line != null) {
            runCatching {
                val o = JSONObject(line)
                val n = o.optString("tool")
                if (n.isNotBlank()) return n to (o.optJSONObject("args") ?: JSONObject())
            }
        }
        val dsml = Regex("""invoke\s+name=["']([A-Za-z0-9_\-]+)["']""").find(text) ?: return null
        val args = JSONObject()
        Regex("""parameter\s+name=["']([A-Za-z0-9_\-]+)["'][^>]*>([\s\S]*?)</""").findAll(text).forEach { m ->
            val raw = m.groupValues[2].trim()
            if (raw.startsWith("{")) {
                runCatching { JSONObject(raw).keys().forEach { k -> args.put(k, JSONObject(raw).get(k)) } }
            } else args.put(m.groupValues[1], raw)
        }
        return dsml.groupValues[1] to args
    }
}
