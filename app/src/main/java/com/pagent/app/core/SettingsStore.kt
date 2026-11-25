package com.pagent.app.core

import android.content.Context
import com.pagent.app.core.llm.ModelConfig

class SettingsStore(context: Context) {
    private val sp = context.getSharedPreferences("pa_settings", Context.MODE_PRIVATE)

    data class MailConfig(val host: String, val port: Int, val user: String, val password: String, val smtpHost: String, val smtpPort: Int)

    fun save(config: ModelConfig) {
        sp.edit()
            .putString("providerId", config.providerId)
            .putString("label", config.label)
            .putString("baseUrl", config.baseUrl)
            .putString("apiKey", config.apiKey)
            .putString("textModel", config.textModel)
            .putString("visionModel", config.visionModel)
            .apply()
    }

    fun load(): ModelConfig? {
        val baseUrl = sp.getString("baseUrl", "").orEmpty()
        if (baseUrl.isBlank()) return null
        val vision = sp.getString("visionModel", "").orEmpty()
        return ModelConfig(
            providerId = sp.getString("providerId", "custom").orEmpty(),
            label = sp.getString("label", "自定义接口").orEmpty(),
            baseUrl = baseUrl,
            apiKey = sp.getString("apiKey", "").orEmpty(),
            textModel = sp.getString("textModel", "").orEmpty(),
            visionModel = vision,
            supportsVision = vision.isNotBlank()
        )
    }

    fun saveMail(host: String, port: Int, user: String, password: String, smtpHost: String, smtpPort: Int) {
        sp.edit().putString("imapHost", host).putInt("imapPort", port)
            .putString("mailUser", user).putString("mailPass", password)
            .putString("smtpHost", smtpHost).putInt("smtpPort", smtpPort).apply()
    }

    fun mailConfig(): MailConfig? {
        val host = sp.getString("imapHost", "").orEmpty()
        val user = sp.getString("mailUser", "").orEmpty()
        if (host.isBlank() || user.isBlank()) return null
        val smtpHost = sp.getString("smtpHost", "").orEmpty()
        return MailConfig(
            host, sp.getInt("imapPort", 993), user, sp.getString("mailPass", "").orEmpty(),
            if (smtpHost.isBlank()) host.replace("imap", "smtp") else smtpHost,
            sp.getInt("smtpPort", 465)
        )
    }

    var ttsEnabled: Boolean
        get() = sp.getBoolean("tts", true)
        set(v) { sp.edit().putBoolean("tts", v).apply() }

    var sandboxStrict: Boolean
        get() = sp.getBoolean("sandboxStrict", false)
        set(v) { sp.edit().putBoolean("sandboxStrict", v).apply() }

    fun saveProfileBasics(text: String) { sp.edit().putString("basics", text).apply() }
    fun profileBasics(): String = sp.getString("basics", "").orEmpty()

    var alwaysOn: Boolean
        get() = sp.getBoolean("alwaysOn", false)
        set(v) { sp.edit().putBoolean("alwaysOn", v).apply() }

    var alwaysOnInterval: Int
        get() = sp.getInt("alwaysOnInterval", 15)
        set(v) { sp.edit().putInt("alwaysOnInterval", v).apply() }

    fun watermark(key: String): Long = sp.getLong("wm_$key", 0L)
    fun setWatermark(key: String, value: Long) { sp.edit().putLong("wm_$key", value).apply() }

    /** 对话历史保留月数：1 / 3 / 6 */
    var historyRetentionMonths: Int
        get() = sp.getInt("history_months", 3)
        set(v) = sp.edit().putInt("history_months", v.coerceIn(1, 6)).apply()

    fun historyCutoff(): Long {
        val cal = java.util.Calendar.getInstance()
        cal.add(java.util.Calendar.MONTH, -historyRetentionMonths)
        return cal.timeInMillis
    }

    var confirmWrites: Boolean
        get() = sp.getBoolean("confirm_writes", true)
        set(v) = sp.edit().putBoolean("confirm_writes", v).apply()

    var evolutionEnabled: Boolean
        get() = sp.getBoolean("evolution", true)
        set(v) { sp.edit().putBoolean("evolution", v).apply() }
}
