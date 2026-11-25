package com.pagent.app.core.llm

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class ChatMessage(val role: String, val text: String, val imageDataUrl: String? = null)

sealed class LlmResult {
    data class Success(val text: String, val model: String) : LlmResult()
    data class Failure(val message: String) : LlmResult()
}

class LlmClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun endpoint(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
    }

    private fun buildBody(config: ModelConfig, messages: List<ChatMessage>, useVision: Boolean): JSONObject {
        val arr = JSONArray()
        for (m in messages) {
            val msg = JSONObject().put("role", m.role)
            if (m.imageDataUrl != null) {
                val content = JSONArray()
                content.put(JSONObject().put("type", "text").put("text", m.text))
                content.put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", m.imageDataUrl))
                )
                msg.put("content", content)
            } else {
                msg.put("content", m.text)
            }
            arr.put(msg)
        }
        val model = if (useVision && config.visionModel.isNotEmpty()) config.visionModel else config.textModel
        return JSONObject()
            .put("model", model)
            .put("messages", arr)
            .put("stream", false)
            .put("temperature", 0.7)
    }

    fun chat(config: ModelConfig, messages: List<ChatMessage>, hasImage: Boolean = false): LlmResult {
        if (config.baseUrl.isBlank() || config.textModel.isBlank()) {
            return LlmResult.Failure("尚未配置接口地址或模型名称")
        }
        if (config.apiKey.isBlank()) {
            return LlmResult.Failure("尚未配置 API Key")
        }
        val useVision = hasImage && config.supportsVision
        if (hasImage && !config.supportsVision) {
            return LlmResult.Failure("当前模型不支持图片输入，请切换到多模态模型或改用文字描述")
        }
        val body = buildBody(config, messages, useVision).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(endpoint(config.baseUrl))
            .addHeader("Authorization", "Bearer ${config.apiKey}")
            .addHeader("Content-Type", "application/json")
            .post(body)
            .build()
        return try {
            http.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    LlmResult.Failure("接口返回 ${resp.code}：${raw.take(300)}")
                } else {
                    val json = JSONObject(raw)
                    val choices = json.optJSONArray("choices")
                    val content = choices?.optJSONObject(0)?.optJSONObject("message")?.optString("content")
                    if (content.isNullOrBlank()) {
                        LlmResult.Failure("返回内容为空：${raw.take(200)}")
                    } else {
                        LlmResult.Success(content, json.optString("model", config.textModel))
                    }
                }
            }
        } catch (e: IOException) {
            LlmResult.Failure("网络错误：${e.message}")
        } catch (e: Exception) {
            LlmResult.Failure("解析失败：${e.message}")
        }
    }
}
