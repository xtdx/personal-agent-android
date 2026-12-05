package com.pagent.app.platform

import android.content.Context
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.agent.AgentQueue
import com.pagent.app.core.agent.AgentRuntime
import com.pagent.app.core.agent.ConfirmationGate
import com.pagent.app.core.agent.EvolutionEngine
import com.pagent.app.core.agent.Tools
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.sandbox.Sandbox
import com.pagent.app.core.storage.Db

/** 到点任务的执行器：起一轮完整的 Agent 循环，把结果推通知，按需续排下一次。 */
object TaskRunner {
    const val ACTION_TASK_RESULT = "com.pagent.app.TASK_RESULT"

    /** 入队执行；优先级 0 的走 PROACTIVE（可被用户消息抢占） */
    fun enqueue(context: Context, taskId: Long) {
        val app = context.applicationContext
        val db = Db(app)
        val task = db.taskById(taskId) ?: return
        val pri = if (task.priority == 0) AgentQueue.Pri.PROACTIVE else AgentQueue.Pri.BACKGROUND
        AgentQueue.submit(pri, "任务：${task.title}", "task-$taskId") { checkpoint -> run(app, taskId, checkpoint) }
    }

    fun run(context: Context, taskId: Long, checkpoint: () -> Boolean = { false }) {
        val db = Db(context)
        val task = db.taskById(taskId) ?: return
        val settings = SettingsStore(context)
        val cfg = settings.load()
        if (cfg == null) {
            Notifications.postAlert(context, "任务未执行：${task.title}", "还没有配置模型，无法执行。", 4000 + taskId.toInt())
            return
        }
        val convId = db.createConversation("任务：${task.title}")
        db.addMessage(convId, "user", "[定时触发] ${task.title}")
        val client = LlmClient()
        val tools = Tools(context, db, Sandbox(context.filesDir, settings.sandboxStrict), settings)
        val runtime = AgentRuntime(db, client, tools, EvolutionEngine(client, db), settings)

        val prompt = buildString {
            append("现在是计划时间，请执行任务：").append(task.title)
            if (task.detail.isNotBlank()) append("\n具体要求：").append(task.detail)
            append("\n请直接调用需要的工具把事情做完，最后用一两句话说明结果。")
            append("\n如果必须由用户本人确认或操作，就说明卡在哪一步。")
        }

        var result = ""
        val listener = object : com.pagent.app.core.agent.AgentListener {
            override fun onAssistant(text: String) { result = text }
            override fun onToolEvent(line: String) {
                // 后台任务不展示中间步骤，只在最终结果里体现
            }
            override fun onError(message: String) { if (result.isBlank()) result = "执行出错：$message" }
        }

        val ok = if (task.allowWrite) {
            ConfirmationGate.withAutoApprove { runtime.run(cfg, convId, prompt, null, listener, maxStepsOverride = 10, taskIdSupplier = { task.id }, checkpoint = checkpoint) }
        } else {
            runtime.run(cfg, convId, prompt, null, listener, maxStepsOverride = 10, taskIdSupplier = { task.id }, checkpoint = checkpoint)
        }

        db.updateTask(task.id, lastRun = System.currentTimeMillis(), status = if (task.repeatRule.isNotBlank()) "pending" else "done")
        Notifications.postAlert(
            context,
            (if (ok) "任务已完成：" else "任务未完成：") + task.title,
            result.ifBlank { "已执行，无文字结果。" },
            4000 + taskId.toInt()
        )

        runCatching {
            context.sendBroadcast(
                android.content.Intent(ACTION_TASK_RESULT)
                    .setPackage(context.packageName)
                    .putExtra("title", task.title)
                    .putExtra("result", result.ifBlank { "已执行，无文字结果。" })
                    .putExtra("task_id", task.id)
            )
        }

        val next = TaskScheduler.nextOccurrence(task.triggerAt, task.repeatRule, System.currentTimeMillis())
        if (next > 0) {
            db.updateTask(task.id, triggerAt = next)
            TaskScheduler.schedule(context, task.id, next)
        }
    }
}
