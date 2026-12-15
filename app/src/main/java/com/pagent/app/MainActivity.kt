package com.pagent.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.agent.AgentListener
import com.pagent.app.core.agent.AgentRuntime
import com.pagent.app.platform.PlatformTools
import androidx.core.app.ActivityCompat
import androidx.appcompat.app.AlertDialog
import com.pagent.app.core.agent.ConfirmationGate
import com.pagent.app.core.task.TaskManager
import com.pagent.app.core.agent.EvolutionEngine
import com.pagent.app.core.agent.Tools
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.sandbox.Sandbox
import com.pagent.app.core.storage.Db
import com.pagent.app.platform.AsrManager
import com.pagent.app.platform.ImageUtil
import com.pagent.app.platform.TtsManager
import java.util.ArrayDeque
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var transcript: TextView
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView
    private lateinit var settings: SettingsStore
    private lateinit var db: Db
    private lateinit var runtime: AgentRuntime
    private lateinit var sandbox: Sandbox
    private lateinit var tts: TtsManager
    private lateinit var asr: AsrManager

    private val client = LlmClient()
    private val io = Executors.newSingleThreadExecutor()
    private val taskIo = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val sb = StringBuilder()

    private var convId: Long = -1L
    private var imagePath: String? = null
    private var imageUrl: String? = null
    private var turnRunning = false
    private val pendingTurns = ArrayDeque<Req>()
    private val turnIo = Executors.newSingleThreadExecutor()

    private data class Req(val text: String, val imgUrl: String?, val shown: String)

    private val taskResultReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, intent: android.content.Intent?) {
            val title = intent?.getStringExtra("title").orEmpty()
            val result = intent?.getStringExtra("result").orEmpty()
            append("〔任务结果〕$title\n$result")
            toast("任务已有结果：$title")
        }
    }

    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        io.execute {
            val pair = ImageUtil.loadAndEncode(this, uri)
            main.post {
                if (pair == null) {
                    toast("图片读取失败")
                } else {
                    imagePath = pair.first
                    imageUrl = pair.second
                    toast("已添加图片，发送时将自动使用多模态模型")
                }
            }
        }
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else toast("需要麦克风权限")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        transcript = findViewById(R.id.transcriptText)
        input = findViewById(R.id.inputEdit)
        status = findViewById(R.id.statusText)
        scroll = findViewById(R.id.scrollView)

        settings = SettingsStore(this)
        db = Db(this)
        sandbox = Sandbox(filesDir, settings.sandboxStrict)
        val tools = Tools(this, db, sandbox, settings)
        runtime = AgentRuntime(db, client, tools, EvolutionEngine(client, db), settings)
        tts = TtsManager(this)
        asr = AsrManager(this)

        runCatching { db.purgeOlderThan(settings.historyCutoff()) }
        convId = db.conversations().firstOrNull()?.first ?: db.createConversation("默认会话")
        loadHistory()
        refreshChips()

        findViewById<Button>(R.id.sendButton).setOnClickListener { send() }
        val menuRow = findViewById<android.widget.LinearLayout>(R.id.menuRow)
        findViewById<Button>(R.id.settingsButton).setOnClickListener {
            menuRow.visibility = if (menuRow.visibility == android.view.View.VISIBLE) android.view.View.GONE else android.view.View.VISIBLE
        }
        findViewById<Button>(R.id.settingsEntry).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.taskButton).setOnClickListener {
            startActivity(Intent(this, TaskActivity::class.java))
        }
        findViewById<Button>(R.id.memoryButton).setOnClickListener {
            startActivity(Intent(this, MemoryActivity::class.java))
        }
        findViewById<Button>(R.id.skillsButton).setOnClickListener {
            startActivity(Intent(this, SkillsActivity::class.java))
        }
        findViewById<Button>(R.id.evolutionButton).setOnClickListener {
            startActivity(Intent(this, EvolutionActivity::class.java))
        }
        findViewById<Button>(R.id.imageButton).setOnClickListener { imagePicker.launch("image/*") }
        findViewById<Button>(R.id.micButton).setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                startListening()
            } else {
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        renderStatus()
        if (settings.alwaysOn) {
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    this, Intent(this, com.pagent.app.platform.ProactiveService::class.java)
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this, taskResultReceiver,
                android.content.IntentFilter(com.pagent.app.platform.TaskRunner.ACTION_TASK_RESULT),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    override fun onStop() {
        runCatching { unregisterReceiver(taskResultReceiver) }
        super.onStop()
    }

    /** 有该做的事才把建议条亮出来；点一下直接把意图填进输入框并发送 */
    private fun refreshChips() {
        val row = findViewById<android.widget.LinearLayout>(R.id.chipsRow)
        val scroll = findViewById<android.widget.HorizontalScrollView>(R.id.chipsScroll)
        io.execute {
            val items = mutableListOf<Pair<String, String>>()
            runCatching {
                val tasks = db.tasks()
                if (tasks.isNotEmpty()) {
                    val proactive = tasks.count { it.kind == "proactive" }
                    items.add((if (proactive > 0) "在办 ${tasks.size} 件（主动 $proactive）" else "在办 ${tasks.size} 件事") to "现在有哪些任务，先做哪件？")
                    tasks.filter { it.triggerAt > 0 && it.triggerAt - System.currentTimeMillis() in 1..(24 * 3600_000L) }
                        .minByOrNull { it.triggerAt }?.let { t ->
                            val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date(t.triggerAt))
                            items.add("$fmt ${t.title.take(10)}" to "到点该做的 ${t.title} 准备好了吗")
                        }
                }
            }
            runCatching {
                val events = PlatformTools.calendarList(this, 1, 3)
                if (!events.contains("暂无") && events.isNotBlank()) items.add("今天有日程" to "今天有什么安排？帮我梳理一下")
            }
            runCatching {
                val alarms = PlatformTools.alarmList(db)
                if (!alarms.contains("暂无") && alarms.isNotBlank()) items.add("闹钟在响" to "")
            }
            main.post {
                row.removeAllViews()
                if (items.isEmpty()) {
                    scroll.visibility = android.view.View.GONE
                } else {
                    scroll.visibility = android.view.View.VISIBLE
                    items.take(4).forEach { (label, action) ->
                        row.addView(chip(label, action))
                    }
                }
            }
        }
    }

    private fun chip(label: String, action: String): TextView {
        val bg = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 40f
            setColor(android.graphics.Color.parseColor("#EEF3FF"))
            setStroke(2, android.graphics.Color.parseColor("#C9D8F5"))
        }
        return TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(android.graphics.Color.parseColor("#1A2B4A"))
            setBackground(bg)
            setPadding(28, 14, 28, 14)
            setOnClickListener {
                if (action.isNotBlank()) {
                    input.setText(action)
                    send()
                } else {
                    toast("这条只是状态提示")
                }
            }
        }.also { (it.layoutParams as? android.widget.LinearLayout.LayoutParams)?.marginEnd = 12 }
    }

    override fun onResume() {
        super.onResume()
        refreshChips()
        ConfirmationGate.enabled = settings.confirmWrites
        ConfirmationGate.registerUi { req, done ->
            main.post {
                AlertDialog.Builder(this)
                    .setTitle("${req.title}：${req.tool}")
                    .setMessage(req.detail)
                    .setCancelable(false)
                    .setPositiveButton("同意执行") { _, _ ->
                        append("〔确认〕已同意：${req.tool}")
                        done(true)
                    }
                    .setNegativeButton("拒绝") { _, _ ->
                        append("〔确认〕已拒绝：${req.tool}")
                        done(false)
                    }
                    .show()
            }
        }
        PlatformTools.permissionRequester = { perms ->
            main.post { ActivityCompat.requestPermissions(this, perms, 2001) }
        }
        super.onResume()
        if (!com.pagent.app.core.AuthStore(this).isLoggedIn()) {
            startActivity(Intent(this, AuthActivity::class.java))
            finish()
            return
        }
        renderStatus()
        sandbox.strict = settings.sandboxStrict
    }

    private fun renderStatus() {
        val cfg = settings.load()
        status.text = if (cfg == null) "未配置" else "${cfg.label}·${cfg.textModel}"
    }

    private fun loadHistory() {
        sb.setLength(0)
        db.messages(convId).forEach { m ->
            when (m.role) {
                "user" -> sb.append("你：${m.content}\n\n")
                "assistant" -> sb.append("Agent：${m.content}\n\n")
                "tool" -> sb.append("〔工具〕${m.content.take(160)}\n\n")
            }
        }
        if (sb.isEmpty()) sb.append("先点右上角「设置」配置模型，再开始。\n")
        transcript.text = sb.toString()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    @Volatile
    private var streaming = false

    /** 流式增量：首块打上「Agent：」前缀，之后逐字追加 */
    private fun streamDelta(delta: String) {
        if (delta.isEmpty()) return
        if (!streaming) {
            streaming = true
            sb.append("Agent：")
        }
        sb.append(delta)
        transcript.text = sb.toString()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** 结束流式段落，返回是否真的流式输出过 */
    private fun endStream(): Boolean {
        if (!streaming) return false
        streaming = false
        sb.append("\n\n")
        transcript.text = sb.toString()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return true
    }

    private fun append(line: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { append(line) }
            return
        }
        sb.append(line).append("\n\n")
        transcript.text = sb.toString()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun toast(msg: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
        } else {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun send() {
        val cfg = settings.load()
        if (cfg == null) { toast("请先在设置中配置模型"); return }
        val text = input.text.toString().trim()
        if (text.isEmpty() && imageUrl == null) return
        val hasImage = imageUrl != null
        val shown = if (text.isEmpty()) "［图片］" else if (hasImage) "$text ［图片］" else text
        input.setText("")
        append("你：$shown")
        val req = Req(text.ifBlank { "请看这张图片" }, imageUrl, shown)
        imagePath = null; imageUrl = null
        if (turnRunning) {
            pendingTurns.addLast(req)
            append("〔排队〕前面还有 ${pendingTurns.size} 条，处理完会自动接上")
            return
        }
        startTurn(cfg, req)
    }

    private fun startTurn(cfg: com.pagent.app.core.llm.ModelConfig, req: Req) {
        turnRunning = true
        // 用户优先：若后台任务正在跑，让它下一步让路
        com.pagent.app.core.agent.AgentQueue.userTurnStarted()
        // 轻量路由：闲聊/解释/翻译不背工具说明，也不必做任务对账（对账本身要调一次模型）
        val route = com.pagent.app.core.agent.IntentRouter.route(req.text, req.imgUrl != null)
        val taskIdRef = java.util.concurrent.CompletableFuture<Long?>()
        if (route == com.pagent.app.core.agent.IntentRouter.Route.CHAT) {
            taskIdRef.complete(null)
        } else {
            taskIo.execute {
                val sync = runCatching { TaskManager(db, client).sync(cfg, req.shown) }
                    .getOrElse { TaskManager.SyncResult("任务对账失败：${it.message}", null) }
                taskIdRef.complete(sync.taskId)
                val summary = sync.summary
                runCatching {
                    db.tasks().filter { it.triggerAt > 0 }.forEach { t ->
                        com.pagent.app.platform.TaskScheduler.schedule(this, t.id, t.triggerAt)
                    }
                }
                main.post { append("〔任务〕$summary") }
            }
        }
        val listener = object : AgentListener {
            override fun onAssistant(text: String) {
                main.post {
                    // 已经边流边显示过，就不再整段重贴
                    if (!endStream()) append("Agent：$text")
                    if (settings.ttsEnabled) tts.speak(text)
                }
            }
            override fun onAssistantDelta(delta: String) {
                main.post { streamDelta(delta) }
            }
            override fun onToolEvent(line: String) {
                main.post { append("〔工具〕$line") }
            }
            override fun onError(message: String) {
                main.post {
                    endStream()
                    append("系统：$message")
                }
            }
        }
        io.execute {
            val taskId = if (route == com.pagent.app.core.agent.IntentRouter.Route.CHAT) null
                else runCatching { taskIdRef.get(10, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull()
            val ok = try {
                if (route == com.pagent.app.core.agent.IntentRouter.Route.CHAT) {
                    runtime.runQuick(cfg, convId, req.text, req.imgUrl, listener, streaming = true)
                } else {
                    runtime.run(cfg, convId, req.text, req.imgUrl, listener, taskIdSupplier = { taskId }, streaming = true)
                }
            } catch (e: Throwable) {
                listener.onError("执行异常：" + (e.message ?: e.javaClass.simpleName))
                false
            }
            main.post {
                if (!ok) renderStatus()
                drainTurns()
            }
        }
    }

    private fun drainTurns() {
        val next = pendingTurns.pollFirst()
        val cfg = settings.load()
        if (next != null && cfg != null) {
            startTurn(cfg, next)
        } else {
            turnRunning = false
        }
    }

    private fun startListening() {
        toast("请说话…")
        asr.start(onResult = { text ->
            main.post {
                input.setText(text)
                send()
            }
        }, onError = { msg ->
            main.post { toast(msg) }
        })
    }

    override fun onDestroy() {
        asr.stop()
        tts.shutdown()
        io.shutdown()
        turnIo.shutdown()
        super.onDestroy()
    }
}
