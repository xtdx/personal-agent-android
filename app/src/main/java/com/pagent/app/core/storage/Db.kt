package com.pagent.app.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Msg(val id: Long, val role: String, val content: String, val imagePath: String?, val createdAt: Long)
data class MemoryItem(val id: Long, val kind: String, val text: String, val keywords: String, val confidence: Double, val source: String, val updatedAt: Long)
data class SkillItem(val id: Long, val name: String, val description: String, val body: String, val toolsJson: String, val enabled: Boolean, val version: Int)
data class AlarmItem(val id: Long, val label: String, val hour: Int, val minute: Int, val enabled: Boolean)
data class EvoItem(val id: Long, val target: String, val payload: String, val status: String, val createdAt: Long)

class Db(context: Context) : SQLiteOpenHelper(context, "pa.db", null, 11) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE conversations(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, created_at INTEGER)")
        db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, conversation_id INTEGER, role TEXT, content TEXT, image_path TEXT, created_at INTEGER)")
        db.execSQL("CREATE TABLE memories(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, text TEXT, keywords TEXT, confidence REAL, source TEXT, updated_at INTEGER)")
        db.execSQL("CREATE TABLE skills(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, description TEXT, body TEXT, tools_json TEXT, enabled INTEGER, version INTEGER, created_at INTEGER)")
        db.execSQL("CREATE TABLE prompt_versions(id INTEGER PRIMARY KEY AUTOINCREMENT, scope TEXT, content TEXT, version INTEGER, created_at INTEGER)")
        db.execSQL("CREATE TABLE evolution_log(id INTEGER PRIMARY KEY AUTOINCREMENT, target TEXT, payload TEXT, status TEXT, created_at INTEGER, applied_at INTEGER)")
        db.execSQL("CREATE TABLE profile(id INTEGER PRIMARY KEY AUTOINCREMENT, content TEXT, updated_at INTEGER)")
        db.execSQL("CREATE TABLE alarms(id INTEGER PRIMARY KEY AUTOINCREMENT, label TEXT, hour INTEGER, minute INTEGER, enabled INTEGER, created_at INTEGER)")
        db.execSQL("CREATE TABLE notifications(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT, title TEXT, body TEXT, created_at INTEGER)")
        db.execSQL("CREATE TABLE tasks(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, title TEXT, detail TEXT, deps TEXT, status TEXT, created_at INTEGER, updated_at INTEGER, trigger_at INTEGER DEFAULT 0, repeat_rule TEXT DEFAULT '', last_run INTEGER DEFAULT 0, allow_write INTEGER DEFAULT 0, priority INTEGER DEFAULT 1, retry_count INTEGER DEFAULT 0, max_retry INTEGER DEFAULT 2)")
        db.execSQL("CREATE TABLE summaries(conversation_id INTEGER PRIMARY KEY, content TEXT, upto_id INTEGER, updated_at INTEGER)")
        db.execSQL("CREATE TABLE task_records(id INTEGER PRIMARY KEY AUTOINCREMENT, task_id INTEGER, request TEXT, tool_log TEXT, reply TEXT, created_at INTEGER)")
        db.execSQL("CREATE TABLE runs(id INTEGER PRIMARY KEY AUTOINCREMENT, conv_id INTEGER, task_id INTEGER, kind TEXT, user_text TEXT, image_url TEXT, status TEXT, step INTEGER DEFAULT 0, budget INTEGER DEFAULT 6, attempt INTEGER DEFAULT 0, error TEXT, created_at INTEGER, updated_at INTEGER)")
        db.execSQL("CREATE TABLE run_steps(id INTEGER PRIMARY KEY AUTOINCREMENT, run_id INTEGER, idx INTEGER, role TEXT, content TEXT, created_at INTEGER)")
        db.execSQL("CREATE TABLE side_effects(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT UNIQUE, tool TEXT, args TEXT, status TEXT, attempts INTEGER DEFAULT 0, result TEXT, created_at INTEGER, updated_at INTEGER)")
        db.execSQL("CREATE TABLE monitors(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, url TEXT, path TEXT, op TEXT, value TEXT, interval_min INTEGER DEFAULT 60, state TEXT DEFAULT 'active', last_check INTEGER DEFAULT 0, last_value TEXT, last_hash TEXT, hits INTEGER DEFAULT 0, last_hit INTEGER DEFAULT 0, created_at INTEGER, updated_at INTEGER)")
        db.execSQL("CREATE INDEX idx_msg_conv ON messages(conversation_id)")
        db.execSQL("CREATE INDEX idx_step_run ON run_steps(run_id)")
        db.execSQL("CREATE INDEX idx_rec_task ON task_records(task_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS alarms(id INTEGER PRIMARY KEY AUTOINCREMENT, label TEXT, hour INTEGER, minute INTEGER, enabled INTEGER, created_at INTEGER)")
        }
        if (oldVersion < 3) {
            db.execSQL("CREATE TABLE IF NOT EXISTS profile(id INTEGER PRIMARY KEY AUTOINCREMENT, content TEXT, updated_at INTEGER)")
        }
        if (oldVersion < 4) {
            db.execSQL("CREATE TABLE IF NOT EXISTS tasks(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, title TEXT, detail TEXT, deps TEXT, status TEXT, created_at INTEGER, updated_at INTEGER)")
        }
        if (oldVersion < 7) {
            db.execSQL("CREATE TABLE IF NOT EXISTS summaries(conversation_id INTEGER PRIMARY KEY, content TEXT, upto_id INTEGER, updated_at INTEGER)")
        }
        if (oldVersion < 6) {
            db.execSQL("CREATE TABLE IF NOT EXISTS task_records(id INTEGER PRIMARY KEY AUTOINCREMENT, task_id INTEGER, request TEXT, tool_log TEXT, reply TEXT, created_at INTEGER)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_rec_task ON task_records(task_id)")
        }
        if (oldVersion < 5) {
            listOf("trigger_at INTEGER DEFAULT 0", "repeat_rule TEXT DEFAULT ''", "last_run INTEGER DEFAULT 0", "allow_write INTEGER DEFAULT 0").forEach { col ->
                runCatching { db.execSQL("ALTER TABLE tasks ADD COLUMN $col") }
            }
        }
        if (oldVersion < 8) {
            addColumnIfMissing(db, "tasks", "priority", "INTEGER DEFAULT 1")
        }
        if (oldVersion < 10) {
            addColumnIfMissing(db, "tasks", "retry_count", "INTEGER DEFAULT 0")
            addColumnIfMissing(db, "tasks", "max_retry", "INTEGER DEFAULT 2")
        }
        if (oldVersion < 11) {
            db.execSQL("CREATE TABLE IF NOT EXISTS side_effects(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT UNIQUE, tool TEXT, args TEXT, status TEXT, attempts INTEGER DEFAULT 0, result TEXT, created_at INTEGER, updated_at INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS monitors(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, url TEXT, path TEXT, op TEXT, value TEXT, interval_min INTEGER DEFAULT 60, state TEXT DEFAULT 'active', last_check INTEGER DEFAULT 0, last_value TEXT, last_hash TEXT, hits INTEGER DEFAULT 0, last_hit INTEGER DEFAULT 0, created_at INTEGER, updated_at INTEGER)")
        }
        if (oldVersion < 9) {
            db.execSQL("CREATE TABLE IF NOT EXISTS runs(id INTEGER PRIMARY KEY AUTOINCREMENT, conv_id INTEGER, task_id INTEGER, kind TEXT, user_text TEXT, image_url TEXT, status TEXT, step INTEGER DEFAULT 0, budget INTEGER DEFAULT 6, attempt INTEGER DEFAULT 0, error TEXT, created_at INTEGER, updated_at INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS run_steps(id INTEGER PRIMARY KEY AUTOINCREMENT, run_id INTEGER, idx INTEGER, role TEXT, content TEXT, created_at INTEGER)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_step_run ON run_steps(run_id)")
        }
    }

    /** 打开时自检：任何历史版本路径漏加的列，这里补齐，避免运行期 no such column */
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        addColumnIfMissing(db, "tasks", "priority", "INTEGER DEFAULT 1")
        addColumnIfMissing(db, "tasks", "trigger_at", "INTEGER DEFAULT 0")
        addColumnIfMissing(db, "tasks", "repeat_rule", "TEXT DEFAULT ''")
        addColumnIfMissing(db, "tasks", "last_run", "INTEGER DEFAULT 0")
        addColumnIfMissing(db, "tasks", "allow_write", "INTEGER DEFAULT 0")
        addColumnIfMissing(db, "tasks", "retry_count", "INTEGER DEFAULT 0")
        addColumnIfMissing(db, "tasks", "max_retry", "INTEGER DEFAULT 2")
        runCatching {
            db.execSQL("CREATE TABLE IF NOT EXISTS runs(id INTEGER PRIMARY KEY AUTOINCREMENT, conv_id INTEGER, task_id INTEGER, kind TEXT, user_text TEXT, image_url TEXT, status TEXT, step INTEGER DEFAULT 0, budget INTEGER DEFAULT 6, attempt INTEGER DEFAULT 0, error TEXT, created_at INTEGER, updated_at INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS run_steps(id INTEGER PRIMARY KEY AUTOINCREMENT, run_id INTEGER, idx INTEGER, role TEXT, content TEXT, created_at INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS side_effects(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT UNIQUE, tool TEXT, args TEXT, status TEXT, attempts INTEGER DEFAULT 0, result TEXT, created_at INTEGER, updated_at INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS monitors(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, url TEXT, path TEXT, op TEXT, value TEXT, interval_min INTEGER DEFAULT 60, state TEXT DEFAULT 'active', last_check INTEGER DEFAULT 0, last_value TEXT, last_hash TEXT, hits INTEGER DEFAULT 0, last_hit INTEGER DEFAULT 0, created_at INTEGER, updated_at INTEGER)")
        }
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, def: String) {
        val exists = runCatching {
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                var found = false
                while (c.moveToNext()) if (nameIdx >= 0 && c.getString(nameIdx) == column) { found = true; break }
                found
            }
        }.getOrDefault(true)
        if (!exists) runCatching { db.execSQL("ALTER TABLE $table ADD COLUMN $column $def") }
    }

    fun createConversation(title: String): Long {
        val cv = ContentValues().apply { put("title", title); put("created_at", System.currentTimeMillis()) }
        return writableDatabase.insert("conversations", null, cv)
    }

    fun addMessage(convId: Long, role: String, content: String, imagePath: String? = null) {
        val cv = ContentValues().apply {
            put("conversation_id", convId); put("role", role); put("content", content)
            put("image_path", imagePath); put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insert("messages", null, cv)
    }

    fun messages(convId: Long): List<Msg> {
        val out = mutableListOf<Msg>()
        readableDatabase.query("messages", null, "conversation_id=?", arrayOf(convId.toString()), null, null, "id ASC").use { c ->
            while (c.moveToNext()) out.add(Msg(c.getLong(0), c.getString(2), c.getString(3), c.getString(4), c.getLong(5)))
        }
        return out
    }

    fun conversations(): List<Pair<Long, String>> {
        val out = mutableListOf<Pair<Long, String>>()
        readableDatabase.rawQuery("SELECT id,title FROM conversations ORDER BY id DESC LIMIT 50", null).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0) to c.getString(1))
        }
        return out
    }

    fun addMemory(kind: String, text: String, keywords: String, confidence: Double, source: String): Long {
        readableDatabase.rawQuery("SELECT id FROM memories WHERE text=?", arrayOf(text)).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        val cv = ContentValues().apply {
            put("kind", kind); put("text", text); put("keywords", keywords)
            put("confidence", confidence); put("source", source); put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("memories", null, cv)
    }

    private fun normText(t: String): String =
        t.replace(Regex("[^\u4e00-\u9fa5A-Za-z0-9]"), "").lowercase()

    /** 写入记忆前先做近似去重：已有高度相似的就更新，不再堆重复条目 */
    fun upsertMemory(kind: String, text: String, keywords: String, confidence: Double, source: String): String {
        val n = normText(text)
        if (n.length < 3) return "skip"
        val existing = memories(200).firstOrNull { m ->
            val mn = normText(m.text)
            mn == n || (mn.length > 6 && n.length > 6 && (mn.contains(n) || n.contains(mn)))
        }
        if (existing != null) {
            val cv = ContentValues().apply {
                put("text", text); put("kind", kind)
                put("confidence", maxOf(confidence, existing.confidence))
                put("updated_at", System.currentTimeMillis())
            }
            writableDatabase.update("memories", cv, "id=?", arrayOf(existing.id.toString()))
            return "update"
        }
        addMemory(kind, text, keywords, confidence, source)
        return "add"
    }

    fun memories(limit: Int = 200): List<MemoryItem> = queryMemories("SELECT id,kind,text,keywords,confidence,source,updated_at FROM memories ORDER BY updated_at DESC LIMIT $limit", null)

    fun topMemories(limit: Int): List<MemoryItem> = memories(limit)

    fun searchMemories(q: String, limit: Int = 5): List<MemoryItem> {
        if (q.isBlank()) return topMemories(limit)
        return queryMemories("SELECT id,kind,text,keywords,confidence,source,updated_at FROM memories WHERE text LIKE ? OR keywords LIKE ? ORDER BY updated_at DESC LIMIT $limit", arrayOf("%$q%", "%$q%"))
    }

    private fun queryMemories(sql: String, args: Array<String>?): List<MemoryItem> {
        val out = mutableListOf<MemoryItem>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) out.add(MemoryItem(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getDouble(4), c.getString(5), c.getLong(6)))
        }
        return out
    }

    fun deleteMemory(id: Long) { writableDatabase.delete("memories", "id=?", arrayOf(id.toString())) }

    fun updateMemory(id: Long, text: String) {
        val cv = ContentValues().apply { put("text", text); put("updated_at", System.currentTimeMillis()) }
        writableDatabase.update("memories", cv, "id=?", arrayOf(id.toString()))
    }

    fun addSkill(name: String, description: String, body: String, toolsJson: String, enabled: Boolean = true) {
        val cv = ContentValues().apply {
            put("name", name); put("description", description); put("body", body)
            put("tools_json", toolsJson); put("enabled", if (enabled) 1 else 0)
            put("version", 1); put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insert("skills", null, cv)
    }

    fun skills(onlyEnabled: Boolean = false): List<SkillItem> {
        val out = mutableListOf<SkillItem>()
        val sel = if (onlyEnabled) " WHERE enabled=1" else ""
        readableDatabase.rawQuery("SELECT id,name,description,body,tools_json,enabled,version FROM skills$sel ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) out.add(SkillItem(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getInt(5) == 1, c.getInt(6)))
        }
        return out
    }

    fun setSkillEnabled(id: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        writableDatabase.update("skills", cv, "id=?", arrayOf(id.toString()))
    }

    fun deleteSkill(id: Long) { writableDatabase.delete("skills", "id=?", arrayOf(id.toString())) }

    fun updateSkillBody(id: Long, body: String) {
        readableDatabase.rawQuery("SELECT version FROM skills WHERE id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) {
                val cv = ContentValues().apply { put("body", body); put("version", c.getInt(0) + 1) }
                writableDatabase.update("skills", cv, "id=?", arrayOf(id.toString()))
            }
        }
    }

    fun savePromptVersion(scope: String, content: String): Int {
        var v = 1
        readableDatabase.rawQuery("SELECT MAX(version) FROM prompt_versions WHERE scope=?", arrayOf(scope)).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) v = c.getInt(0) + 1
        }
        val cv = ContentValues().apply { put("scope", scope); put("content", content); put("version", v); put("created_at", System.currentTimeMillis()) }
        writableDatabase.insert("prompt_versions", null, cv)
        return v
    }

    fun currentPrompt(scope: String): String? {
        readableDatabase.rawQuery("SELECT content FROM prompt_versions WHERE scope=? ORDER BY version DESC LIMIT 1", arrayOf(scope)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun logEvolution(target: String, payload: String, status: String): Long {
        val cv = ContentValues().apply { put("target", target); put("payload", payload); put("status", status); put("created_at", System.currentTimeMillis()) }
        return writableDatabase.insert("evolution_log", null, cv)
    }

    fun evolutions(): List<EvoItem> {
        val out = mutableListOf<EvoItem>()
        readableDatabase.rawQuery("SELECT id,target,payload,status,created_at FROM evolution_log ORDER BY id DESC LIMIT 100", null).use { c ->
            while (c.moveToNext()) out.add(EvoItem(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4)))
        }
        return out
    }

    fun setEvoStatus(id: Long, status: String) {
        val cv = ContentValues().apply { put("status", status); put("applied_at", System.currentTimeMillis()) }
        writableDatabase.update("evolution_log", cv, "id=?", arrayOf(id.toString()))
    }

    fun saveProfile(content: String) {
        writableDatabase.delete("profile", null, null)
        val cv = ContentValues().apply { put("content", content); put("updated_at", System.currentTimeMillis()) }
        writableDatabase.insert("profile", null, cv)
    }

    fun currentProfile(): String? {
        readableDatabase.rawQuery("SELECT content FROM profile ORDER BY id DESC LIMIT 1", null).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun addAlarm(label: String, hour: Int, minute: Int): Long {
        val cv = ContentValues().apply {
            put("label", label); put("hour", hour); put("minute", minute)
            put("enabled", 1); put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("alarms", null, cv)
    }

    fun alarms(): List<AlarmItem> {
        val out = mutableListOf<AlarmItem>()
        readableDatabase.rawQuery("SELECT id,label,hour,minute,enabled FROM alarms ORDER BY hour, minute", null).use { c ->
            while (c.moveToNext()) out.add(AlarmItem(c.getLong(0), c.getString(1), c.getInt(2), c.getInt(3), c.getInt(4) == 1))
        }
        return out
    }

    fun deleteAlarm(id: Long) { writableDatabase.delete("alarms", "id=?", arrayOf(id.toString())) }

    fun setAlarmEnabled(id: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        writableDatabase.update("alarms", cv, "id=?", arrayOf(id.toString()))
    }

    fun nextAlarmWithin(millis: Long): AlarmItem? {
        val now = java.util.Calendar.getInstance()
        val limit = now.timeInMillis + millis
        return alarms().filter { it.enabled }.firstOrNull {
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, it.hour); set(java.util.Calendar.MINUTE, it.minute); set(java.util.Calendar.SECOND, 0)
                if (timeInMillis <= now.timeInMillis) add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
            cal.timeInMillis <= limit
        }
    }

    fun addNotification(pkg: String, title: String, body: String) {
        val cv = ContentValues().apply { put("pkg", pkg); put("title", title); put("body", body); put("created_at", System.currentTimeMillis()) }
        writableDatabase.insert("notifications", null, cv)
    }

    data class TaskRow(
        val id: Long, val kind: String, val title: String, val detail: String,
        val deps: String, val status: String, val createdAt: Long, val updatedAt: Long,
        val triggerAt: Long = 0L, val repeatRule: String = "", val lastRun: Long = 0L,
        val allowWrite: Boolean = false, val priority: Int = 1,
        val retryCount: Int = 0, val maxRetry: Int = 2
    )

    fun tasks(): List<TaskRow> {
        val out = mutableListOf<TaskRow>()
        readableDatabase.rawQuery(
            "SELECT id,kind,title,detail,deps,status,created_at,updated_at,trigger_at,repeat_rule,last_run,allow_write,priority,retry_count,max_retry FROM tasks WHERE status!='done' ORDER BY id",
            null
        ).use { c ->
            while (c.moveToNext()) out.add(
                TaskRow(c.getLong(0), c.getString(1), c.getString(2), c.getString(3).orEmpty(),
                    c.getString(4).orEmpty(), c.getString(5), c.getLong(6), c.getLong(7),
                    c.getLong(8), c.getString(9).orEmpty(), c.getLong(10), c.getInt(11) == 1, c.getInt(12), c.getInt(13), c.getInt(14))
            )
        }
        return out
    }

    fun addTask(
        kind: String, title: String, detail: String, deps: String,
        createdAt: Long = System.currentTimeMillis(), triggerAt: Long = 0L, repeatRule: String = "",
        priority: Int = 1
    ): Long {
        val cv = ContentValues().apply {
            put("kind", kind); put("title", title); put("detail", detail); put("deps", deps)
            put("status", "pending"); put("created_at", createdAt); put("updated_at", createdAt)
            put("trigger_at", triggerAt); put("repeat_rule", repeatRule); put("priority", priority.coerceIn(0, 2))
        }
        return writableDatabase.insert("tasks", null, cv)
    }

    // ---------- 持久化 workflow（runs / run_steps） ----------

    fun startRun(
        convId: Long, taskId: Long, kind: String, userText: String,
        imageUrl: String?, budget: Int
    ): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("conv_id", convId); put("task_id", taskId); put("kind", kind)
            put("user_text", userText); put("image_url", imageUrl)
            put("status", com.pagent.app.core.agent.Workflow.RUNNING)
            put("step", 0); put("budget", budget); put("attempt", 0)
            put("created_at", now); put("updated_at", now)
        }
        val id = writableDatabase.insert("runs", null, cv)
        appendStep(id, -1, "user", userText)
        return id
    }

    fun appendStep(runId: Long, idx: Int, role: String, content: String) {
        if (runId <= 0) return
        val cv = ContentValues().apply {
            put("run_id", runId); put("idx", idx); put("role", role)
            put("content", content); put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insert("run_steps", null, cv)
        touchRun(runId, maxOf(idx, 0))
    }

    fun touchRun(runId: Long, step: Int) {
        if (runId <= 0) return
        val cv = ContentValues().apply {
            put("step", step); put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("runs", cv, "id=?", arrayOf(runId.toString()))
    }

    fun finishRun(runId: Long, status: String, error: String = "") {
        if (runId <= 0) return
        val cv = ContentValues().apply {
            put("status", status); put("error", error); put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("runs", cv, "id=?", arrayOf(runId.toString()))
    }

    fun bumpAttempt(runId: Long) {
        if (runId <= 0) return
        writableDatabase.execSQL("UPDATE runs SET attempt = attempt + 1, updated_at = ? WHERE id = ?",
            arrayOf(System.currentTimeMillis(), runId))
    }

    fun runsByStatus(status: String): List<com.pagent.app.core.agent.Workflow.RunData> = runCatching {
        readableDatabase.rawQuery(
            "SELECT id,conv_id,task_id,kind,user_text,image_url,status,step,budget,attempt,updated_at FROM runs WHERE status=? ORDER BY id",
            arrayOf(status)
        ).use { c ->
            val out = mutableListOf<com.pagent.app.core.agent.Workflow.RunData>()
            while (c.moveToNext()) out.add(
                com.pagent.app.core.agent.Workflow.RunData(
                    id = c.getLong(0), convId = c.getLong(1), taskId = c.getLong(2),
                    kind = c.getString(3).orEmpty(), userText = c.getString(4).orEmpty(),
                    imageUrl = c.getString(5), status = c.getString(6).orEmpty(),
                    step = c.getInt(7), budget = c.getInt(8), attempt = c.getInt(9),
                    updatedAt = c.getLong(10)
                )
            )
            out
        }
    }.getOrDefault(emptyList())

    fun runById(runId: Long): com.pagent.app.core.agent.Workflow.RunData? = runCatching {
        readableDatabase.rawQuery(
            "SELECT id,conv_id,task_id,kind,user_text,image_url,status,step,budget,attempt,updated_at FROM runs WHERE id=?",
            arrayOf(runId.toString())
        ).use { c ->
            if (!c.moveToNext()) return@use null
            com.pagent.app.core.agent.Workflow.RunData(
                id = c.getLong(0), convId = c.getLong(1), taskId = c.getLong(2),
                kind = c.getString(3).orEmpty(), userText = c.getString(4).orEmpty(),
                imageUrl = c.getString(5), status = c.getString(6).orEmpty(),
                step = c.getInt(7), budget = c.getInt(8), attempt = c.getInt(9),
                updatedAt = c.getLong(10)
            )
        }
    }.getOrNull()

    fun steps(runId: Long): List<com.pagent.app.core.agent.Workflow.StepData> = runCatching {
        readableDatabase.rawQuery(
            "SELECT idx,role,content FROM run_steps WHERE run_id=? ORDER BY idx ASC, id ASC",
            arrayOf(runId.toString())
        ).use { c ->
            val out = mutableListOf<com.pagent.app.core.agent.Workflow.StepData>()
            while (c.moveToNext()) out.add(
                com.pagent.app.core.agent.Workflow.StepData(c.getInt(0), c.getString(1).orEmpty(), c.getString(2).orEmpty())
            )
            out
        }
    }.getOrDefault(emptyList())

    fun cleanupRuns(keepDays: Int = 7) {
        runCatching {
            val cut = System.currentTimeMillis() - keepDays * 24L * 3600 * 1000
            writableDatabase.delete("runs", "status<>? AND updated_at < ?",
                arrayOf(com.pagent.app.core.agent.Workflow.RUNNING, cut.toString()))
            writableDatabase.execSQL(
                "DELETE FROM run_steps WHERE run_id NOT IN (SELECT id FROM runs)"
            )
        }
    }

    fun taskById(id: Long): TaskRow? = tasks().firstOrNull { it.id == id }

    /** 到点该执行的任务（自己没跑过，或上次执行早于本次触发时间） */
    fun dueTasks(now: Long): List<TaskRow> = tasks().filter { it.triggerAt in 1..now && it.lastRun < it.triggerAt }

    fun updateTask(
        id: Long, title: String? = null, detail: String? = null, kind: String? = null,
        deps: String? = null, status: String? = null, triggerAt: Long? = null,
        repeatRule: String? = null, lastRun: Long? = null, allowWrite: Boolean? = null,
        priority: Int? = null, retryCount: Int? = null, maxRetry: Int? = null
    ) {
        val cv = ContentValues().apply {
            title?.let { put("title", it) }; detail?.let { put("detail", it) }
            kind?.let { put("kind", it) }; deps?.let { put("deps", it) }; status?.let { put("status", it) }
            triggerAt?.let { put("trigger_at", it) }; repeatRule?.let { put("repeat_rule", it) }
            lastRun?.let { put("last_run", it) }; allowWrite?.let { put("allow_write", if (it) 1 else 0) }
            priority?.let { put("priority", it.coerceIn(0, 2)) }
            retryCount?.let { put("retry_count", it) }
            maxRetry?.let { put("max_retry", it) }
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("tasks", cv, "id=?", arrayOf(id.toString()))
    }

    fun deleteTask(id: Long) { writableDatabase.delete("tasks", "id=?", arrayOf(id.toString())) }

    fun saveSummary(conversationId: Long, content: String, uptoId: Long) {
        val cv = ContentValues().apply {
            put("conversation_id", conversationId); put("content", content)
            put("upto_id", uptoId); put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("summaries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun summary(conversationId: Long): Pair<String, Long>? {
        readableDatabase.rawQuery(
            "SELECT content,upto_id FROM summaries WHERE conversation_id=?",
            arrayOf(conversationId.toString())
        ).use { c ->
            if (c.moveToNext()) return (c.getString(0).orEmpty() to c.getLong(1))
        }
        return null
    }

    data class TaskRecord(
        val id: Long, val taskId: Long, val request: String, val toolLog: String,
        val reply: String, val createdAt: Long
    )

    fun addTaskRecord(taskId: Long, request: String, toolLog: String, reply: String) {
        val cv = ContentValues().apply {
            put("task_id", taskId); put("request", request); put("tool_log", toolLog)
            put("reply", reply); put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insert("task_records", null, cv)
    }

    fun taskRecords(taskId: Long, limit: Int = 20): List<TaskRecord> {
        val out = mutableListOf<TaskRecord>()
        readableDatabase.rawQuery(
            "SELECT id,task_id,request,tool_log,reply,created_at FROM task_records WHERE task_id=? ORDER BY id DESC LIMIT $limit",
            arrayOf(taskId.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(TaskRecord(c.getLong(0), c.getLong(1), c.getString(2).orEmpty(),
                c.getString(3).orEmpty(), c.getString(4).orEmpty(), c.getLong(5)))
        }
        return out
    }

    /** 从历史记录里按关键词检索（request / 工具调用 / 回复 三处任一命中） */
    fun grepTaskRecords(query: String, limit: Int = 8): List<TaskRecord> {
        if (query.isBlank()) return emptyList()
        val out = mutableListOf<TaskRecord>()
        val like = "%" + query.replace("%", "") + "%"
        readableDatabase.rawQuery(
            "SELECT id,task_id,request,tool_log,reply,created_at FROM task_records " +
                "WHERE request LIKE ? OR tool_log LIKE ? OR reply LIKE ? ORDER BY created_at DESC LIMIT $limit",
            arrayOf(like, like, like)
        ).use { c ->
            while (c.moveToNext()) out.add(TaskRecord(c.getLong(0), c.getLong(1), c.getString(2).orEmpty(),
                c.getString(3).orEmpty(), c.getString(4).orEmpty(), c.getLong(5)))
        }
        return out
    }

    fun grepMessages(query: String, limit: Int = 8): List<Pair<String, String>> {
        if (query.isBlank()) return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        val like = "%" + query.replace("%", "") + "%"
        readableDatabase.rawQuery(
            "SELECT role,content FROM messages WHERE content LIKE ? ORDER BY id DESC LIMIT $limit",
            arrayOf(like)
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) to c.getString(1))
        }
        return out
    }

    /** 按保留期清理对话消息与任务记录 */
    fun purgeOlderThan(cutoff: Long) {
        writableDatabase.delete("messages", "created_at < ?", arrayOf(cutoff.toString()))
        writableDatabase.delete("task_records", "created_at < ?", arrayOf(cutoff.toString()))
        writableDatabase.delete("summaries", "updated_at < ?", arrayOf(cutoff.toString()))
    }

    // ---------- 副作用幂等（side_effects） ----------

    data class SideEffectRow(
        val key: String, val tool: String, val status: String,
        val attempts: Int, val result: String
    )

    fun sideEffect(key: String): SideEffectRow? = runCatching {
        readableDatabase.rawQuery(
            "SELECT key,tool,status,attempts,result FROM side_effects WHERE key=?",
            arrayOf(key)
        ).use { c ->
            if (!c.moveToNext()) null
            else SideEffectRow(c.getString(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getInt(3), c.getString(4).orEmpty())
        }
    }.getOrNull()

    /** 占位并累加尝试次数；用 INSERT OR IGNORE + UPDATE 保证并发安全 */
    fun sideEffectBegin(key: String, tool: String, args: String) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO side_effects(key,tool,args,status,attempts,result,created_at,updated_at) VALUES(?,?,?,'started',0,'',?,?)",
            arrayOf(key, tool, args, now, now)
        )
        writableDatabase.execSQL(
            "UPDATE side_effects SET attempts=attempts+1, status='started', updated_at=? WHERE key=?",
            arrayOf(now, key)
        )
    }

    fun sideEffectDone(key: String, result: String) {
        writableDatabase.execSQL(
            "UPDATE side_effects SET status='done', result=?, updated_at=? WHERE key=?",
            arrayOf(result.take(2000), System.currentTimeMillis(), key)
        )
    }

    fun sideEffectFailed(key: String, result: String) {
        writableDatabase.execSQL(
            "UPDATE side_effects SET status='failed', result=?, updated_at=? WHERE key=?",
            arrayOf(result.take(2000), System.currentTimeMillis(), key)
        )
    }

    /** 清理陈旧的幂等记录（超过 3 天） */
    fun purgeSideEffects(keepDays: Int = 3) {
        runCatching {
            writableDatabase.delete(
                "side_effects", "updated_at < ?",
                arrayOf((System.currentTimeMillis() - keepDays * 24L * 3600 * 1000).toString())
            )
        }
    }

    // ---------- 条件监控（monitors） ----------

    fun addMonitor(
        title: String, url: String, path: String, op: String, value: String,
        intervalMin: Int, lastHash: String = "", lastValue: String = ""
    ): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("title", title); put("url", url); put("path", path); put("op", op); put("value", value)
            put("interval_min", intervalMin); put("state", "active")
            put("last_check", 0L); put("last_value", lastValue); put("last_hash", lastHash)
            put("hits", 0); put("created_at", now); put("updated_at", now)
        }
        return writableDatabase.insert("monitors", null, cv)
    }

    fun monitors(): List<com.pagent.app.core.monitor.MonitorRow> {
        val out = mutableListOf<com.pagent.app.core.monitor.MonitorRow>()
        runCatching {
            readableDatabase.rawQuery(
                "SELECT id,title,url,path,op,value,interval_min,state,last_check,last_value,last_hash,hits,last_hit FROM monitors ORDER BY id",
                null
            ).use { c ->
                while (c.moveToNext()) out.add(
                    com.pagent.app.core.monitor.MonitorRow(
                        id = c.getLong(0), title = c.getString(1).orEmpty(), url = c.getString(2).orEmpty(),
                        path = c.getString(3).orEmpty(), op = c.getString(4).orEmpty(), value = c.getString(5).orEmpty(),
                        intervalMin = c.getInt(6), state = c.getString(7).orEmpty(), lastCheck = c.getLong(8),
                        lastValue = c.getString(9).orEmpty(), lastHash = c.getString(10).orEmpty(), hits = c.getInt(11),
                        lastHit = c.getLong(12)
                    )
                )
            }
        }
        return out
    }

    fun monitorById(id: Long): com.pagent.app.core.monitor.MonitorRow? = monitors().firstOrNull { it.id == id }

    fun updateMonitor(
        id: Long, state: String? = null, lastCheck: Long? = null,
        lastValue: String? = null, lastHash: String? = null, hits: Int? = null,
        intervalMin: Int? = null, lastHit: Long? = null
    ) {
        val cv = ContentValues().apply {
            state?.let { put("state", it) }
            lastCheck?.let { put("last_check", it) }
            lastValue?.let { put("last_value", it.take(500)) }
            lastHash?.let { put("last_hash", it) }
            hits?.let { put("hits", it) }
            intervalMin?.let { put("interval_min", it.coerceAtLeast(15)) }
            lastHit?.let { put("last_hit", it) }
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("monitors", cv, "id=?", arrayOf(id.toString()))
    }

    fun deleteMonitor(id: Long) {
        writableDatabase.delete("monitors", "id=?", arrayOf(id.toString()))
    }

    fun notificationsSince(since: Long, limit: Int = 10): List<Triple<String, String, String>> {
        val out = mutableListOf<Triple<String, String, String>>()
        readableDatabase.rawQuery("SELECT pkg,title,body FROM notifications WHERE created_at>? ORDER BY id DESC LIMIT $limit", arrayOf(since.toString())).use { c ->
            while (c.moveToNext()) out.add(Triple(c.getString(0), c.getString(1), c.getString(2)))
        }
        return out
    }

    fun notifications(limit: Int, pkgLike: String? = null): List<Triple<String, String, String>> {
        val out = mutableListOf<Triple<String, String, String>>()
        val sel = if (pkgLike != null) "WHERE pkg LIKE '%$pkgLike%'" else ""
        readableDatabase.rawQuery("SELECT pkg,title,body FROM notifications $sel ORDER BY id DESC LIMIT $limit", null).use { c ->
            while (c.moveToNext()) out.add(Triple(c.getString(0), c.getString(1), c.getString(2)))
        }
        return out
    }
}
