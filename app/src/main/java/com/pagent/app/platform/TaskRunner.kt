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
import com.pagent.app.core.task.TaskGraph

/** 到点任务的执行器：起一轮完整的 Agent 循环，把结果推通知，按需续排下一次。 */
object TaskRunner {
    const val ACTION_TASK_RESULT = "com.pagent.app.TASK_RESULT"

    private fun nodes(db: Db): List<TaskGraph.Node> =
        db.tasks().map { TaskGraph.Node(it.id, it.title, TaskGraph.parseDeps(it.deps), it.status) }

    /** 入队执行；依赖没满足就先挂起，等上游完成再放行 */
    fun enqueue(context: Context, taskId: Long) {
        val app = context.applicationContext
        val db = Db(app)
        val task = db.taskById(taskId) ?: return
        val all = nodes(db)
        val node = all.firstOrNull { it.id == taskId } ?: return
        val blocked = TaskGraph.blockedBy(node, all)
        if (blocked.isNotEmpty()) {
            db.updateTask(taskId, status = "blocked")
            // 兜底：上游万一没被解锁，10 分钟后再看一次
            TaskScheduler.schedule(app, taskId, System.currentTimeMillis() + 10 * 60 * 1000L)
            return
        }
        if (task.status == "blocked") db.updateTask(taskId, status = "pending")
        val pri = if (task.priority == 0) AgentQueue.Pri.PROACTIVE else AgentQueue.Pri.BACKGROUND
        AgentQueue.submit(pri, "任务：${task.title}", "task-$taskId") { checkpoint -> run(app, taskId, checkpoint) }
    }

    /** 上游完成后放行下游：把被它卡住的任务改回 pending 并立刻排队 */
    fun releaseDependents(context: Context, doneTitle: String) {
        val app = context.applicationContext
        val db = Db(app)
        TaskGraph.dependentsOf(doneTitle, nodes(db)).forEach { dep ->
            val stillBlocked = TaskGraph.blockedBy(
                TaskGraph.Node(dep.id, dep.title, dep.deps, dep.status), nodes(db)
            )
            if (stillBlocked.isEmpty()) {
                db.updateTask(dep.id, status = "pending")
                db.taskById(dep.id)?.let { t ->
                    db.updateTask(dep.id, triggerAt = System.currentTimeMillis())
                    enqueue(app, dep.id)
                }
            }
        }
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

        val now = System.currentTimeMillis()
        db.updateTask(task.id, lastRun = now)
        if (ok) {
            db.updateTask(task.id, retryCount = 0, status = if (task.repeatRule.isNotBlank()) "pending" else "done")
            // 下游解锁：依赖本任务的任务现在可以跑了
            runCatching { releaseDependents(context, task.title) }
            Notifications.postAlert(
                context, "任务已完成：" + task.title,
                result.ifBlank { "已执行，无文字结果。" }, 4000 + taskId.toInt()
            )
        } else {
            val retried = task.retryCount + 1
            if (retried <= task.maxRetry) {
                val waitMs = TaskGraph.backoffMillis(retried - 1)
                db.updateTask(task.id, retryCount = retried, status = "pending", triggerAt = now + waitMs)
                TaskScheduler.schedule(context.applicationContext, task.id, now + waitMs)
                Notifications.postAlert(
                    context, "任务失败，稍后重试：" + task.title,
                    (result.ifBlank { "没有拿到结果。" }) + "\n第 $retried/${task.maxRetry} 次重试，约 ${waitMs / 60000} 分钟后。",
                    4000 + taskId.toInt()
                )
            } else {
                db.updateTask(task.id, status = "failed", retryCount = retried)
                Notifications.postAlert(
                    context, "任务已失败：" + task.title,
                    (result.ifBlank { "重试后仍未拿到结果。" }) + "\n已重试 ${task.maxRetry} 次，可在任务页手动重跑。",
                    4000 + taskId.toInt()
                )
            }
        }

        runCatching {
            context.sendBroadcast(
                android.content.Intent(ACTION_TASK_RESULT)
                    .setPackage(context.packageName)
                    .putExtra("title", task.title)
                    .putExtra("result", result.ifBlank { "已执行，无文字结果。" })
                    .putExtra("task_id", task.id)
            )
        }

        // 只有真的跑成了才续排下一次；失败的走上面的退避重试
        if (ok) {
            val next = TaskScheduler.nextOccurrence(task.triggerAt, task.repeatRule, System.currentTimeMillis())
            if (next > 0) {
                db.updateTask(task.id, triggerAt = next)
                TaskScheduler.schedule(context, task.id, next)
            }
        }
    }
}
