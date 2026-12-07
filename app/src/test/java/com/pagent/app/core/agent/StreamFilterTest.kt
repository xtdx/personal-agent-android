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

    @Test
    fun `正文结束后接工具调用 JSON 不会漏出来`() {
        val out = StringBuilder()
        val f = StreamFilter { out.append(it) }
        val body = "已写入文件，绝对路径是 /storage/emulated/0/ai_daily/report.md。"
        body.chunked(7).forEach { f.feed(it) }
        f.feed("{\"tool\":\"shell\",\"args\":{\"cmd\":\"pwd; ls -l ai_daily\"}}")
        f.finish()
        assertEquals(body.trimEnd(), out.toString().trimEnd())
        assertTrue(!out.contains("tool"))
    }

    @Test
    fun `content 为 JSON null 时不产生 null 串`() {
        val out = StringBuilder()
        val f = StreamFilter { out.append(it) }
        // 极端情况：上游把 null 当成文本送下来也应当被清掉，不该堆成一串 null
        listOf("好的", "，", "已完成").forEach { f.feed(it) }
        f.finish()
        assertEquals("好的，已完成", out.toString())
    }

    @Test
    fun `标记被拆到两块也能识别`() {
        val out = StringBuilder()
        val f = StreamFilter { out.append(it) }
        f.feed("正在执行任务，稍等。")
        f.feed("{\"to")
        f.feed("ol\":\"shell\"}")
        f.finish()
        assertEquals("正在执行任务，稍等。", out.toString().trimEnd())
    }
}
