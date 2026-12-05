package com.pagent.app.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AgentQueueTest {

    /** 占住队列唯一的执行线程，让后续提交停在排队状态 */
    private fun occupy(): CountDownLatch {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        AgentQueue.submit(AgentQueue.Pri.BACKGROUND, "occupy", "") {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        started.await(5, TimeUnit.SECONDS)
        return release
    }

    @Test
    fun `排队期按优先级出队 用户先于主动先于后台`() {
        val order = Collections.synchronizedList(mutableListOf<String>())
        val release = occupy()
        val done = CountDownLatch(3)
        val tag = System.nanoTime()
        AgentQueue.submit(AgentQueue.Pri.BACKGROUND, "bg", "bg-$tag") { order.add("bg"); done.countDown() }
        AgentQueue.submit(AgentQueue.Pri.PROACTIVE, "pa", "pa-$tag") { order.add("pa"); done.countDown() }
        AgentQueue.submit(AgentQueue.Pri.USER, "user", "user-$tag") { order.add("user"); done.countDown() }
        release.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("user", "pa", "bg"), order.toList())
    }

    @Test
    fun `相同 dedupKey 在排队期合并只跑一次`() {
        val ran = AtomicInteger(0)
        val release = occupy()
        val key = "dup-" + System.nanoTime()
        val done = CountDownLatch(1)
        AgentQueue.submit(AgentQueue.Pri.BACKGROUND, "a", key) { ran.incrementAndGet(); done.countDown() }
        AgentQueue.submit(AgentQueue.Pri.BACKGROUND, "a", key) { ran.incrementAndGet() }
        AgentQueue.submit(AgentQueue.Pri.BACKGROUND, "a", key) { ran.incrementAndGet() }
        assertEquals(1, AgentQueue.pendingCount())
        release.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        Thread.sleep(100)
        assertEquals(1, ran.get())
    }

    @Test
    fun `子智能体只允许只读工具`() {
        assertTrue(Tools.isReadOnly("web_search"))
        assertTrue(Tools.isReadOnly("fs_read"))
        assertTrue(Tools.isReadOnly("sms_list"))
        assertTrue(!Tools.isReadOnly("fs_write"))
        assertTrue(!Tools.isReadOnly("send_sms"))
        assertTrue(!Tools.isReadOnly("run_shell"))
    }
}
