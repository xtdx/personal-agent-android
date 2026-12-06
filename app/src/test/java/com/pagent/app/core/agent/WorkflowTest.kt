package com.pagent.app.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowTest {

    private fun run(
        id: Long = 1, status: String = Workflow.RUNNING, step: Int = 1,
        budget: Int = 6, attempt: Int = 0, updatedAt: Long = 1000
    ) = Workflow.RunData(
        id = id, convId = 1, taskId = 0, kind = "chat", userText = "查一下",
        imageUrl = null, status = status, step = step, budget = budget,
        attempt = attempt, updatedAt = updatedAt
    )

    @Test
    fun `旧进程留下的 running 可以恢复`() {
        assertTrue(Workflow.shouldResume(run(), bootAt = 2000))
    }

    @Test
    fun `本进程自己正在跑的 run 不恢复`() {
        assertFalse(Workflow.shouldResume(run(updatedAt = 3000), bootAt = 2000))
    }

    @Test
    fun `已完成的 run 不恢复`() {
        assertFalse(Workflow.shouldResume(run(status = Workflow.DONE), bootAt = 2000))
    }

    @Test
    fun `超过尝试次数不再恢复`() {
        assertFalse(Workflow.shouldResume(run(attempt = Workflow.MAX_ATTEMPT), bootAt = 2000))
    }

    @Test
    fun `步数用尽不再恢复`() {
        assertFalse(Workflow.shouldResume(run(step = 6, budget = 6), bootAt = 2000))
    }

    @Test
    fun `恢复列表按 id 升序 且剔除不可恢复项`() {
        val list = listOf(
            run(id = 3, updatedAt = 1000),
            run(id = 1, status = Workflow.DONE, updatedAt = 1000),
            run(id = 2, updatedAt = 1000),
            run(id = 4, attempt = 5, updatedAt = 1000)
        )
        assertEquals(listOf(2L, 3L), Workflow.resumable(list, bootAt = 2000).map { it.id })
        assertEquals(listOf(4L), Workflow.giveUp(list, bootAt = 2000).map { it.id })
    }

    @Test
    fun `重建上下文按 idx 排序并丢弃脏数据`() {
        val steps = listOf(
            Workflow.StepData(2, "user", "工具结果"),
            Workflow.StepData(-1, "user", "原始需求"),
            Workflow.StepData(1, "", "脏数据"),
            Workflow.StepData(1, "assistant", "{\"tool\":\"web_search\"}")
        )
        val rebuilt = Workflow.rebuild(steps)
        assertEquals(listOf(-1, 1, 2), rebuilt.map { it.idx })
        assertEquals(3, rebuilt.size)
    }

    @Test
    fun `下一步从最大 idx 往后走 恢复不覆盖历史`() {
        val steps = listOf(Workflow.StepData(0, "user", "a"), Workflow.StepData(2, "user", "b"))
        assertEquals(3, Workflow.nextStep(steps))
        assertEquals(0, Workflow.nextStep(emptyList()))
    }
}
