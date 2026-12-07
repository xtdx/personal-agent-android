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

/** JSONObject.optString 遇到 JSON null 会返回字面量 "null"，这里统一挡掉 */
private fun JSONObject.text(key: String): String =
    if (!has(key) || isNull(key)) "" else optString(key).orEmpty()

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

    private fun buildBody(
        config: ModelConfig, messages: List<ChatMessage>, useVision: Boolean, stream: Boolean = false
    ): JSONObject {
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
            .put("stream", stream)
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
                    val content = choices?.optJSONObject(0)?.optJSONObject("message")?.text("content")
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

    /**
     * 流式对话（SSE）。逐块回调 [onDelta]，返回完整文本。
     * 不支持流式的服务端返回非 event-stream 时，自动退回 [chat]。
     * 注意：回调在调用线程上执行，UI 需要自行切主线程。
     */
    fun chatStream(
        config: ModelConfig,
        messages: List<ChatMessage>,
        hasImage: Boolean = false,
        onDelta: (String) -> Unit
    ): LlmResult {
        if (config.baseUrl.isBlank() || config.textModel.isBlank()) {
            return LlmResult.Failure("尚未配置接口地址或模型名称")
        }
        if (config.apiKey.isBlank()) return LlmResult.Failure("尚未配置 API Key")
        val useVision = hasImage && config.supportsVision
        if (hasImage && !config.supportsVision) {
            return LlmResult.Failure("当前模型不支持图片输入，请切换到多模态模型或改用文字描述")
        }
        val model = if (useVision && config.visionModel.isNotEmpty()) config.visionModel else config.textModel
        val body = buildBody(config, messages, useVision, stream = true).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(endpoint(config.baseUrl))
            .addHeader("Authorization", "Bearer ${config.apiKey}")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
            .post(body)
            .build()
        var emitted = false
        return try {
            http.newCall(request).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty()
                if (!resp.isSuccessful) {
                    val raw = resp.body?.string().orEmpty()
                    return LlmResult.Failure("接口返回 ${resp.code}：${raw.take(300)}")
                }
                // 服务端忽略 stream 参数，直接返回整包 JSON
                if (contentType.contains("application/json")) {
                    val raw = resp.body?.string().orEmpty()
                    val json = runCatching { JSONObject(raw) }.getOrNull()
                    val content = json?.optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.text("content").orEmpty()
                    if (content.isNotBlank()) onDelta(content)
                    return if (content.isBlank()) LlmResult.Failure("返回内容为空")
                    else LlmResult.Success(content, model)
                }
                val sb = StringBuilder()
                val source = resp.body?.source() ?: return LlmResult.Failure("响应体为空")
                source.use { src ->
                    while (true) {
                        val line = src.readUtf8Line() ?: break
                        if (line.isEmpty()) continue
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload == "[DONE]") break
                        val piece = runCatching {
                            val obj = JSONObject(payload)
                            obj.optJSONArray("choices")?.optJSONObject(0)
                                ?.optJSONObject("delta")?.text("content")
                        }.getOrNull().orEmpty()
                        if (piece.isNotEmpty()) {
                            emitted = true
                            sb.append(piece)
                            onDelta(piece)
                        }
                    }
                }
                if (sb.isBlank()) LlmResult.Failure("返回内容为空")
                else LlmResult.Success(sb.toString(), model)
            }
        } catch (e: IOException) {
            if (emitted) LlmResult.Failure("流式中断：${e.message}") else LlmResult.Failure("网络错误：${e.message}")
        } catch (e: Exception) {
            LlmResult.Failure("解析失败：${e.message}")
        }
    }
}
