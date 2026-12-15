package com.pagent.app.core.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorTest {

    private val body = """{"code":0,"data":{"price":799.5,"stock":0,"name":"耳机",
        "skus":[{"id":"a","price":899}]}}"""

    @Test
    fun `取嵌套字段与数组下标`() {
        assertEquals("799.5", Monitor.extract(body, "data.price"))
        assertEquals("899", Monitor.extract(body, "data.skus.0.price"))
        assertEquals("耳机", Monitor.extract(body, "data.name"))
        assertNull(Monitor.extract(body, "data.nope"))
        assertNull(Monitor.extract(body, "data.price.x"))
        assertNull(Monitor.extract("not json", "a"))
    }

    @Test
    fun `数值比较按数字而不是字符串`() {
        assertTrue(Monitor.compare("799.5", "<", "800"))
        assertFalse(Monitor.compare("99", ">", "100"))
        assertTrue(Monitor.compare("1000", ">=", "1000"))
        assertTrue(Monitor.compare("abc", "contains", "b"))
        assertTrue(Monitor.compare("abc", "not_contains", "z"))
    }

    @Test
    fun `阈值型监控命中`() {
        val r = Monitor.Rule("http://x", "data.price", "<", "800")
        val v = Monitor.evaluate(r, body, "old-hash")
        assertTrue(v.hit)
        assertTrue(v.observed.contains("799.5"))
    }

    @Test
    fun `阈值不满足不命中`() {
        val r = Monitor.Rule("http://x", "data.price", "<", "500")
        assertFalse(Monitor.evaluate(r, body, "old-hash").hit)
    }

    @Test
    fun `整页变化第一次只记基线`() {
        val r = Monitor.Rule("http://x", "", "", "")
        val first = Monitor.evaluate(r, body, "")
        assertFalse(first.hit)
        assertTrue(first.hash.isNotEmpty())
        val same = Monitor.evaluate(r, body, first.hash)
        assertFalse(same.hit)
        val changed = Monitor.evaluate(r, body + "extra", first.hash)
        assertTrue(changed.hit)
    }

    @Test
    fun `取不到字段时跳过而不是报错`() {
        val r = Monitor.Rule("http://x", "data.missing", ">", "1")
        val v = Monitor.evaluate(r, body, "")
        assertFalse(v.hit)
        assertTrue(v.skipped)
    }

    @Test
    fun `下次检查时间不低于最小间隔`() {
        val now = 1000L
        assertEquals(now + Monitor.MIN_INTERVAL * 60_000L, Monitor.nextAt(now, 1))
        assertEquals(now + 60 * 60_000L, Monitor.nextAt(now, 60))
    }
}
