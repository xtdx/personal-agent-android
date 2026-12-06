package com.pagent.app.core.task

import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.llm.ModelConfig
import com.pagent.app.core.storage.Db
import org.json.JSONArray
import org.json.JSONObject

/**
 * 任务系统：普通任务列表 + 主动任务列表。
 * 新输入到来时先做一次对账（增/改/删），再把结果按优先级排序对外提供。
 */
class TaskManager(private val db: Db, private val client: LlmClient) {

    companion object {
        /** 任务完成后的回调：由 platform 层注入，用于放行依赖它的下游任务 */
        @JvmStatic
        var onTaskDone: ((String) -> Unit)? = null
    }

    fun tasks(): List<Db.TaskRow> = db.tasks()

    fun proactive(): List<Db.TaskRow> = ordered().filter { it.kind == "proactive" }
    fun normal(): List<Db.TaskRow> = ordered().filter { it.kind != "proactive" }

    /** 排序：主动任务组优先；组内无依赖按创建时间，有依赖按依赖链上的最早时间。 */
    fun ordered(): List<Db.TaskRow> {
        val all = db.tasks()
        val byTitle = all.associateBy { it.title.trim() }
        val memo = HashMap<Long, Long>()
        fun eff(t: Db.TaskRow, stack: Set<Long>): Long {
            memo[t.id]?.let { return it }
            if (t.id in stack) return t.createdAt
            var v = t.createdAt
            t.deps.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { d ->
                byTitle[d]?.let { dep -> v = maxOf(v, eff(dep, stack + t.id)) }
            }
            memo[t.id] = v
            return v
        }
        return all.sortedWith(
            compareBy<Db.TaskRow> { it.priority }
                .thenBy { if (it.kind == "proactive") 0 else 1 }
                .thenBy { eff(it, emptySet()) }
                .thenBy { it.id }
        )
    }

    /** 判断这轮是否把任务做完了；完成则置为 done（列表自动不再显示） */
    fun judgeDone(cfg: ModelConfig?, taskId: Long, request: String, reply: String): Boolean {
        if (cfg == null) return false
        val task = db.taskById(taskId) ?: return false
        val prompt = """
任务：${task.title}
要求：${task.detail.ifBlank { "（未填写）" }}
本轮用户：$request
本轮回复：${reply.take(500)}

判断：用户要的结果是否已经交付、这件事是否已经完成？只输出 JSON：
{"done":true,"reason":"一句话说明"} 或 {"done":false,"reason":"还差什么"}
判定标准：
- 结果已给出/事情已办妥/用户明确表示不用了 → true；
- 只是询问进展、解释失败、等待用户决定、还缺条件 → false。
""".trimIndent()
        val res = client.chat(cfg, listOf(ChatMessage("system", "你是任务判定器，只输出 JSON。"), ChatMessage("user", prompt)), false)
        if (res !is LlmResult.Success) return false
        val start = res.text.indexOf('{')
        val end = res.text.lastIndexOf('}')
        if (start < 0 || end <= start) return false
        val obj = runCatching { JSONObject(res.text.substring(start, end + 1)) }.getOrNull() ?: return false
        val done = obj.optBoolean("done", false)
        if (done) {
            db.updateTask(taskId, status = "done")
            db.addTaskRecord(taskId, request, "", "〔自动判定完成〕" + obj.optString("reason"))
            runCatching { onTaskDone?.invoke(task.title) }
        }
        return done
    }

    /** 给模型看的一行式清单 */
    fun render(limit: Int = 12): String = ordered().take(limit).joinToString("\n") { t ->
        "#${t.id} [${when (t.priority) { 0 -> "P0"; 2 -> "P2"; else -> "P1" }}·${if (t.kind == "proactive") "主动" else "普通"}] ${t.title}" +
            (if (t.deps.isBlank()) "" else "（依赖：${t.deps}）") + " 〔${t.status}〕"
    }

    /**
     * 用新输入对账任务清单。返回给用户看的变更摘要；失败时回退到“直接新增一条”。
     */
    data class SyncResult(val summary: String, val taskId: Long?)

    fun sync(cfg: ModelConfig?, userText: String): SyncResult {
        val existing = render(30)
        if (cfg == null) {
            val id = db.addTask("normal", userText.take(30), userText, "")
            return SyncResult("已新增任务：${userText.take(30)}", id)
        }
        val prompt = """
你是任务规划器。已有清单：
${existing.ifBlank { "（空）" }}

用户刚说：$userText

请判断这件事应如何落到清单里，只输出一个 JSON，不要解释：
{"ops":[{"op":"add","kind":"normal|proactive","title":"简短标题","detail":"具体要求","deps":["依赖的任务标题"],"trigger":"daily 08:00 或 2026-11-25 08:00","priority":0},
        {"op":"update","id":3,"title":"新标题","detail":"新要求","kind":"...","deps":[...],"status":"pending|doing|done","trigger":"daily 08:00"},
        {"op":"delete","id":5,"reason":"为什么删/合并"}]}
规则：
- 同一件事只说进度、改要求 → update；说法与旧任务重复或冲突 → update 覆盖或 delete 旧的，不要两条并存；
- 用户表示“已经好了 / 不用了 / 取消了” → 对该任务 delete；
- 用户明确要求“提醒我/每天/到点/主动告诉我” → kind=proactive；
- deps 写已有任务的标题，没有则空数组；
- priority：0=紧急（用户说“赶紧/马上/今天必须”），1=普通（默认），2=可延后（“有空再说/不急”）；
- 只有用户明确指定时间（“明天 9 点”“每天 8 点”）才填 trigger：重复用 "daily HH:mm"，一次用 "yyyy-MM-dd HH:mm"，没说时间就不填；
- 没有问题就输出 {"ops":[]}。
""".trimIndent()
        val res = client.chat(cfg, listOf(ChatMessage("system", "你是任务规划器，只输出 JSON。"), ChatMessage("user", prompt)), false)
        if (res !is LlmResult.Success) {
            val id = db.addTask("normal", userText.take(30), userText, "")
            return SyncResult("模型不可用，已按原话新增任务", id)
        }
        val json = parseJson(res.text) ?: run {
            val id = db.addTask("normal", userText.take(30), userText, "")
            return SyncResult("未解析出任务变更，已按原话新增任务", id)
        }
        val ops = json.optJSONArray("ops") ?: JSONArray()
        val notes = mutableListOf<String>()
        var primaryId: Long? = null
        for (i in 0 until ops.length()) {
            val o = ops.optJSONObject(i) ?: continue
            when (o.optString("op")) {
                "add" -> {
                    val title = o.optString("title").take(60)
                    if (title.isBlank()) continue
                    val kind = if (o.optString("kind") == "proactive") "proactive" else "normal"
                    val deps = o.optJSONArray("deps")?.let { arr ->
                        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.joinToString(",")
                    }.orEmpty()
                    val trg = parseTrigger(o.optString("trigger"))
                    val newId = db.addTask(kind, title, o.optString("detail"), deps,
                        triggerAt = trg?.first ?: 0L, repeatRule = trg?.second.orEmpty(),
                        priority = o.optInt("priority", 1))
                    if (primaryId == null) primaryId = newId
                    notes.add("新增${if (kind == "proactive") "主动" else ""}任务：$title" +
                        (trg?.let { "（${if (it.second == "daily") "每天 " else ""}${fmt(it.first)} 触发）" } ?: ""))
                }
                "update" -> {
                    val id = o.optLong("id", -1)
                    if (id <= 0) continue
                    if (primaryId == null) primaryId = id
                    db.updateTask(
                        id,
                        title = o.optString("title").takeIf { it.isNotBlank() }?.take(60),
                        detail = o.optString("detail").takeIf { it.isNotBlank() },
                        kind = o.optString("kind").takeIf { it == "proactive" || it == "normal" },
                        deps = o.optJSONArray("deps")?.let { arr ->
                            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.joinToString(",")
                        },
                        status = o.optString("status").takeIf { it.isNotBlank() },
                        triggerAt = parseTrigger(o.optString("trigger"))?.first,
                        repeatRule = parseTrigger(o.optString("trigger"))?.second,
                        priority = if (o.has("priority")) o.optInt("priority", 1) else null
                    )
                    notes.add("更新任务 #$id")
                }
                "delete" -> {
                    val id = o.optLong("id", -1)
                    if (id > 0) { db.deleteTask(id); notes.add("删除任务 #$id（${o.optString("reason")}）") }
                }
            }
        }
        return SyncResult(notes.joinToString("；").ifBlank { "任务清单无需变更" }, primaryId)
    }

    /** 解析 "daily 08:00" / "2026-11-25 08:00" → (下一次触发毫秒, 重复规则) */
    fun parseTrigger(raw: String): Pair<Long, String>? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("daily")) {
            val hm = t.removePrefix("daily").trim().split(":")
            val h = hm.getOrNull(0)?.toIntOrNull() ?: return null
            val m = hm.getOrNull(1)?.toIntOrNull() ?: 0
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, m)
                set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            }
            if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
            return cal.timeInMillis to "daily"
        }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
        return runCatching { fmt.parse(t)!!.time to "once" }.getOrNull()
    }

    fun fmt(millis: Long): String =
        java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(millis))

    private fun parseJson(text: String): JSONObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try { JSONObject(text.substring(start, end + 1)) } catch (e: Exception) { null }
    }
}
