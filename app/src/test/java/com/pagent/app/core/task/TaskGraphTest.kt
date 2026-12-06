package com.pagent.app.core.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskGraphTest {

    private fun n(id: Long, title: String, status: String = "pending", vararg deps: String) =
        TaskGraph.Node(id, title, deps.toList(), status)

    @Test
    fun `依赖未完成时不能执行`() {
        val all = listOf(n(1, "订机票", "doing"), n(2, "订酒店", deps = arrayOf("订机票")))
        assertFalse(TaskGraph.ready(all[1], all))
        assertEquals(listOf("订机票"), TaskGraph.blockedBy(all[1], all))
        assertEquals(listOf(2L), TaskGraph.blocked(all).map { it.id })
        assertEquals(listOf(1L), TaskGraph.executable(all).map { it.id })
    }

    @Test
    fun `依赖完成后自动解锁`() {
        val all = listOf(n(1, "订机票", "done"), n(2, "订酒店", deps = arrayOf("订机票")))
        assertTrue(TaskGraph.ready(all[1], all))
        assertTrue(TaskGraph.executable(all).any { it.id == 2L })
    }

    @Test
    fun `找不到的前置任务视为已满足`() {
        val all = listOf(n(2, "订酒店", deps = arrayOf("已经删掉的任务")))
        assertTrue(TaskGraph.ready(all[0], all))
    }

    @Test
    fun `完成一个任务能找出它的下游`() {
        val all = listOf(
            n(1, "订机票", "done"),
            n(2, "订酒店", deps = arrayOf("订机票")),
            n(3, "写行程", deps = arrayOf("订酒店")),
            n(4, "订酒店2", "done", "订机票")
        )
        assertEquals(listOf(2L), TaskGraph.dependentsOf("订机票", all).map { it.id })
    }

    @Test
    fun `多级依赖深度与环保护`() {
        val all = listOf(
            n(1, "A"),
            n(2, "B", deps = arrayOf("A")),
            n(3, "C", deps = arrayOf("B")),
            n(4, "D", deps = arrayOf("E")),
            n(5, "E", deps = arrayOf("D"))
        )
        assertEquals(3, TaskGraph.depth(all[2], all))
        assertTrue(TaskGraph.depth(all[3], all) >= 1)
    }

    @Test
    fun `重试退避递增且有上限`() {
        assertEquals(5 * 60 * 1000L, TaskGraph.backoffMillis(0))
        assertEquals(10 * 60 * 1000L, TaskGraph.backoffMillis(1))
        assertEquals(20 * 60 * 1000L, TaskGraph.backoffMillis(2))
        assertEquals(60 * 60 * 1000L, TaskGraph.backoffMillis(10))
    }

    @Test
    fun `依赖解析忽略空白`() {
        assertEquals(listOf("A", "B"), TaskGraph.parseDeps(" A , ,B "))
        assertEquals(emptyList<String>(), TaskGraph.parseDeps("  "))
    }
}
