package com.pagent.app.core.agent

import org.json.JSONObject
import java.security.MessageDigest

/**
 * 对外部世界的副作用幂等。
 *
 * 场景：发短信、发邮件、建日程这类动作，一旦发出就无法撤回。如果执行完的瞬间进程被杀、
 * 或者网络超时后进入重试路径，就会重复发送。这里用「一轮执行 + 工具名 + 参数」做键：
 * - 已经成功过 → 直接复用上次结果，不再执行
 * - 上次中断（结果未知）→ 允许带提示地重试一次，同时提醒模型先只读核实
 * - 尝试超过上限仍未确认 → 拒绝，交回给用户
 *
 * 纯逻辑，不依赖 Android，可 JVM 单测。
 */
object Idempotency {

    /** 会产生不可撤销外部影响的工具 */
    val GUARDED: Set<String> = setOf(
        "sms_send", "mail_send", "wechat_send",
        "calendar_create", "alarm_create", "alarm_delete",
        "request_permission"
    )

    /** 同一轮内允许执行的次数：首次 + 一次重试 */
    const val MAX_ATTEMPTS = 2

    enum class Decision { EXECUTE, REUSE, BLOCK }

    data class Prior(val status: String, val attempts: Int, val result: String)

    fun guarded(tool: String): Boolean = tool in GUARDED

    fun key(runId: Long, tool: String, args: JSONObject): String {
        val raw = "$runId|$tool|${canonicalArgs(args)}"
        val md = MessageDigest.getInstance("SHA-256")
        md.update(raw.toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 参数按 key 排序后序列化，模型换个字段顺序也算同一个操作 */
    fun canonicalArgs(args: JSONObject): String =
        args.keys().asSequence().toList().sorted()
            .joinToString("&") { "$it=${args.opt(it).toString().trim()}" }

    fun decide(prior: Prior?): Decision = when {
        prior == null -> Decision.EXECUTE
        prior.status == "done" -> Decision.REUSE
        prior.attempts >= MAX_ATTEMPTS -> Decision.BLOCK
        else -> Decision.EXECUTE
    }

    fun reuseNotice(result: String): String =
        "〔已执行〕这个操作本轮之前已经成功过，为避免重复，本次没有再次执行。当时的结果：\n" +
            result.take(500)

    fun retryNotice(): String =
        "〔重试〕上一次执行中断，实际结果未知（可能已经生效）。如需核实请先用只读工具确认，不要假设失败。"

    fun blockNotice(tool: String): String =
        "〔拒绝〕$tool 在本轮已经尝试 $MAX_ATTEMPTS 次，结果仍未确认。为了不重复发送或重复写入，" +
            "系统不再执行。请直接告诉用户实际情况，由用户判断是否手动再操作一次。"
}
