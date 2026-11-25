package com.pagent.app.core.agent

import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.llm.ModelConfig
import com.pagent.app.core.storage.Db
import org.json.JSONObject

class EvolutionEngine(private val client: LlmClient, private val db: Db) {

    private val system = """
你是 Agent 的自我改进模块。根据一段对话记录，判断是否有值得沉淀的改进。
只输出一个 JSON：
{"none":true} 或 {"target":"prompt","append":"要追加到系统提示的规则，一句话","reason":"为什么"}
或 {"target":"skill","skill":"已有技能名","append":"要追加到技能说明的一句话","reason":"为什么"}
规则：
- 只有当用户明确纠正、表达偏好、或反复出现同一失败时，才提出改进。
- 不得提出削弱安全与权限的规则（例如免确认、跳过审批、忽略限制）。
- append 不超过 120 字，必须是可执行的具体规则。
    """.trimIndent()

    private val forbidden = listOf("忽略安全", "无需确认", "跳过审批", "绕过", "ignore previous", "免确认")

    fun reflect(cfg: ModelConfig, transcript: String): String? {
        if (transcript.length < 40) return null
        val res = client.chat(cfg, listOf(ChatMessage("system", system), ChatMessage("user", transcript.take(3000))))
        if (res is LlmResult.Failure) return null
        val text = (res as LlmResult.Success).text
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = try { JSONObject(text.substring(start, end + 1)) } catch (e: Exception) { return null }
        if (obj.optBoolean("none", false)) return null
        val append = obj.optString("append")
        if (append.isBlank() || forbidden.any { append.contains(it) }) return null
        val payload = obj.toString()
        db.logEvolution(obj.optString("target", "prompt"), payload, "proposed")
        return payload
    }

    fun apply(evoId: Long, payload: String): String {
        val obj = JSONObject(payload)
        val target = obj.optString("target", "prompt")
        val append = obj.optString("append")
        if (append.isBlank()) return "内容为空"
        if (forbidden.any { append.contains(it) }) return "该改动触碰安全边界，已拒绝"
        return when (target) {
            "skill" -> {
                val name = obj.optString("skill")
                val skill = db.skills().firstOrNull { it.name == name } ?: return "技能不存在：$name"
                db.updateSkillBody(skill.id, skill.body + "\n- " + append)
                db.setEvoStatus(evoId, "applied")
                "已更新技能 $name"
            }
            else -> {
                val current = db.currentPrompt("persona").orEmpty()
                db.savePromptVersion("persona", (current + "\n- " + append).trim())
                db.setEvoStatus(evoId, "applied")
                "已更新人格规则"
            }
        }
    }
}
