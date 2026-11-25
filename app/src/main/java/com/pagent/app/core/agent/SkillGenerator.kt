package com.pagent.app.core.agent

import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.llm.ModelConfig
import com.pagent.app.core.storage.Db
import org.json.JSONObject

class SkillGenerator(private val client: LlmClient, private val db: Db) {

    private val system = """
你是技能生成器。用户会描述他想要的能力，你要产出一个可复用的技能。
只输出一个 JSON 对象，不要输出任何其它文字：
{"name":"简短英文或中文标识","description":"一句话说明什么时候用","body":"分步骤的执行说明，明确用哪些内置工具、注意什么","tools":[{"name":"工具名","description":"说明","type":"http","method":"GET","url":"https://example.com/path"}]}
要求：
- body 用中文写，步骤可执行，优先复用已有工具（shell、http_get、fs_write、sms_list、mail_list、wechat_recent）。
- 只有确实需要外部接口时才给 tools；不需要就给空数组。
- 不要编造用户没说过的账号、地址、密钥。
    """.trimIndent()

    fun generate(cfg: ModelConfig, requirement: String): Pair<Boolean, String> {
        val res = client.chat(cfg, listOf(ChatMessage("system", system), ChatMessage("user", requirement)))
        if (res is LlmResult.Failure) return false to res.message
        val text = (res as LlmResult.Success).text
        val json = extractJson(text) ?: return false to "模型没有返回合法 JSON"
        return try {
            val obj = JSONObject(json)
            val name = obj.optString("name").ifBlank { "技能${System.currentTimeMillis() % 1000}" }
            val desc = obj.optString("description")
            val body = obj.optString("body")
            val tools = obj.optJSONArray("tools")?.toString() ?: "[]"
            if (desc.isBlank() || body.isBlank()) return false to "生成内容不完整"
            db.addSkill(name, desc, body, tools)
            true to name
        } catch (e: Exception) {
            false to "解析失败：${e.message}"
        }
    }

    private fun extractJson(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }
}
