package com.pagent.app.core.agent

/**
 * 轻量意图路由：判断这一轮要不要背上整套工具说明。
 *
 * 动机很实际：手机上每轮都把几十个工具的 schema 塞进 system prompt，一句「什么是 KV Cache」
 * 也要多花几千 token、多等几秒。这里用可解释的规则做一次粗分：
 * - 明确的动作请求（帮我查/发/建/删…）→ AGENT，走完整工具循环
 * - 纯解释、致意、翻译 → CHAT，一轮直接回答，不注入工具
 * - 拿不准一律 AGENT（宁可多花点 token，也不能把能办的事办砸）
 *
 * 纯逻辑，不依赖 Android，可 JVM 单测。
 */
object IntentRouter {

    enum class Route { CHAT, AGENT }

    /** 强烈暗示「要动手」的词 */
    private val ACTION = listOf(
        "帮我", "帮忙", "替我", "给我查", "查一下", "查查", "查下", "搜一下", "搜索", "搜搜",
        "打开", "发短信", "发邮件", "发给", "打出", "打电话", "提醒我", "记一下", "记下", "记住",
        "写一个", "写个", "写一份", "写到", "保存", "存到", "存一下", "创建", "新建", "删除", "删掉",
        "取消", "改成", "设置为", "设个", "定个", "订", "预约", "安排", "生成", "导出", "下载",
        "上传", "统计", "算一下", "计算", "整理", "汇总", "更新", "同步", "添加", "加个",
        "列出", "列一下", "列出我", "朗读", "念一下", "执行", "跑一下", "截图", "拍照", "监控",
        "盯着", "看着", "降价", "降价了告诉我", "定时", "每天", "每周", "到点"
    )

    /** 纯问答/闲聊的典型开头 */
    private val CHAT = listOf(
        "你好", "您好", "hi", "hello", "谢谢", "多谢", "早上好", "晚上好", "中午好", "在吗",
        "什么是", "是什么", "为什么", "怎么理解", "如何理解", "解释", "含义", "意思", "区别",
        "原理", "请问", "你觉得", "能不能讲", "举个例子", "介绍一下", "翻译", "念给", "总结一下这"
    )

    fun route(text: String, hasImage: Boolean = false, hasAttachment: Boolean = false): Route {
        val t = text.trim()
        if (t.isEmpty()) return if (hasImage || hasAttachment) Route.AGENT else Route.CHAT
        // 图片/附件基本都要动工具（存盘、识别、处理）
        if (hasImage || hasAttachment) return Route.AGENT
        // 多个句子、长指令，几乎都是任务
        if (t.length > 120) return Route.AGENT
        if (ACTION.any { t.contains(it) }) return Route.AGENT
        val lower = t.lowercase()
        if (CHAT.any { lower.startsWith(it) }) return Route.CHAT
        // 短问句且无动作词，走直接回答
        if ((t.endsWith("？") || t.endsWith("?")) && t.length <= 40) return Route.CHAT
        return Route.AGENT
    }
}
