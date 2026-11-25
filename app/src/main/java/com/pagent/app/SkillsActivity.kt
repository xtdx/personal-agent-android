package com.pagent.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.agent.SkillGenerator
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.storage.Db
import com.pagent.app.core.storage.SkillItem
import java.util.concurrent.Executors

class SkillsActivity : AppCompatActivity() {

    private lateinit var db: Db
    private lateinit var store: SettingsStore
    private lateinit var list: ListView
    private var items: List<SkillItem> = emptyList()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        store = SettingsStore(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(Button(this).apply {
            text = "＋ 用一句话生成技能"
            setOnClickListener { askGenerate() }
        })
        setContentView(root)
        title = "技能"

        list.setOnItemClickListener { _, _, pos, _ ->
            val s = items[pos]
            AlertDialog.Builder(this)
                .setTitle("${s.name}  v${s.version}")
                .setMessage("${s.description}\n\n${s.body}\n\n工具定义：${s.toolsJson}")
                .setPositiveButton(if (s.enabled) "停用" else "启用") { _, _ ->
                    db.setSkillEnabled(s.id, !s.enabled); reload()
                }
                .setNegativeButton("关闭", null)
                .setNeutralButton("删除") { _, _ -> db.deleteSkill(s.id); reload() }
                .show()
        }
        reload()
    }

    private fun reload() {
        items = db.skills()
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_2, android.R.id.text1, items.map { "${if (it.enabled) "✓" else "✗"} ${it.name}" })
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, items.map { "${if (it.enabled) "✓" else "✗"} ${it.name}｜${it.description}" })
    }

    private fun askGenerate() {
        val cfg = store.load() ?: run { toast("先配置模型"); return }
        val edit = EditText(this).apply { hint = "例如：帮我每天早上汇总未读邮件和短信" }
        AlertDialog.Builder(this)
            .setTitle("描述你想要的技能")
            .setView(edit)
            .setPositiveButton("生成") { _, _ ->
                val req = edit.text.toString().trim()
                if (req.isEmpty()) return@setPositiveButton
                toast("生成中…")
                io.execute {
                    val (ok, msg) = SkillGenerator(LlmClient(), db).generate(cfg, req)
                    main.post {
                        toast(if (ok) "已生成技能：$msg" else "失败：$msg")
                        reload()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
