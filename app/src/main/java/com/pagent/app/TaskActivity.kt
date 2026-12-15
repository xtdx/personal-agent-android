package com.pagent.app

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import android.widget.EditText
import com.pagent.app.platform.TaskScheduler
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.storage.Db
import com.pagent.app.core.task.TaskManager

class TaskActivity : AppCompatActivity() {

    private lateinit var db: Db
    private lateinit var manager: TaskManager
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        manager = TaskManager(db, LlmClient())

        val scroll = ScrollView(this)
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        scroll.addView(container)
        setContentView(scroll)
        render()
    }

    private fun render() {
        container.removeAllViews()
        val ordered = manager.ordered()
        container.addView(header("任务总览（共 ${ordered.size} 条，按执行优先级排序）"))

        val qState = com.pagent.app.core.agent.AgentQueue.snapshot()
        container.addView(section("执行队列（用户消息 > 主动 > 后台）", Color.parseColor("#0B6E4F")))
        if (qState.isEmpty()) container.addView(hint("当前无排队任务"))
        qState.forEach { container.addView(TextView(this).apply { text = it; textSize = 13f; setTextColor(Color.DKGRAY) }) }
        val resumable = com.pagent.app.core.agent.Workflow.resumable(
            db.runsByStatus(com.pagent.app.core.agent.Workflow.RUNNING),
            System.currentTimeMillis()
        )
        if (resumable.isNotEmpty()) {
            container.addView(section("未完成的执行（进程被杀后自动续跑，${resumable.size} 条）", Color.parseColor("#8A4B00")))
            resumable.forEach { r ->
                container.addView(TextView(this).apply {
                    text = "#${r.id} 已完成 ${r.step}/${r.budget} 步 · 尝试 ${r.attempt} 次 · ${r.userText.take(40)}"
                    textSize = 13f; setTextColor(Color.DKGRAY)
                })
            }
        }
        val subs = com.pagent.app.core.agent.SubAgent.statusSnapshot()
        if (subs.isNotEmpty()) {
            container.addView(section("子智能体（${subs.size} 个在跑）", Color.parseColor("#0B6E4F")))
            subs.forEach { container.addView(TextView(this).apply { text = it; textSize = 13f; setTextColor(Color.DKGRAY) }) }
        }

        val proactive = ordered.filter { it.kind == "proactive" }
        val normal = ordered.filter { it.kind != "proactive" }

        container.addView(section("主动任务（高优先级，${proactive.size} 条）", Color.parseColor("#B3261E")))
        if (proactive.isEmpty()) container.addView(hint("暂无主动任务。说“每天 8 点提醒我…”这类需求会自动进入这里。"))
        proactive.forEachIndexed { i, t -> container.addView(row(t, i + 1)) }

        container.addView(section("普通任务（${normal.size} 条）", Color.parseColor("#1A1A1A")))
        if (normal.isEmpty()) container.addView(hint("暂无普通任务。发送新需求后会自动对账更新。"))
        normal.forEachIndexed { i, t -> container.addView(row(t, i + 1)) }

        renderMonitors()

        container.addView(Button(this).apply {
            text = "刷新"
            setOnClickListener { render() }
        })
    }

    private fun header(text: String) = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 0, 0, 24)
    }

    private fun section(text: String, color: Int) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color)
        setPadding(0, 32, 0, 12)
    }

    private fun hint(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.GRAY)
        setPadding(0, 8, 0, 8)
    }

    /** 条件监控：脚本自己判断，命中才叫醒 Agent */
    private fun renderMonitors() {
        val list = runCatching { db.monitors() }.getOrDefault(emptyList())
        container.addView(section("条件监控（${list.size} 条，命中才提醒）", Color.parseColor("#7A3E9D")))
        if (list.isEmpty()) {
            container.addView(hint("暂无监控。跟 Agent 说「帮我盯着某商品降价」就会自动创建。"))
            return
        }
        list.forEach { m ->
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 10, 0, 10)
            }
            box.addView(TextView(this).apply {
                text = "#${m.id} ${m.title}"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            })
            box.addView(TextView(this).apply {
                text = com.pagent.app.core.monitor.Monitor.describe(m.rule()) +
                    "\n每 ${m.intervalMin} 分钟 · 已命中 ${m.hits} 次 · " +
                    (if (m.state == "active") "运行中" else "已暂停") +
                    "\n最近：${m.lastValue.ifBlank { "尚未检查" }}"
                textSize = 12f
                setTextColor(Color.DKGRAY)
            })
            box.addView(Button(this).apply {
                text = "删除"
                setOnClickListener {
                    runCatching { com.pagent.app.platform.MonitorScheduler.cancel(this@TaskActivity, m.id) }
                    db.deleteMonitor(m.id)
                    render()
                }
            })
            container.addView(box)
        }
    }

    private fun row(t: Db.TaskRow, order: Int): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 12, 0, 12)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val pTag = when (t.priority) { 0 -> "P0 紧急" ; 2 -> "P2 可延后"; else -> "P1 普通" }
        val allNodes = manager.tasks().map {
            com.pagent.app.core.task.TaskGraph.Node(it.id, it.title, com.pagent.app.core.task.TaskGraph.parseDeps(it.deps), it.status)
        }
        val selfNode = allNodes.firstOrNull { it.id == t.id }
        val blockedDeps = selfNode?.let { com.pagent.app.core.task.TaskGraph.blockedBy(it, allNodes) } ?: emptyList()
        val title = TextView(this).apply {
            text = "$order. ${t.title}  〔$pTag · ${t.status}${if (t.retryCount > 0) " · 已重试 ${t.retryCount}/${t.maxRetry}" else ""}〕"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
        }
        box.addView(title)
        if (t.detail.isNotBlank()) box.addView(TextView(this).apply {
            text = t.detail.take(200); textSize = 13f; setTextColor(Color.DKGRAY)
        })
        if (t.deps.isNotBlank()) box.addView(TextView(this).apply {
            text = "依赖：${t.deps}"
            textSize = 12f
            setTextColor(if (blockedDeps.isEmpty()) Color.parseColor("#0B6E4F") else Color.parseColor("#B3261E"))
        })
        if (blockedDeps.isNotEmpty()) box.addView(TextView(this).apply {
            text = "等待上游完成：${blockedDeps.joinToString("、")}（完成后自动放行）"
            textSize = 12f; setTextColor(Color.parseColor("#8A4B00"))
        })
        box.addView(TextView(this).apply {
            text = if (t.triggerAt > 0) {
                "触发：" + (if (t.repeatRule.isNotBlank()) "每天 " else "") +
                    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(t.triggerAt)) +
                    "　（" + (if (t.lastRun > 0) "上次执行 " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(t.lastRun)) else "尚未执行") + "）"
            } else "触发：未设置"
            textSize = 12f
            setTextColor(if (t.triggerAt > 0) Color.parseColor("#0B6E4F") else Color.GRAY)
        })
        box.addView(TextView(this).apply {
            text = "#${t.id}  创建于 ${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(t.createdAt))}"
            textSize = 11f; setTextColor(Color.GRAY)
        })

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(Button(this).apply {
            text = "完成"
            setOnClickListener {
                db.updateTask(t.id, status = "done", retryCount = 0)
                com.pagent.app.platform.TaskRunner.releaseDependents(this@TaskActivity, t.title)
                render()
            }
        })
        bar.addView(Button(this).apply {
            text = if (t.status == "failed") "重跑" else "立即执行"
            setOnClickListener {
                db.updateTask(t.id, status = "pending", retryCount = 0, triggerAt = System.currentTimeMillis())
                com.pagent.app.platform.TaskRunner.enqueue(this@TaskActivity, t.id)
                render()
            }
        })
        bar.addView(Button(this).apply {
            text = "调优先级"
            setOnClickListener {
                val opts = arrayOf("P0 紧急（用户消息之后最先跑）", "P1 普通", "P2 可延后（后台剩余时间跑）")
                AlertDialog.Builder(this@TaskActivity)
                    .setTitle("任务 #${t.id} 优先级")
                    .setItems(opts) { _, which -> db.updateTask(t.id, priority = which); render() }
                    .show()
            }
        })
        bar.addView(Button(this).apply {
            text = if (t.kind == "proactive") "降为普通" else "升为主动"
            setOnClickListener {
                db.updateTask(t.id, kind = if (t.kind == "proactive") "normal" else "proactive")
                render()
            }
        })
        bar.addView(Button(this).apply {
            text = "设置触发"
            setOnClickListener {
                val input = EditText(this@TaskActivity).apply {
                    hint = "daily 08:00 或 2026-11-25 08:00"
                    setText(
                        if (t.triggerAt <= 0) "" else if (t.repeatRule.isNotBlank()) "daily " +
                            java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date(t.triggerAt))
                        else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(t.triggerAt))
                    )
                }
                AlertDialog.Builder(this@TaskActivity)
                    .setTitle("设置触发时间")
                    .setView(input)
                    .setPositiveButton("保存") { _, _ ->
                        val parsed = manager.parseTrigger(input.text.toString())
                        if (parsed == null) {
                            android.widget.Toast.makeText(this@TaskActivity, "格式不对，示例：daily 08:00", android.widget.Toast.LENGTH_SHORT).show()
                        } else {
                            db.updateTask(t.id, triggerAt = parsed.first, repeatRule = parsed.second, status = "pending")
                            TaskScheduler.schedule(this@TaskActivity, t.id, parsed.first)
                            render()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        })
        bar.addView(Button(this).apply {
            text = "取消触发"
            setOnClickListener {
                TaskScheduler.cancel(this@TaskActivity, t.id)
                db.updateTask(t.id, triggerAt = 0L, repeatRule = "")
                render()
            }
        })
        bar.addView(Button(this).apply {
            text = if (t.allowWrite) "后台写：允许" else "后台写：需确认"
            setOnClickListener {
                db.updateTask(t.id, allowWrite = !t.allowWrite)
                render()
            }
        })
        bar.addView(Button(this).apply {
            text = "记录"
            setOnClickListener {
                val recs = db.taskRecords(t.id)
                val text = if (recs.isEmpty()) "该任务还没有执行记录" else recs.joinToString("\n\n") { r ->
                    val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                    "〔${fmt.format(java.util.Date(r.createdAt))}〕\n请求：${r.request.take(120)}\n" +
                        (if (r.toolLog.isBlank()) "" else "工具：${r.toolLog.take(500)}\n") +
                        "回复：${r.reply.take(300)}"
                }
                AlertDialog.Builder(this@TaskActivity)
                    .setTitle("任务 #${t.id} 执行记录")
                    .setMessage(text)
                    .setPositiveButton("关闭", null)
                    .show()
            }
        })
        bar.addView(Button(this).apply {
            text = "删除"
            setOnClickListener { db.deleteTask(t.id); render() }
        })
        box.addView(bar)
        return box
    }
}
