package com.pagent.app.core.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun `解析标准 data 数组`() {
        val raw = """{"object":"list","data":[
            {"id":"deepseek-chat","object":"model"},
            {"id":"deepseek-reasoner","object":"model"}]}"""
        assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), ModelCatalog.parseModels(raw))
    }

    @Test
    fun `兼容 models 字段与纯数组`() {
        assertEquals(listOf("glm-4.6"), ModelCatalog.parseModels("""{"models":[{"id":"glm-4.6"}]}"""))
        assertEquals(listOf("kimi-k2"), ModelCatalog.parseModels("""["kimi-k2"]"""))
    }

    @Test
    fun `去重并忽略脏数据`() {
        val raw = """{"data":[{"id":"a"},{"id":"a"},{"id":""},{"name":"b"},"c",null]}"""
        assertEquals(listOf("a", "b", "c"), ModelCatalog.parseModels(raw))
    }

    @Test
    fun `非法 JSON 返回空列表`() {
        assertTrue(ModelCatalog.parseModels("<html>404</html>").isEmpty())
        assertTrue(ModelCatalog.parseModels("").isEmpty())
    }

    @Test
    fun `模型地址拼接`() {
        assertEquals("https://api.deepseek.com/v1/models", ModelCatalog.modelsUrl("https://api.deepseek.com/v1/"))
        assertEquals("https://x.com/models", ModelCatalog.modelsUrl("https://x.com/models"))
    }
}
