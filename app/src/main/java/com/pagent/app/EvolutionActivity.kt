package com.pagent.app

import android.os.Bundle
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.pagent.app.core.agent.EvolutionEngine
import com.pagent.app.core.llm.LlmClient
import com.pagent.app.core.storage.Db
import com.pagent.app.core.storage.EvoItem
import org.json.JSONObject

class EvolutionActivity : AppCompatActivity() {

    private lateinit var db: Db
    private lateinit var list: ListView
    private var items: List<EvoItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        title = "自我演化"

        list.setOnItemClickListener { _, _, pos, _ ->
            val e = items[pos]
            val pretty = try { JSONObject(e.payload).toString(2) } catch (ex: Exception) { e.payload }
            val builder = AlertDialog.Builder(this)
                .setTitle("${e.target}｜${e.status}")
                .setMessage(pretty)
                .setNegativeButton("关闭", null)
            if (e.status == "proposed") {
                builder.setPositiveButton("应用") { _, _ ->
                    val msg = EvolutionEngine(LlmClient(), db).apply(e.id, e.payload)
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    reload()
                }
                builder.setNeutralButton("拒绝") { _, _ -> db.setEvoStatus(e.id, "rejected"); reload() }
            }
            builder.show()
        }
        reload()
    }

    private fun reload() {
        items = db.evolutions()
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
            items.map { "[${it.status}] ${it.target}｜${it.payload.take(60)}" })
    }
}
