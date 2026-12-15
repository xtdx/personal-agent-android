package com.pagent.app.core.agent

import java.io.File

/**
 * 工具结果的统一处理：三态标注 + 长结果落盘。
 *
 * 为什么需要：
 * 1. 模型分不清「确实没有数据」和「查询失败」，于是同一参数反复重试，把步数和 token 烧光。
 * 2. 网页、邮件、长文一次几千字全塞进上下文，手机上既慢又贵，还容易把有用信息挤掉。
 *
 * 所以返回值统一成三种前缀，让模型一眼看懂下一步该干什么：
 * - 〔无结果〕确实没有数据 → 换条件或直接告诉用户
 * - 〔失败〕调用失败 → 换方式或换参数，不要原样重试
 * - 〔长结果〕超过阈值 → 全文已落盘，按需 fs_read 分段读
 *
 * 纯逻辑，不依赖 Android，可 JVM 单测。
 */
object ToolResult {

    /** 超过这个长度就落盘，上下文里只留摘要 */
    const val INLINE_LIMIT = 1600

    /** 保留给模型看的前缀预览长度 */
    private const val PREVIEW = 600

    /** 错误信息通常很短，判定只看开头一小段，避免把正文里出现「错误」的网页当成失败 */
    private val FAIL_WORDS = listOf(
        "失败", "错误", "异常", "出错", "缺少", "未配置", "无法", "不允许",
        "拒绝", "超时", "仅支持", "未知工具", "没有该工具", "不合法", "未找到"
    )

    /** 明确的「空」信号，用来和「失败」区分 */
    private val EMPTY_PREFIX = listOf(
        "收件箱为空", "暂无", "没有匹配", "没有相关", "没有日程", "没有未读",
        "没有这", "未找到", "当前无", "无匹配"
    )

    fun isFailure(text: String): Boolean {
        val t = text.trim()
        // 工具的错误提示都是一行短句；长文一律当正文，宁可漏判也不误判
        if (t.isEmpty() || t.length > 120) return false
        val head = t.take(12)
        if (FAIL_WORDS.any { head.contains(it) }) return true
        // 权限类提示不都在开头，但都很短
        return t.length < 80 && t.contains("权限") &&
            (t.contains("缺少") || t.contains("未授予") || t.contains("请先"))
    }

    fun isEmpty(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (isFailure(t)) return false
        return EMPTY_PREFIX.any { t.startsWith(it) }
    }

    fun tag(tool: String, raw: String): String = when {
        raw.isBlank() || isEmpty(raw) -> "无结果"
        isFailure(raw) -> "失败"
        raw.length > INLINE_LIMIT -> "长结果"
        else -> "正常"
    }

    /**
     * 归一化工具返回值。
     *
     * @param dir 长结果落盘目录（一般是沙箱根目录）；为 null 时只截断不落盘
     * @param tag 文件名前缀，用 run/step 组合，方便回查
     */
    fun normalize(tool: String, raw: String, dir: File? = null, tag: String = "t"): String {
        val text = raw.trim()
        if (text.isEmpty()) {
            return "〔无结果〕$tool 没有返回任何内容。可能是确实没有数据，也可能参数不合适。" +
                "不要用相同参数重复调用，换个条件，或直接向用户说明情况。"
        }
        if (text.length <= INLINE_LIMIT) {
            return when {
                isFailure(text) -> "〔失败〕$text\n（这是调用失败，不是没有数据。换参数或换方式；同样的调用不会成功）"
                isEmpty(text) -> "〔无结果〕$text"
                else -> text
            }
        }
        if (dir == null) {
            return text.take(INLINE_LIMIT) + "\n…（结果过长已截断）"
        }
        val name = "${safe(tag)}_${safe(tool)}.txt"
        val file = File(File(dir, "tool-results"), name)
        val written = runCatching {
            file.parentFile?.mkdirs()
            file.writeText(text)
            true
        }.getOrDefault(false)
        if (!written) return text.take(INLINE_LIMIT) + "\n…（结果过长已截断）"
        return "〔长结果〕共 ${text.length} 字符，全文已保存到沙箱路径：tool-results/$name\n" +
            "开头预览：\n${text.take(PREVIEW)}\n…\n" +
            "需要更多内容时用 fs_read 读这个文件（内容多可以只要其中一段）。不要凭预览猜完整内容。"
    }

    private fun safe(s: String): String =
        s.replace(Regex("[^A-Za-z0-9_.-]"), "").ifBlank { "t" }.take(40)
}
