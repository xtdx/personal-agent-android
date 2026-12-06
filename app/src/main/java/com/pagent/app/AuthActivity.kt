package com.pagent.app

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.pagent.app.core.AuthStore
import com.pagent.app.core.SettingsStore

class AuthActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val auth = AuthStore(this)
        val settings = SettingsStore(this)
        val registered = auth.isRegistered()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 120, 64, 64)
        }
        root.addView(TextView(this).apply {
            text = "Personal Agent"
            textSize = 26f
            setPadding(0, 0, 0, 8)
        })
        root.addView(TextView(this).apply {
            text = if (registered)
                "当前账号：${auth.userName()}，点下面直接进入"
            else
                "填个名字就能用，不需要密码。数据只存在这台手机"
            textSize = 13f
            setPadding(0, 0, 0, 32)
        })

        fun field(hint: String, password: Boolean = false): EditText = EditText(this).apply {
            this.hint = hint
            textSize = 14f
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }.also { root.addView(it) }

        val nickname = if (!registered) field("昵称，例如 小林") else null
        val city = if (!registered) field("常驻城市，例如 杭州") else null
        val user = if (!registered) field("账号，例如 lin") else null

        root.addView(Button(this).apply {
            text = if (registered) "进入" else "开始使用"
            setOnClickListener {
                if (registered) {
                    auth.enter()
                    goNext()
                    return@setOnClickListener
                }
                val u = user?.text?.toString()?.trim().orEmpty()
                if (u.isEmpty()) {
                    Toast.makeText(this@AuthActivity, "先填个账号名", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (!auth.register(u)) {
                    Toast.makeText(this@AuthActivity, "账号不能为空", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val basics = listOfNotNull(
                    nickname?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { "昵称：$it" },
                    city?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { "常驻城市：$it" }
                ).joinToString("；")
                if (basics.isNotBlank()) settings.saveProfileBasics(basics)
                startActivity(Intent(this@AuthActivity, OnboardingActivity::class.java))
                finish()
            }
        })

        root.addView(TextView(this).apply {
            text = "账号信息仅保存在本机，不联网、不上传；卸载即清除。"
            textSize = 11f
            setPadding(0, 24, 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun goNext() {
        val onboarded = AuthStore(this).onboarded
        startActivity(Intent(this, if (onboarded) MainActivity::class.java else OnboardingActivity::class.java))
        finish()
    }
}
