package com.pagent.app.core.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdempotencyTest {

    @Test
    fun `只有对外动作才设闸`() {
        assertTrue(Idempotency.guarded("sms_send"))
        assertTrue(Idempotency.guarded("calendar_create"))
        assertEquals(false, Idempotency.guarded("http_get"))
        assertEquals(false, Idempotency.guarded("shell"))
    }

    @Test
    fun `参数顺序不同算同一个操作`() {
        val a = JSONObject().put("to", "10086").put("text", "hi")
        val b = JSONObject().put("text", "hi").put("to", "10086")
        assertEquals(Idempotency.key(1, "sms_send", a), Idempotency.key(1, "sms_send", b))
    }

    @Test
    fun `不同轮次或不同参数算不同操作`() {
        val a = JSONObject().put("to", "10086").put("text", "hi")
        assertNotEquals(Idempotency.key(1, "sms_send", a), Idempotency.key(2, "sms_send", a))
        assertNotEquals(
            Idempotency.key(1, "sms_send", a),
            Idempotency.key(1, "sms_send", JSONObject().put("to", "10086").put("text", "hi2"))
        )
    }

    @Test
    fun `已成功则复用`() {
        assertEquals(Idempotency.Decision.REUSE, Idempotency.decide(Idempotency.Prior("done", 1, "已发送")))
    }

    @Test
    fun `中断一次可重试 超过上限则拒绝`() {
        assertEquals(Idempotency.Decision.EXECUTE, Idempotency.decide(Idempotency.Prior("started", 1, "")))
        assertEquals(Idempotency.Decision.BLOCK, Idempotency.decide(Idempotency.Prior("started", 2, "")))
    }

    @Test
    fun `首次直接执行`() {
        assertEquals(Idempotency.Decision.EXECUTE, Idempotency.decide(null))
    }

    @Test
    fun `失败过的仍允许再试一次`() {
        assertEquals(Idempotency.Decision.EXECUTE, Idempotency.decide(Idempotency.Prior("failed", 1, "失败")))
    }
}
