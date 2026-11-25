package com.pagent.app.core.llm

data class ModelConfig(
    val providerId: String,
    val label: String,
    val baseUrl: String,
    val apiKey: String,
    val textModel: String,
    val visionModel: String,
    val supportsVision: Boolean
)

data class ProviderPreset(
    val id: String,
    val label: String,
    val baseUrl: String,
    val textModel: String,
    val visionModel: String
) {
    fun toConfig(apiKey: String) = ModelConfig(
        providerId = id,
        label = label,
        baseUrl = baseUrl,
        apiKey = apiKey,
        textModel = textModel,
        visionModel = visionModel,
        supportsVision = visionModel.isNotEmpty()
    )
}

object ProviderPresets {
    val PRESETS: List<ProviderPreset> = listOf(
        ProviderPreset("glm", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4.6", "glm-4.6v"),
        ProviderPreset("minimax", "MiniMax", "https://api.minimax.chat/v1", "MiniMax-Text-01", ""),
        ProviderPreset("kimi", "Kimi（月之暗面）", "https://api.moonshot.cn/v1", "kimi-k2-0905-preview", ""),
        ProviderPreset("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat", ""),
        ProviderPreset("custom", "自定义接口", "", "", "")
    )

    fun byId(id: String): ProviderPreset = PRESETS.firstOrNull { it.id == id } ?: PRESETS.last()
}
