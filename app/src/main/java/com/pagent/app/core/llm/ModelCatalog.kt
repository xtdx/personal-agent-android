package com.pagent.app.core.llm

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 供应商模型目录：从 OpenAI 兼容的 `/models` 接口拉当前可用模型，
 * 免得用户去翻文档抄模型名。
 */
object ModelCatalog {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** 解析 `{"data":[{"id":"..."}]}`；也兼容直接返回数组或 `{"models":[...]}` 的实现 */
    fun parseModels(raw: String): List<String> {
        val out = linkedSetOf<String>()
        runCatching {
            val t = raw.trim()
            if (t.startsWith("[")) {
                collect(org.json.JSONArray(t), out)
            } else {
                val obj = JSONObject(t)
                obj.optJSONArray("data")?.let { collect(it, out) }
                    ?: obj.optJSONArray("models")?.let { collect(it, out) }
            }
        }
        return out.filter { it.isNotBlank() }.sorted()
    }

    private fun collect(arr: org.json.JSONArray, out: MutableSet<String>) {
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            when (item) {
                is JSONObject -> {
                    val id = item.optString("id").ifBlank { item.optString("name") }
                    if (id.isNotBlank()) out.add(id)
                }
                is String -> if (item.isNotBlank()) out.add(item)
            }
        }
    }

    fun modelsUrl(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (base.endsWith("/models")) base else "$base/models"
    }

    /** 拉取失败时返回空列表，由 UI 提示用户手动填写 */
    fun fetch(baseUrl: String, apiKey: String): List<String> {
        if (baseUrl.isBlank()) return emptyList()
        val req = Request.Builder()
            .url(modelsUrl(baseUrl))
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) emptyList() else parseModels(body)
            }
        }.getOrDefault(emptyList())
    }
}
