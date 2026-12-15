package com.pagent.app.platform

import android.content.Context
import com.pagent.app.core.monitor.Monitor
import com.pagent.app.core.storage.Db
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 条件监控的执行器。
 *
 * 关键点：取数和判断都在脚本层完成，只有条件命中才建任务唤醒 Agent。
 * 所以「帮我盯着这个价格」可以每 60 分钟看一眼，一天也只花一次 token。
 */
object MonitorEngine {

    /** 条件持续成立时的提醒冷却，避免每小时都弹一次 */
    private const val COOLDOWN = 6 * 3600 * 1000L

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** 闹钟到点：检查这一条，然后安排下一次 */
    fun onAlarm(context: Context, monitorId: Long) {
        val db = Db(context)
        val m = db.monitorById(monitorId) ?: return
        if (!m.active) return
        check(context, db, m.id)
        val fresh = db.monitorById(monitorId) ?: return
        if (fresh.active) {
            MonitorScheduler.schedule(context, fresh.id, Monitor.nextAt(System.currentTimeMillis(), fresh.intervalMin))
        }
    }

    /** 所有到点未检查的监控（开机补跑用） */
    fun runDue(context: Context) {
        val db = Db(context)
        val now = System.currentTimeMillis()
        db.monitors().filter { it.active && now - it.lastCheck >= it.intervalMin * 60_000L }.forEach {
            check(context, db, it.id)
        }
    }

    /**
     * 检查一条监控。返回是否命中并唤醒。
     * 失败与「取不到值」只更新状态，不打断后续排期。
     */
    fun check(context: Context, db: Db, id: Long): Boolean {
        val m = db.monitorById(id) ?: return false
        val rule = m.rule()
        val body = runCatching { fetch(rule.url) }.getOrNull()
        if (body == null) {
            db.updateMonitor(id, lastCheck = System.currentTimeMillis(), lastValue = "取数失败，稍后重试")
            return false
        }
        val v = Monitor.evaluate(rule, body, m.lastHash)
        val now = System.currentTimeMillis()
        db.updateMonitor(
            id,
            lastCheck = now,
            lastHash = v.hash,
            lastValue = v.observed
        )
        if (!v.hit) return false
        if (now - m.lastHit < COOLDOWN) return false

        db.updateMonitor(id, hits = m.hits + 1, lastHit = now)
        wake(context, db, id, v.observed)
        return true
    }

    /** 命中后：建一条主动任务走统一队列，跑完自动收尾，顺带把结果推到通知栏 */
    private fun wake(context: Context, db: Db, id: Long, observed: String) {
        val m = db.monitorById(id) ?: return
        val prompt = Monitor.wakePrompt(m.title, m.rule(), Monitor.Verdict(true, observed, "", false))
        val taskId = db.addTask(
            kind = "proactive",
            title = "监控命中：${m.title}",
            detail = prompt,
            deps = "",
            triggerAt = System.currentTimeMillis(),
            priority = 0
        )
        TaskRunner.enqueue(context.applicationContext, taskId)
    }

    private fun fetch(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) PA-Android")
            .header("Accept", "*/*")
            .build()
        return http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            r.body?.string().orEmpty().take(200_000)
        }
    }

    /** 建监控：先抓一次做基线，之后只报变化 */
    fun create(
        context: Context, db: Db,
        title: String, url: String, path: String, op: String, value: String, intervalMin: Int
    ): Long {
        val rule = Monitor.Rule(url, path, op, value)
        val baseline = runCatching { fetch(url) }.getOrNull()
        val hash = baseline?.let { Monitor.hash(it) } ?: ""
        val lastValue = if (path.isBlank()) {
            if (hash.isBlank()) "基线未取到，下次再试" else "已记录基线"
        } else {
            baseline?.let { Monitor.extract(it, path) }?.let { "当前值 $it" } ?: "暂未取到该字段"
        }
        val id = db.addMonitor(
            title = title, url = url, path = path, op = op, value = value,
            intervalMin = intervalMin.coerceAtLeast(Monitor.MIN_INTERVAL),
            lastHash = hash, lastValue = lastValue
        )
        MonitorScheduler.schedule(context, id, Monitor.nextAt(System.currentTimeMillis(), intervalMin))
        return id
    }
}
