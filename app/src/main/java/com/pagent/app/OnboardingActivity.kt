package com.pagent.app

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.pagent.app.core.AuthStore
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.profile.ProfileBuilder
import com.pagent.app.core.storage.Db
import java.util.concurrent.Executors

class OnboardingActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var result: TextView
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val ok = granted.values.count { it }
        status.text = "已授权 $ok 项。可以开始初始化了。"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "初始化需要读取短信、日程；邮件需先在设置中配置邮箱。所有数据在本机处理，只有生成画像时会发送脱敏摘要给模型。"
            textSize = 13f
            setPadding(0, 0, 0, 20)
        }
        result = TextView(this).apply {
            textSize = 14f
            setPadding(0, 24, 0, 24)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 96, 64, 64)
        }
        root.addView(TextView(this).apply {
            text = "初始化你的 Agent"
            textSize = 22f
            setPadding(0, 0, 0, 12)
        })
        root.addView(status)
        root.addView(Button(this).apply {
            text = "① 授权短信 / 日程 / 通知"
            setOnClickListener {
                perms.launch(arrayOf(
                    Manifest.permission.READ_SMS,
                    Manifest.permission.READ_CALENDAR,
                    Manifest.permission.WRITE_CALENDAR,
                    Manifest.permission.POST_NOTIFICATIONS
                ))
            }
        })
        root.addView(Button(this).apply {
            text = "② 读取数据并生成画像与记忆点"
            setOnClickListener { runInit() }
        })
        root.addView(result)
        root.addView(Button(this).apply {
            text = "进入对话"
            setOnClickListener {
                AuthStore(this@OnboardingActivity).onboarded = true
                startActivity(Intent(this@OnboardingActivity, MainActivity::class.java))
                finish()
            }
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun runInit() {
        status.text = "正在读取本地数据…"
        io.execute {
            val db = Db(this)
            val settings = SettingsStore(this)
            val r = ProfileBuilder(this, db, settings).build()
            main.post {
                status.text = if (r.source == "model") "已用模型生成画像。" else "未配置模型，已用本地规则生成基础画像（配置模型后可在记忆页重新生成）。"
                result.text = buildString {
                    append("【画像】\n").append(r.profile).append("\n\n")
                    append("【记忆点 ").append(r.memories.size).append(" 条】\n")
                    r.memories.forEach { append("- [").append(it.first).append("] ").append(it.second).append("\n") }
                }
                Toast.makeText(this, "初始化完成", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }
}
