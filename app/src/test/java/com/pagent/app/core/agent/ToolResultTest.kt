package com.pagent.app.core.agent

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ToolResultTest {

    @Test
    fun `失败与无结果分开标注`() {
        assertTrue(ToolResult.isFailure("发送失败：SMTP 未配置"))
        assertTrue(ToolResult.isFailure("缺少短信读取权限，请在系统设置中授予"))
        assertEquals2(false, ToolResult.isFailure("收件箱为空"))
    }

    @Test
    fun `空结果判为无结果`() {
        assertTrue(ToolResult.isEmpty("收件箱为空"))
        assertTrue(ToolResult.isEmpty("没有日程"))
        assertTrue(ToolResult.isEmpty(""))
        assertEquals2(false, ToolResult.isEmpty("已发送：你好"))
    }

    @Test
    fun `正文里出现错误二字不算失败`() {
        val page = "今日要闻：某公司系统出现错误后已恢复，全文" + "。".repeat(400)
        assertEquals2(false, ToolResult.isFailure(page))
    }

    @Test
    fun `短结果原样返回`() {
        assertEquals2("已发送：你好", ToolResult.normalize("sms_send", "已发送：你好"))
    }

    @Test
    fun `空返回给出可操作提示`() {
        val out = ToolResult.normalize("sms_list", "   ")
        assertTrue(out.startsWith("〔无结果〕"))
        assertTrue(out.contains("不要用相同参数重复调用"))
    }

    @Test
    fun `长结果落盘且带路径`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "pa-test-" + System.nanoTime())
        val body = (1..800).joinToString("\n") { "第 $it 行内容" }
        val out = ToolResult.normalize("http_get", body, dir, "run1_s2")
        assertTrue(out.startsWith("〔长结果〕"))
        assertTrue(out.contains("tool-results/run1_s2_http_get.txt"))
        val f = File(File(dir, "tool-results"), "run1_s2_http_get.txt")
        assertTrue(f.exists())
        assertEquals2(body, f.readText())
        dir.deleteRecursively()
    }

    @Test
    fun `失败结果带重试提示`() {
        val out = ToolResult.normalize("mail_send", "发送失败：SMTP 未配置", null, "t")
        assertTrue(out.startsWith("〔失败〕"))
        assertTrue(out.contains("同样的调用不会成功"))
    }

    private fun assertEquals2(exp: Any?, act: Any?) = org.junit.Assert.assertEquals(exp, act)
}
