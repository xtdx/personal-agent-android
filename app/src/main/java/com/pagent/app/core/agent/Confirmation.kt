package com.pagent.app.core.agent

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 高危操作的确认闸门。
 * Agent 线程在真正执行前调用 ask() 阻塞等待；UI 线程弹窗，用户点“同意/拒绝”后放行。
 * 无界面、超时、被拒绝 —— 一律按“不执行”处理。
 */
object ConfirmationGate {
    data class Request(val id: Long, val tool: String, val title: String, val detail: String)

    private val seq = AtomicLong(0)
    private val pending = ConcurrentHashMap<Long, CompletableFuture<Boolean>>()

    @Volatile
    var enabled: Boolean = true

    /** 任务已被用户授权“后台自动执行写操作”时，仅在该线程内放行 */
    private val autoApprove = ThreadLocal<Boolean>()

    fun <T> withAutoApprove(block: () -> T): T {
        autoApprove.set(true)
        try { return block() } finally { autoApprove.remove() }
    }

    /** 由 Activity 在主线程注册；离开界面时传 null，后续确认会直接失败。 */
    @Volatile
    private var ui: ((Request, (Boolean) -> Unit) -> Unit)? = null

    fun registerUi(handler: ((Request, (Boolean) -> Unit) -> Unit)?) {
        ui = handler
    }

    fun ask(tool: String, title: String, detail: String, timeoutSeconds: Long = 120): Boolean {
        if (!enabled) return true
        if (autoApprove.get() == true) return true
        val h = ui ?: return false
        val id = seq.incrementAndGet()
        val f = CompletableFuture<Boolean>()
        pending[id] = f
        try {
            h(Request(id, tool, title, detail)) { ok -> f.complete(ok) }
            val ok = try {
                f.get(timeoutSeconds, TimeUnit.SECONDS)
            } catch (e: Exception) {
                false
            }
            return ok
        } catch (e: Exception) {
            return false
        } finally {
            pending.remove(id)
        }
    }
}
