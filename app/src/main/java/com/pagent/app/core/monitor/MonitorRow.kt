package com.pagent.app.core.monitor

/** 一条监控任务（落库行） */
data class MonitorRow(
    val id: Long,
    val title: String,
    val url: String,
    val path: String,
    val op: String,
    val value: String,
    val intervalMin: Int,
    val state: String,
    val lastCheck: Long,
    val lastValue: String,
    val lastHash: String,
    val hits: Int,
    /** 上次命中时间，用于冷却，避免条件长期成立时反复提醒 */
    val lastHit: Long = 0L
) {
    fun rule(): Monitor.Rule = Monitor.Rule(url, path, op, value)

    val active: Boolean get() = state == "active"
}
