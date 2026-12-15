package com.pagent.app.core.agent

import com.pagent.app.core.llm.ChatMessage
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.llm.LlmResult
import com.pagent.app.core.llm.ModelConfig
import com.pagent.app.core.storage.Db
import org.json.JSONObject

interface AgentListener {
    fun onAssistant(text: String)
    fun onToolEvent(line: String)
    fun onError(message: String)

    /** 流式增量（仅对话主循环的非工具回复会走这里）。默认空实现，不影响后台任务 */
    fun onAssistantDelta(delta: String) {}
}

class AgentRuntime(
    private val db: Db,
    private val client: LlmClient,
    private val tools: Tools,
    private val evolution: EvolutionEngine,
    private val settings: com.pagent.app.core.SettingsStore? = null
) {
    private val maxSteps = 6

    fun buildSystemPrompt(): String {
        val sb = StringBuilder(Prompts.BASE)
        db.currentPrompt("persona")?.takeIf { it.isNotBlank() }?.let {
            sb.append("\n\n用户认可的人格补充规则：\n").append(it)
        }
        val skills = db.skills(true)
        if (skills.isNotEmpty()) {
            sb.append("\n\n可用技能（需要时用 skill_read 读取全文）：\n")
            skills.forEach { sb.append("- ${it.name}：${it.description}\n") }
        }
        val all = tools.specs()
        sb.append("\n\n常用工具（可直接调用）：\n")
        all.filter { it.tier == 0 }.forEach { sb.append("- ${it.name}(${it.args})：${it.desc}\n") }
        val extended = all.filter { it.tier > 0 }
        if (extended.isNotEmpty()) {
            sb.append("\n扩展工具（默认只给名称，需要时先用 tool_load 取参数再调用）：\n")
            extended.forEach { sb.append("- ${it.name}：${it.desc.take(26)}\n") }
        }
        tools.dynamicSpecs().forEach { sb.append("- ${it.name}：${it.desc}\n") }
        val taskList = com.pagent.app.core.task.TaskManager(db, client).render(12)
        if (taskList.isNotBlank()) {
            sb.append("\n\n当前任务清单（已按优先级排序：主动任务 > 普通任务；无依赖按输入时间排序，有依赖排在依赖任务之后）：\n")
            sb.append(taskList)
            sb.append("\n回答时若涉及待办，以该顺序为准；不要自行编造清单里没有的任务。")
        }
        val mem = db.topMemories(12)
        if (mem.isNotEmpty()) {
            sb.append("\n\n关于用户的已知信息（按需使用，不要全部复述）：\n")
            mem.forEach { sb.append("- [${it.kind}] ${it.text}\n") }
        }
        sb.append("\n\n历史记录：每轮任务都以「任务 id + 时间 + 原始请求 + 工具调用 + 回复」存档，保留期由用户设置。" +
            " 需要回忆以前做过什么、查过什么、结果如何时，用 history_grep 检索历史记录。")
        sb.append("\n\n复杂度分级：一步步就能查到的，自己做；需要多次检索、比对、汇总，或者会把中间过程撑满上下文的，" +
            "用 spawn_subagent 派给子智能体，brief 里写清目标、范围、验收标准，拿回结论再回答用户。子智能体只能读不能写。")
        sb.append("\n\n工具结果的读法：\n")
        sb.append("- 〔无结果〕确实没有数据。换条件或直接告诉用户没有，不要用同一参数反复调用。\n")
        sb.append("- 〔失败〕调用失败。换参数、换方式或换工具；原样重试只会再失败一次。\n")
        sb.append("- 〔长结果〕内容太长已存成文件。先用给的开头预览判断够不够，不够再用 fs_read 读那个文件。\n")
        sb.append("- 〔已执行〕这个动作本轮已经做过，系统没有重复执行，直接用当时的结果。\n")
        sb.append("\n长任务与监控：要长期盯着某个条件（降价、库存、页面更新），用 monitor_add 建一条监控，" +
            "交给系统定时检查，命中时才叫你。不要用定时任务每小时跑一轮的方式盯价格。")
        sb.append("\n\n").append(Prompts.TOOL_PROTOCOL_HINT)
        return sb.toString()
    }

    fun run(
        cfg: ModelConfig,
        convId: Long,
        userText: String,
        imageDataUrl: String?,
        listener: AgentListener,
        maxStepsOverride: Int? = null,
        taskIdSupplier: (() -> Long?)? = null,
        checkpoint: () -> Boolean = { false },
        resumeRunId: Long = 0,
        streaming: Boolean = false
    ): Boolean = try {
        runInternal(cfg, convId, userText, imageDataUrl, listener, maxStepsOverride, taskIdSupplier, checkpoint, resumeRunId, streaming)
    } catch (e: Throwable) {
        listener.onError("执行异常：" + (e.message ?: e.javaClass.simpleName))
        false
    }

    private fun runInternal(
        cfg: ModelConfig,
        convId: Long,
        userText: String,
        imageDataUrl: String?,
        listener: AgentListener,
        maxStepsOverride: Int?,
        taskIdSupplier: (() -> Long?)?,
        checkpoint: () -> Boolean,
        resumeRunId: Long,
        streaming: Boolean
    ): Boolean {
        val limit = maxStepsOverride ?: maxSteps
        // 主 agent 才能派生（子 agent 内 SubAgent.canSpawn 会拒绝嵌套）
        tools.subAgentRunner = { brief ->
            SubAgent.run(cfg, brief, db, client, tools, checkpoint)
        }
        val toolLog = StringBuilder()
        val resume = if (resumeRunId > 0) db.runById(resumeRunId) else null
        val msgs = mutableListOf<ChatMessage>()
        msgs.add(ChatMessage("system", buildSystemPrompt()))

        // runId：本轮执行记录 id，用于崩溃后恢复
        var runId = resume?.id ?: 0L
        var step = 0

        if (resume != null) {
            // 从库里重建本轮上下文：已完成步骤的工具结果原样复用，写操作不会被重放
            val saved = Workflow.rebuild(db.steps(resumeRunId))
            db.bumpAttempt(resumeRunId)
            saved.forEach { msgs.add(ChatMessage(it.role, it.content)) }
            if (saved.lastOrNull()?.role == "assistant") {
                val probe = "上一步工具调用的结果没有落库，可能有副作用（上一步输出：${saved.last().content.take(60)}）。" +
                    "继续之前先用只读方式核对当前实际状态，已有结果就不要再重复执行写操作。"
                msgs.add(ChatMessage("user", probe))
                db.appendStep(resumeRunId, saved.lastOrNull()?.idx?.plus(1) ?: 1, "user", probe)
            }
            step = Workflow.nextStep(db.steps(resumeRunId))
            listener.onToolEvent(Workflow.resumeLabel(resume))
        } else {
            db.addMessage(convId, "user", userText)
            msgs.addAll(ConversationMemory.buildMessages(db, convId))
            if (imageDataUrl != null) {
                // 图片只在当轮首条用户消息上带，历史里的图片不再重复上传
                for (i in msgs.indices.reversed()) {
                    if (msgs[i].role == "user") { msgs[i] = ChatMessage("user", msgs[i].text, imageDataUrl); break }
                }
            }
            runId = db.startRun(convId, taskIdSupplier?.invoke() ?: 0L, "chat", userText, imageDataUrl, limit)
        }

        taskIdSupplier?.invoke()?.takeIf { it > 0 }?.let { tid ->
            runCatching { db.updateTask(tid, status = "doing") }
        }
        var emptyRetries = 0
        var lastToolText = ""
        while (step < limit) {
            if (checkpoint()) {
                db.finishRun(runId, Workflow.INTERRUPTED, "用户抢占")
                listener.onError("已让出：用户有新指令，本轮先停下")
                if (taskIdSupplier?.invoke()?.let { it > 0 } == true) {
                    runCatching { db.updateTask(taskIdSupplier.invoke()!!, status = "pending") }
                }
                return false
            }
            val res = if (streaming) {
                val filter = StreamFilter { piece -> listener.onAssistantDelta(piece) }
                val r = client.chatStream(cfg, msgs, imageDataUrl != null && step == 0) { piece -> filter.feed(piece) }
                filter.finish()
                r
            } else {
                client.chat(cfg, msgs, imageDataUrl != null && step == 0)
            }
            if (res is LlmResult.Failure) {
                db.finishRun(runId, Workflow.FAILED, res.message.take(200))
                listener.onError(res.message)
                return false
            }
            val text = (res as LlmResult.Success).text.trim()
            val visible = cleanText(text)
            val call = parseToolCall(text)
            if (call == null) {
                val shown = visible.ifBlank { text }
                if (shown.isBlank()) {
                    emptyRetries++
                    if (emptyRetries <= 2) {
                        msgs.add(ChatMessage("assistant", text.ifBlank { "（空）" }))
                        msgs.add(ChatMessage("user", "你刚才没有输出任何可见内容。请直接用自然语言给出答复；如果是因为工具失败无法完成，就说明失败原因。" ))
                        step++
                        continue
                    }
                    db.finishRun(runId, Workflow.FAILED, "连续空回复")
                    listener.onError("模型连续返回空内容，本轮没有结果，请重试或换模型")
                    return false
                }
                db.addMessage(convId, "assistant", shown)
                MemoryExtractor.extract(db, userText, shown, cfg, client)
                val tid = taskIdSupplier?.invoke() ?: 0L
                db.addTaskRecord(tid, userText, toolLog.toString(), shown)
                if (tid > 0) {
                    runCatching { db.updateTask(tid, status = "pending") }
                    runCatching {
                        if (com.pagent.app.core.task.TaskManager(db, client).judgeDone(cfg, tid, userText, shown)) {
                            listener.onToolEvent("任务 #$tid 已完成，已从任务列表移除")
                        }
                    }
                }
                db.finishRun(runId, Workflow.DONE)
                listener.onAssistant(shown)
                ConversationMemory.maybeCompressAsync(db, convId, cfg, client)
                maybeEvolve(cfg, convId)
                return true
            }
            val name = call.first
            val args = call.second
            lastToolText = text
            val result = if (tools.requiresConfirm(name) &&
                !ConfirmationGate.ask(name, "需要你确认", tools.describe(name, args))
            ) {
                "用户未同意该操作，已取消（${name}）。不要重复尝试，改为说明需要用户手动完成。"
            } else {
                executeGuarded(name, args, runId, step)
            }
            toolLog.append("- ").append(name).append("(").append(args.toString().take(200)).append(") → ")
                .append(result.take(600).replace("\n", " ")).append("\n")
            val line = "$name → ${result.take(120).replace("\n", " ")}"
            db.addMessage(convId, "tool", "[$name] $result")
            listener.onToolEvent(line)
            db.appendStep(runId, step, "assistant", text)
            db.appendStep(runId, step, "user", "工具结果（$name）：\n${result.take(3000)}\n\n如果目标已经完成，不要再调用工具，直接用自然语言给出最终答复；只有确实还需要下一件工具时，才输出单行 JSON：{\"tool\":\"名称\",\"args\":{...}}。禁止使用 DSML、XML、<tool_call> 等其它调用格式。")
            step++
        }
        // 收尾：模型在最后一次工具调用后没有继续开口，强制要一个纯文本结论
        if (lastToolText.isNotBlank()) {
            val closing = msgs + ChatMessage(
                "user",
                "不要再调用任何工具。请基于以上全部工具结果，用一两句话说明最终结论或当前状态；只输出自然语言，不要 JSON。"
            )
            val res2 = client.chat(cfg, closing, false)
            if (res2 is LlmResult.Success) {
                val finalText = res2.text.trim().let { t ->
                    // 万一它还在输出 JSON，剥掉工具行，保留其余文字
                    val jsonLine = t.lines().map { it.trim() }.firstOrNull { it.startsWith("{") && it.endsWith("}") }
                    if (jsonLine != null) t.lines().filter { it.trim() != jsonLine }.joinToString("\n").trim() else t
                }
                if (finalText.isNotBlank()) {
                    db.addMessage(convId, "assistant", finalText)
                    MemoryExtractor.extract(db, userText, finalText, cfg, client)
                    val tid = taskIdSupplier?.invoke() ?: 0L
                    db.addTaskRecord(tid, userText, toolLog.toString(), finalText)
                    if (tid > 0) {
                        runCatching { db.updateTask(tid, status = "pending") }
                        runCatching {
                            if (com.pagent.app.core.task.TaskManager(db, client).judgeDone(cfg, tid, userText, finalText)) {
                                listener.onToolEvent("任务 #$tid 已完成，已从任务列表移除")
                            }
                        }
                    }
                    db.finishRun(runId, Workflow.DONE)
                    listener.onAssistant(finalText)
                    return true
                }
            }
            db.finishRun(runId, Workflow.FAILED, "达到步数上限")
            listener.onError("已达到单轮工具调用上限（$limit 步）")
            return false
        }
        db.finishRun(runId, Workflow.FAILED, "达到步数上限")
        listener.onError("已达到单轮工具调用上限（$limit 步）")
        return false
    }

    /**
     * 执行一个工具，顺带做两件事：
     * 1. 副作用幂等：短信/邮件/日程这类改不了的动作，同一轮里不重复发出
     * 2. 结果归一化：标注「无结果 / 失败 / 长结果」，长结果落盘只留预览
     */
    private fun executeGuarded(name: String, args: JSONObject, runId: Long, step: Int): String {
        val raw: String
        if (Idempotency.guarded(name)) {
            val key = Idempotency.key(runId, name, args)
            val prior = db.sideEffect(key)?.let {
                Idempotency.Prior(it.status, it.attempts, it.result)
            }
            raw = when (Idempotency.decide(prior)) {
                Idempotency.Decision.REUSE -> Idempotency.reuseNotice(prior?.result.orEmpty())
                Idempotency.Decision.BLOCK -> Idempotency.blockNotice(name)
                Idempotency.Decision.EXECUTE -> {
                    db.sideEffectBegin(key, name, args.toString())
                    val text = runTool(name, args)
                    if (ToolResult.isFailure(text)) db.sideEffectFailed(key, text) else db.sideEffectDone(key, text)
                    if (prior == null) text else Idempotency.retryNotice() + "\n" + text
                }
            }
        } else {
            raw = runTool(name, args)
        }
        return ToolResult.normalize(name, raw, tools.sandboxDir(), "run${runId}_s$step")
    }

    private fun runTool(name: String, args: JSONObject): String =
        try { tools.execute(name, args) } catch (e: Throwable) { "工具异常：${e.message ?: e.javaClass.simpleName}" }

    /** 轻量路由档：不注入工具说明，一轮直接回答（闲聊、解释、翻译） */
    fun runQuick(
        cfg: ModelConfig,
        convId: Long,
        userText: String,
        imageDataUrl: String?,
        listener: AgentListener,
        streaming: Boolean = false
    ): Boolean {
        val runId = db.startRun(convId, 0L, "quick", userText, imageDataUrl, 1)
        val msgs = mutableListOf<ChatMessage>()
        msgs.add(ChatMessage("system", quickSystemPrompt()))
        db.addMessage(convId, "user", userText)
        msgs.addAll(ConversationMemory.buildMessages(db, convId))
        if (imageDataUrl != null) {
            for (i in msgs.indices.reversed()) {
                if (msgs[i].role == "user") { msgs[i] = ChatMessage("user", msgs[i].text, imageDataUrl); break }
            }
        }
        val res = if (streaming) {
            client.chatStream(cfg, msgs, imageDataUrl != null) { listener.onAssistantDelta(it) }
        } else {
            client.chat(cfg, msgs, imageDataUrl != null)
        }
        if (res is LlmResult.Failure) {
            db.finishRun(runId, Workflow.FAILED, res.message.take(200))
            listener.onError(res.message)
            return false
        }
        val text = (res as LlmResult.Success).text.trim()
        if (text.isBlank()) {
            db.finishRun(runId, Workflow.FAILED, "空回复")
            listener.onError("模型没有返回内容，请重试")
            return false
        }
        db.addMessage(convId, "assistant", text)
        db.addTaskRecord(0L, userText, "", text)
        db.finishRun(runId, Workflow.DONE)
        listener.onAssistant(text)
        MemoryExtractor.extract(db, userText, text, cfg, client)
        ConversationMemory.maybeCompressAsync(db, convId, cfg, client)
        return true
    }

    /** 轻量档用的提示词：不带工具清单和任务清单，省 token 也省时延 */
    private fun quickSystemPrompt(): String {
        val sb = StringBuilder(Prompts.BASE.substringBefore("工具调用协议"))
        db.currentPrompt("persona")?.takeIf { it.isNotBlank() }?.let {
            sb.append("\n\n用户认可的人格补充规则：\n").append(it)
        }
        val mem = db.topMemories(6)
        if (mem.isNotEmpty()) {
            sb.append("\n\n关于用户的已知信息（按需使用）：\n")
            mem.forEach { sb.append("- [${it.kind}] ${it.text}\n") }
        }
        sb.append("\n\n直接回答，不要输出任何 JSON 或工具调用。如果用户其实是要你办事（查数据、动手机、建任务），先说一句「这个需要我来操作」，然后给出你能做的下一步。")
        return sb.toString()
    }

    private fun maybeEvolve(cfg: ModelConfig, convId: Long) {
        if (settings != null && !settings.evolutionEnabled) return
        try {
            val recent = db.messages(convId).takeLast(6).joinToString("\n") { "${it.role}: ${it.content}" }
            evolution.reflect(cfg, recent)
        } catch (e: Exception) {
            // 演化失败不影响主流程
        }
    }

    private fun parseToolCall(text: String): Pair<String, JSONObject>? {
        // 1) 约定格式：单行 {"tool":"x","args":{...}}
        val line = text.lines().map { it.trim() }.firstOrNull { it.startsWith("{") && it.endsWith("}") }
        if (line != null) {
            runCatching {
                val obj = JSONObject(line)
                val name = obj.optString("tool")
                if (name.isNotBlank()) return name to (obj.optJSONObject("args") ?: JSONObject())
            }
        }
        // 2) DSML（DeepSeek 新版）：<||DSML||invoke name="x"> ... <||DSML||parameter name="args">...</...parameter>
        val dsml = Regex("""invoke\s+name=["']([A-Za-z0-9_\-]+)["']""").find(text)
        if (dsml != null) {
            val name = dsml.groupValues[1]
            val args = JSONObject()
            Regex("""parameter\s+name=["']([A-Za-z0-9_\-]+)["'][^>]*>([\s\S]*?)</""").findAll(text).forEach { m ->
                val key = m.groupValues[1]
                val raw = m.groupValues[2].trim()
                if (raw.startsWith("{")) {
                    runCatching {
                        val inner = JSONObject(raw)
                        val it = inner.keys()
                        while (it.hasNext()) { val k = it.next(); args.put(k, inner.get(k)) }
                    }
                } else if (key != "args") {
                    args.put(key, raw)
                }
            }
            if (args.length() == 0 && name == "weather") {
                Regex("""\{([^{}]*)\}""").find(text)?.let { m ->
                    runCatching { JSONObject(m.value).keys().forEach { k -> args.put(k, JSONObject(m.value).get(k)) } }
                }
            }
            if (name.isNotBlank()) return name to args
        }
        // 3) OpenAI 风格：{"name":"x","arguments":{...}}
        val alt = Regex("""\{"name"\s*:\s*"([A-Za-z0-9_\-]+)"\s*,\s*"arguments"\s*:\s*(\{[\s\S]*?\})\s*\}""").find(text)
        if (alt != null) {
            return runCatching { alt.groupValues[1] to JSONObject(alt.groupValues[2]) }.getOrNull()
        }
        // 4) 函数式：weather({"city":"北京"})
        val fname = Regex("""^\s*([A-Za-z0-9_\-]+)\s*\((\{.*\})\)""", RegexOption.MULTILINE).find(text)
        if (fname != null) {
            return runCatching { fname.groupValues[1] to JSONObject(fname.groupValues[2]) }.getOrNull()
        }
        return null
    }

    private fun cleanText(raw: String): String {
        var t = raw
        t = Regex("""<\|?\|?DSML\|?\|?[^>]*>""").replace(t, "")
        t = t.replace("</", "").replace(">", "")
        t = Regex("""<\|?\|?[A-Za-z]+\|?\|?>""").replace(t, "")
        // 兜底：上游把 JSON null 当正文灌下来时会堆成 "nullnullnull…"
        t = Regex("""^(?:null\s*){3,}""").replace(t, "")
        return t.trim()
    }
}
