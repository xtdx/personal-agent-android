package com.pagent.app.core.agent

import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * 统一任务队列。
 * 优先级：用户直发 > 主动提醒 > 后台例行。
 * 同 dedupKey 且仍在排队 → 合并，不重复跑。
 * 用户消息入队时，若正在跑后台任务，给后台任务发中断信号，下一步检查点主动让路。
 */
object AgentQueue {

    enum class Pri(val v: Int) { USER(0), PROACTIVE(1), BACKGROUND(2) }

    data class Job(
        val seq: Long,
        val priority: Pri,
        val label: String,
        val dedupKey: String,
        val run: (checkpoint: () -> Boolean) -> Unit
    ) : Comparable<Job> {
        override fun compareTo(other: Job): Int {
            val p = priority.v.compareTo(other.priority.v)
            return if (p != 0) p else seq.compareTo(other.seq)
        }
    }

    private val seqGen = AtomicLong(0)
    private val queue = PriorityBlockingQueue<Job>()
    /** 镜像：PriorityBlockingQueue 的迭代器并发下不可用，展示与去重都走这里 */
    private val queued = java.util.concurrent.ConcurrentHashMap<Long, Job>()
    private val running = java.util.concurrent.atomic.AtomicReference<Job?>(null)

    @Volatile
    private var interruptRequested = false

    val state = java.util.concurrent.CopyOnWriteArrayList<String>()

    fun submit(priority: Pri, label: String, dedupKey: String = "", run: (checkpoint: () -> Boolean) -> Unit) {
        if (priority == Pri.USER) interruptBackground()
        if (dedupKey.isNotBlank() && queued.values.any { it.dedupKey == dedupKey }) return
        val job = Job(seqGen.incrementAndGet(), priority, label, dedupKey, run)
        queued[job.seq] = job
        queue.put(job)
        state.clear()
        state.addAll(snapshot())
        ensureWorker()
    }

    /** 用户发来新一轮：让正在跑的后台/主动任务在下一个检查点让路 */
    fun userTurnStarted() = interruptBackground()

    private fun interruptBackground() {
        val cur = running.get() ?: return
        if (cur.priority == Pri.BACKGROUND || cur.priority == Pri.PROACTIVE) interruptRequested = true
    }

    private val worker = Thread {
        while (true) {
            val job = try { queue.take() } catch (e: InterruptedException) { continue }
            queued.remove(job.seq)
            running.set(job)
            interruptRequested = false
            try {
                job.run { interruptRequested }
            } catch (e: Throwable) {
                // 单个任务失败不能带停队列
            } finally {
                running.set(null)
                state.clear()
                state.addAll(snapshot())
            }
        }
    }.apply { isDaemon = true; name = "agent-queue"; start() }

    private fun ensureWorker() { /* worker 常驻 */ }

    fun snapshot(): List<String> {
        val out = mutableListOf<String>()
        running.get()?.let { out.add("运行中：${it.label}〔${tag(it.priority)}〕") }
        queued.values.sortedBy { it }.take(8).forEach { out.add("排队：${it.label}〔${tag(it.priority)}〕") }
        return out
    }

    private fun tag(p: Pri) = when (p) {
        Pri.USER -> "用户"
        Pri.PROACTIVE -> "主动"
        Pri.BACKGROUND -> "后台"
    }

    fun pendingCount(): Int = queued.size
}
