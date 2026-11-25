package com.pagent.app

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.pagent.app.core.storage.Db
import com.pagent.app.core.storage.MemoryItem

class MemoryActivity : AppCompatActivity() {

    private lateinit var db: Db
    private lateinit var list: ListView
    private var items: List<MemoryItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val profileView = TextView(this).apply {
            textSize = 13f
            setPadding(32, 24, 32, 12)
            text = db.currentProfile()?.let { "【画像】\n$it" } ?: "【画像】尚未生成，可在初始化向导中生成。"
        }
        root.addView(profileView)
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(Button(this).apply {
            text = "用当前模型重新生成画像"
            setOnClickListener {
                val cfg = com.pagent.app.core.SettingsStore(this@MemoryActivity).load()
                if (cfg == null) {
                    Toast.makeText(this@MemoryActivity, "请先在设置中配置模型", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                Toast.makeText(this@MemoryActivity, "生成中…", Toast.LENGTH_SHORT).show()
                Thread {
                    val r = com.pagent.app.core.profile.ProfileBuilder(this@MemoryActivity, db, com.pagent.app.core.SettingsStore(this@MemoryActivity)).build()
                    runOnUiThread {
                        profileView.text = "【画像】\n" + r.profile
                        reload()
                        Toast.makeText(this@MemoryActivity, "已生成 ${r.memories.size} 条记忆点", Toast.LENGTH_SHORT).show()
                    }
                }.start()
            }
        })
        root.addView(Button(this).apply {
            text = "删除低置信记忆（清理）"
            setOnClickListener {
                db.memories().filter { it.confidence < 0.5 }.forEach { db.deleteMemory(it.id) }
                reload()
                Toast.makeText(this@MemoryActivity, "已清理", Toast.LENGTH_SHORT).show()
            }
        })
        setContentView(root)
        title = "记忆"

        list.setOnItemClickListener { _, _, pos, _ ->
            val item = items[pos]
            val edit = EditText(this).apply { setText(item.text); setSelection(text.length) }
            AlertDialog.Builder(this)
                .setTitle("编辑记忆（${item.kind}）")
                .setMessage("置信度 ${"%.2f".format(item.confidence)}｜来源 ${item.source}")
                .setView(edit)
                .setPositiveButton("保存") { _, _ ->
                    db.updateMemory(item.id, edit.text.toString().trim())
                    reload()
                }
                .setNegativeButton("取消", null)
                .setNeutralButton("删除") { _, _ -> db.deleteMemory(item.id); reload() }
                .show()
        }
        reload()
    }

    private fun reload() {
        items = db.memories()
        val labels = items.map { "[${it.kind}] ${it.text}" }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
    }
}
