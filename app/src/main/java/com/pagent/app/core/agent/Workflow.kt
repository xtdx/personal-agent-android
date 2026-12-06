package com.pagent.app.core.agent

/**
 * 持久化 workflow 的纯逻辑部分：恢复判定、步骤重建。
 * 不依赖 Android，可直接 JVM 单测。
 *
 * 设计要点：
 * - 一轮 Agent 循环 = 一个 run；每一步的工具结果落库，崩溃后从库里重建上下文继续跑，
 *   已完成的写操作不会重放（因为结果已经在库里，恢复后只继续后续步骤）。
 * - 进程被杀时 run 会停在 running；下次启动把「updated_at 早于本次启动」的 running 视为中断。
 * - 最多恢复 [MAX_ATTEMPT] 次，避免某个必然失败的 run 每次开机都重跑。
 */
object Workflow {

    const val RUNNING = "running"
    const val DONE = "done"
    const val FAILED = "failed"
    const val INTERRUPTED = "interrupted"

    const val MAX_ATTEMPT = 2

    data class RunData(
        val id: Long,
        val convId: Long,
        val taskId: Long,
        val kind: String,
        val userText: String,
        val imageUrl: String?,
        val status: String,
        val step: Int,
        val budget: Int,
        val attempt: Int,
        val updatedAt: Long
    )

    data class StepData(val idx: Int, val role: String, val content: String)

    /** 这条 run 是否应该被重新捡起来跑 */
    fun shouldResume(run: RunData, bootAt: Long): Boolean =
        run.status == RUNNING &&
            run.updatedAt < bootAt &&
            run.attempt < MAX_ATTEMPT &&
            (run.budget <= 0 || run.step < run.budget)

    /** 从一堆 running 里挑出可恢复的，按 id 升序（先来的先恢复） */
    fun resumable(runs: List<RunData>, bootAt: Long): List<RunData> =
        runs.filter { it.status == RUNNING }
            .filter { shouldResume(it, bootAt) }
            .sortedBy { it.id }

    /** 需要标记为中断的（running 但没有继续的价值：超次数或超步数） */
    fun giveUp(runs: List<RunData>, bootAt: Long): List<RunData> =
        runs.filter { it.status == RUNNING && it.updatedAt < bootAt && !shouldResume(it, bootAt) }

    /** 按 idx 排序重建本轮上下文；脏数据（空 role）直接丢弃 */
    fun rebuild(steps: List<StepData>): List<StepData> =
        steps.filter { it.role.isNotBlank() }
            .sortedBy { it.idx }

    /** 下一步编号：以库里已有的最大 idx 为准，避免恢复后覆盖历史步骤 */
    fun nextStep(steps: List<StepData>): Int =
        (steps.maxOfOrNull { it.idx } ?: -1) + 1

    /** 恢复横幅文案 */
    fun resumeLabel(run: RunData): String =
        "继续上次未完成的执行（#${run.id}，已完成 ${run.step} 步）"
}
