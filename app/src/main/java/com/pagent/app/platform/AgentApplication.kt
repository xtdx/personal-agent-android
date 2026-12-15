package com.pagent.app.platform

import android.app.Application
import android.content.Context
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.agent.AgentListener
import com.pagent.app.core.agent.AgentQueue
import com.pagent.app.core.agent.AgentRuntime
import com.pagent.app.core.agent.ConfirmationGate
import com.pagent.app.core.agent.EvolutionEngine
import com.pagent.app.core.agent.Tools
import com.pagent.app.core.agent.Workflow
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.sandbox.Sandbox
import com.pagent.app.core.storage.Db

/**
 * 进程入口。只做一件事：把上次没跑完的执行（runs.status = running 且属于旧进程）捡回来。
 *
 * 进程被系统杀掉时，run 会停在 running；这里按「updated_at 早于本次启动时刻」判定为中断，
 * 重新入队从断点继续。已完成步骤的工具结果从 run_steps 读回，写操作不会重放。
 */
class AgentApplication : Application() {

    private val bootAt = System.currentTimeMillis()

    override fun onCreate() {
        super.onCreate()
        // 任务完成即放行依赖它的下游任务
        com.pagent.app.core.task.TaskManager.onTaskDone = { title ->
            runCatching { TaskRunner.releaseDependents(this, title) }
        }
        Thread({
            runCatching { recover() }
        }, "workflow-recover").apply { isDaemon = true }.start()
        // 监控任务在进程重启后也要继续轮询，否则闹钟会丢
        Thread({
            runCatching { MonitorScheduler.rescheduleAll(this, Db(this)) }
        }, "monitor-rearm").apply { isDaemon = true }.start()
    }

    private fun recover() {
        val db = Db(this)
        val running = db.runsByStatus(Workflow.RUNNING)
        if (running.isEmpty()) return

        // 没有继续价值的（超次数 / 超步数）直接收尾，避免永远挂在 running
        Workflow.giveUp(running, bootAt).forEach {
            db.finishRun(it.id, Workflow.FAILED, "进程重启且不可恢复（尝试 ${it.attempt} 次）")
        }

        val todo = Workflow.resumable(running, bootAt)
        if (todo.isEmpty()) return

        val settings = SettingsStore(this)
        val cfg = settings.load()
        if (cfg == null) {
            // 没有模型配置就先留着，等用户配好下次启动再捡（不标失败，保留上下文）
            return
        }

        todo.forEach { run ->
            AgentQueue.submit(
                AgentQueue.Pri.BACKGROUND,
                Workflow.resumeLabel(run),
                "resume-${run.id}"
            ) { checkpoint ->
                resumeOne(this, db, settings, cfg, run, checkpoint)
            }
        }
    }

    private fun resumeOne(
        context: Context,
        db: Db,
        settings: SettingsStore,
        cfg: com.pagent.app.core.llm.ModelConfig,
        run: Workflow.RunData,
        checkpoint: () -> Boolean
    ) {
        val client = LlmClient()
        val tools = Tools(context, db, Sandbox(context.filesDir, settings.sandboxStrict), settings)
        val runtime = AgentRuntime(db, client, tools, EvolutionEngine(client, db), settings)

        var result = ""
        val listener = object : AgentListener {
            override fun onAssistant(text: String) { result = text }
            override fun onToolEvent(line: String) { }
            override fun onError(message: String) { if (result.isBlank()) result = "恢复执行出错：$message" }
        }

        val ok = runCatching {
            if (run.taskId > 0 && db.taskById(run.taskId)?.allowWrite == true) {
                ConfirmationGate.withAutoApprove {
                    runtime.run(
                        cfg, run.convId, run.userText, run.imageUrl, listener,
                        maxStepsOverride = run.budget, taskIdSupplier = { run.taskId },
                        checkpoint = checkpoint, resumeRunId = run.id
                    )
                }
            } else {
                runtime.run(
                    cfg, run.convId, run.userText, run.imageUrl, listener,
                    maxStepsOverride = run.budget, taskIdSupplier = { run.taskId },
                    checkpoint = checkpoint, resumeRunId = run.id
                )
            }
        }.getOrElse {
            db.finishRun(run.id, Workflow.FAILED, it.message ?: "恢复失败")
            false
        }

        runCatching {
            Notifications.postAlert(
                context,
                if (ok) "已接着上次继续完成" else "上次未完成的执行没有跑完",
                result.ifBlank { "执行记录 #${run.id} 已收尾。" },
                6000 + run.id.toInt()
            )
        }
    }
}
