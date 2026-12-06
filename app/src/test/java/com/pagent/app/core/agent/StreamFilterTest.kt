package com.pagent.app.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamFilterTest {

    @Test
    fun `普通文字边流边出`() {
        val out = StringBuilder()
        val f = StreamFilter { out.append(it) }
        listOf("今天", "北京", "晴，", "气温 5 到 12 度。").forEach { f.feed(it) }
        f.finish()
        assertEquals("今天北京晴，气温 5 到 12 度。", out.toString())
    }

    @Test
    fun `工具调用 JSON 不展示给用户`() {
        val out = StringBuilder()
        val f = StreamFilter { out.append(it) }
        listOf("{\"tool\":", "\"web_search\",", "\"args\":{}}").forEach { f.feed(it) }
        f.finish()
        assertTrue(out.isEmpty())
    }

    @Test
    fun `短回复在结束时放行`() {
        val out = StringBuilder()
        val f = StreamFilter { out.append(it) }
        f.feed("好的")
        assertEquals("", out.toString())
        f.finish()
        assertEquals("好的", out.toString())
    }

    @Test
    fun `先文字后接工具调用 文字照常展示`() {
        val out = StringBuilder()
        val f = StreamFilter { out.append(it) }
        f.feed("我先查一下天气。")
        f.feed("{\"tool\":\"weather\"}")
        f.finish()
        assertTrue(out.toString().startsWith("我先查一下天气。"))
    }
}
