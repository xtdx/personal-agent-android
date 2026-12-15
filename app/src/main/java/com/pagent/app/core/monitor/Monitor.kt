package com.pagent.app.core.monitor

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 条件监控的判定逻辑。
 *
 * 和「定时任务」的区别：定时任务是到点就叫醒模型；监控是脚本自己取数、自己比，
 * 只有条件成立才唤醒 Agent，所以盯一天价格也只花一次 token。
 *
 * 支持两种条件：
 * - path 为空：盯整页变化（内容哈希变了就命中）
 * - path 有值：从 JSON 里取字段再比较（如 data.price 小于 800）
 *
 * 纯逻辑，不依赖 Android，可 JVM 单测。
 */
object Monitor {

    const val MIN_INTERVAL = 15
    const val DEFAULT_INTERVAL = 60

    val OPS = listOf(">", ">=", "<", "<=", "==", "!=", "contains", "not_contains")

    data class Rule(
        val url: String,
        val path: String = "",
        val op: String = ">",
        val value: String = ""
    )

    data class Verdict(
        val hit: Boolean,
        val observed: String,
        val hash: String,
        /** 条件暂时取不到数据（不算失败，下次再看） */
        val skipped: Boolean = false
    )

    fun hash(body: String): String {
        val md = MessageDigest.getInstance("MD5")
        md.update(body.toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 极简 JSON 路径：a.b.0.c，支持数组下标 */
    fun extract(body: String, path: String): String? {
        if (path.isBlank()) return null
        var cur: Any = runCatching { JSONObject(body.trim().removePrefix("\uFEFF")) }.getOrNull() ?: return null
        for (seg in path.trim().trimStart('$').trimStart('.').split(".")) {
            if (seg.isEmpty()) continue
            cur = when (val c = cur) {
                is JSONObject -> if (c.has(seg)) c.get(seg) else return null
                is JSONArray -> seg.toIntOrNull()?.takeIf { it in 0 until c.length() }?.let { c.get(it) } ?: return null
                else -> return null
            }
        }
        return when (cur) {
            is String -> cur
            JSONObject.NULL -> null
            else -> cur.toString()
        }
    }

    fun compare(observed: String, op: String, target: String): Boolean {
        val a = observed.trim()
        val b = target.trim()
        val na = a.toDoubleOrNull()
        val nb = b.toDoubleOrNull()
        if (na != null && nb != null) {
            return when (op) {
                ">" -> na > nb
                ">=" -> na >= nb
                "<" -> na < nb
                "<=" -> na <= nb
                "==" -> na == nb
                "!=" -> na != nb
                "contains", "not_contains" -> a.contains(b)
                else -> false
            }
        }
        return when (op) {
            "==" -> a == b
            "!=" -> a != b
            ">" -> a > b
            ">=" -> a >= b
            "<" -> a < b
            "<=" -> a <= b
            "contains" -> a.contains(b)
            "not_contains" -> !a.contains(b)
            else -> false
        }
    }

    fun evaluate(rule: Rule, body: String, lastHash: String): Verdict {
        val h = hash(body)
        if (rule.path.isBlank()) {
            // 整页变化：第一次只记基线，不算命中
            val first = lastHash.isBlank()
            return Verdict(
                hit = !first && h != lastHash,
                observed = if (first) "已记录基线，之后有变化才提醒" else if (h == lastHash) "内容无变化" else "页面内容有变化",
                hash = h
            )
        }
        val v = extract(body, rule.path)
            ?: return Verdict(false, "取不到 ${rule.path} 的值，可能接口结构变了", h, skipped = true)
        val hit = compare(v, rule.op, rule.value)
        return Verdict(hit, "当前值 $v（判定 ${rule.op} ${rule.value}）", h)
    }

    /** 下一次检查时间；间隔下限 [MIN_INTERVAL] 分钟，免得把手机电池抽干 */
    fun nextAt(now: Long, intervalMin: Int): Long =
        now + intervalMin.coerceAtLeast(MIN_INTERVAL) * 60_000L

    fun describe(rule: Rule): String =
        if (rule.path.isBlank()) "监控 ${rule.url} 的内容变化"
        else "监控 ${rule.url} 的 ${rule.path} ${rule.op} ${rule.value}"

    /** 命中后交给 Agent 的指令 */
    fun wakePrompt(title: String, rule: Rule, verdict: Verdict): String = buildString {
        append("监控条件已命中：").append(title).append("\n")
        append("条件：").append(describe(rule)).append("\n")
        append("观测：").append(verdict.observed).append("\n")
        append("请用一两句话告诉用户这件事已经发生，说明关键数值。")
        append("如果用户此前表达过命中后要做什么（比如比价、下单提醒），就在不涉及付款和发送的前提下把事情推进到只剩人工确认，然后说明还需用户做哪一步。")
        append("不要重复创建同一个监控。")
    }
}
