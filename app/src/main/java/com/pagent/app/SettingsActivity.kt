package com.pagent.app

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.pagent.app.core.SettingsStore
import com.pagent.app.core.llm.ModelConfig
import com.pagent.app.core.llm.ProviderPresets

class SettingsActivity : AppCompatActivity() {

    private lateinit var store: SettingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore(this)
        val cfg = store.load()
        val mail = store.mailConfig()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 36, 48, 48)
        }

        fun label(t: String) {
            root.addView(TextView(this).apply {
                text = t
                textSize = 13f
                setPadding(0, 18, 0, 6)
            })
        }

        fun field(hint: String, value: String, password: Boolean = false): EditText {
            return EditText(this).apply {
                this.hint = hint
                setText(value)
                textSize = 14f
                if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }.also { root.addView(it) }
        }

        label("模型接口")
        label("① 选供应商")
        var preset = ProviderPresets.pickable(cfg?.providerId)
        val providerSpinner = Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_item,
                ProviderPresets.PICKER.map { it.label }
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(ProviderPresets.PICKER.indexOf(preset).coerceAtLeast(0))
        }
        root.addView(providerSpinner)
        val providerHint = TextView(this).apply {
            text = "选好供应商会自动填好接口地址，不用手敲"
            textSize = 12f
            setPadding(0, 4, 0, 0)
        }
        root.addView(providerHint)

        val baseUrl = field("接口地址（选供应商后自动填）", cfg?.baseUrl ?: preset.baseUrl)
        val apiKey = field("API Key（只保存在本机）", cfg?.apiKey ?: "", true)

        label("② 填 API Key 后点这里拉取模型")
        val fetchBtn = Button(this).apply { text = "拉取可用模型列表" }
        root.addView(fetchBtn)
        val fetchStatus = TextView(this).apply {
            text = "拉取后可直接在下拉框里选，不用记模型名"
            textSize = 12f
            setPadding(0, 4, 0, 8)
        }
        root.addView(fetchStatus)

        label("③ 选模型")
        val textModel = field("模型名（可直接输入，也可从下拉框选）", cfg?.textModel ?: preset.textModel)
        val modelNames = mutableListOf<String>()
        val modelSpinner = Spinner(this)
        root.addView(modelSpinner)
        val modelAdapter = android.widget.ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            modelNames
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        modelSpinner.adapter = modelAdapter
        modelSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                modelNames.getOrNull(position)?.let { textModel.setText(it) }
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        val visionModel = field("多模态模型（可留空，留空表示不支持图片）", cfg?.visionModel ?: "")

        // 切换供应商：自动补地址；自定义则放开手填
        var firstCallback = true
        providerSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val next = ProviderPresets.PICKER[position]
                // 页面打开时的首次回调不覆盖用户已保存的地址与模型名
                if (firstCallback) {
                    firstCallback = false
                    preset = next
                    baseUrl.isEnabled = next.id == "custom"
                    return
                }
                val wasAuto = preset.id != "custom" && baseUrl.text.toString().trim() == preset.baseUrl
                preset = next
                if (next.id != "custom") {
                    baseUrl.setText(next.baseUrl)
                    baseUrl.isEnabled = false
                    if (textModel.text.toString().trim().isEmpty() || wasAuto) textModel.setText(next.textModel)
                    providerHint.text = "已自动填写接口地址，只需补 API Key"
                } else {
                    if (wasAuto) baseUrl.setText("")
                    baseUrl.isEnabled = true
                    providerHint.text = "自定义接口：地址、Key、模型名都自己填"
                }
                modelNames.clear()
                modelAdapter.notifyDataSetChanged()
                fetchStatus.text = "拉取后可直接在下拉框里选，不用记模型名"
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        if (preset.id == "custom") baseUrl.isEnabled = true

        fetchBtn.setOnClickListener {
            val url = baseUrl.text.toString().trim()
            val key = apiKey.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "先把接口地址填上", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            fetchBtn.isEnabled = false
            fetchStatus.text = "正在拉取…"
            Thread {
                val list = com.pagent.app.core.llm.ModelCatalog.fetch(url, key)
                runOnUiThread {
                    fetchBtn.isEnabled = true
                    modelNames.clear()
                    modelNames.addAll(list)
                    modelAdapter.notifyDataSetChanged()
                    if (list.isEmpty()) {
                        fetchStatus.text = "没拉到模型（Key 不对或该供应商不支持 /models），直接在模型名里手填即可"
                    } else {
                        fetchStatus.text = "拉到 ${list.size} 个模型，点下面的下拉框选择"
                        val cur = textModel.text.toString().trim()
                        val idx = list.indexOf(cur)
                        if (idx > 0) modelSpinner.setSelection(idx)
                    }
                }
            }.start()
        }

        label("语音与行为")
        val ttsSwitch = Switch(this).apply { text = "自动朗读回复"; isChecked = store.ttsEnabled }
        root.addView(ttsSwitch)
        // 低频配置收进「高级设置」，不默认占屏
        val advancedBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = android.view.View.GONE
        }
        val strictSwitch = Switch(this).apply { text = "沙箱严格模式（禁用命令执行）"; isChecked = store.sandboxStrict }
        advancedBox.addView(strictSwitch)
        advancedBox.addView(TextView(this).apply {
            text = "对话历史保留期（到期自动清理对话消息与任务记录）"
            textSize = 13f
            setPadding(0, 24, 0, 8)
        })
        val retentionGroup = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.HORIZONTAL
        }
        listOf(1 to "1 个月", 3 to "3 个月", 6 to "6 个月").forEach { (months, label) ->
            retentionGroup.addView(android.widget.RadioButton(this).apply {
                id = months
                text = label
                isChecked = store.historyRetentionMonths == months
                setOnClickListener {
                    store.historyRetentionMonths = months
                    val cutoff = store.historyCutoff()
                    com.pagent.app.core.storage.Db(this@SettingsActivity).purgeOlderThan(cutoff)
                    Toast.makeText(this@SettingsActivity, "已保留最近 $months 个月，旧记录已清理", Toast.LENGTH_SHORT).show()
                }
            })
        }
        advancedBox.addView(retentionGroup)

        val confirmSwitch = Switch(this).apply {
            text = "改文件 / 发消息 / 申请权限前必须我确认"
            isChecked = store.confirmWrites
        }
        root.addView(confirmSwitch)
        val evoSwitch = Switch(this).apply { text = "允许自我演化（提出改动建议）"; isChecked = store.evolutionEnabled }
        advancedBox.addView(evoSwitch)
        root.addView(Switch(this).apply {
            text = "显示高级设置（沙箱 / 演化 / 历史保留期 / 检查间隔）"
            isChecked = false
            setOnCheckedChangeListener { _, on ->
                advancedBox.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE
            }
        })
        root.addView(advancedBox)

        label("邮箱（IMAP，只读）")
        val mailHost = field("IMAP 服务器，如 imap.qq.com", mail?.host ?: "")
        val mailPort = field("端口", (mail?.port ?: 993).toString())
        val mailUser = field("邮箱账号", mail?.user ?: "")
        val mailPass = field("授权码 / 密码", mail?.password ?: "", true)
        val smtpHost = field("SMTP 服务器（发信，可留空自动推断）", mail?.smtpHost ?: "")
        val smtpPort = field("SMTP 端口", (mail?.smtpPort ?: 465).toString())

        label("常驻与主动提醒")
        val alwaysOnSwitch = Switch(this).apply { text = "开启 Always-On（后台定时检查短信/邮件/日程/闹钟）"; isChecked = store.alwaysOn }
        root.addView(alwaysOnSwitch)
        val intervalField = EditText(this).apply {
            hint = "检查间隔（分钟）"
            setText(store.alwaysOnInterval.toString())
            textSize = 14f
        }
        advancedBox.addView(intervalField)
        root.addView(Button(this).apply {
            text = "立即启动 / 停止常驻服务"
            setOnClickListener {
                val intent = Intent(this@SettingsActivity, com.pagent.app.platform.ProactiveService::class.java)
                if (alwaysOnSwitch.isChecked) {
                    androidx.core.content.ContextCompat.startForegroundService(this@SettingsActivity, intent)
                } else {
                    stopService(intent)
                }
                Toast.makeText(this@SettingsActivity, "已更新常驻状态", Toast.LENGTH_SHORT).show()
            }
        })

        label("权限与授权")
        root.addView(Button(this).apply {
            text = "开启通知使用权限（读取微信等通知）"
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        })
        root.addView(Button(this).apply {
            text = "开启无障碍服务（发送微信消息）"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        root.addView(Button(this).apply {
            text = "授予短信发送与接收权限"
            setOnClickListener {
                requestPermissions(arrayOf(android.Manifest.permission.SEND_SMS, android.Manifest.permission.RECEIVE_SMS), 1002)
            }
        })
        root.addView(Button(this).apply {
            text = "授予日历读写权限"
            setOnClickListener {
                requestPermissions(arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR), 1003)
            }
        })
        root.addView(Button(this).apply {
            text = "开启通知权限"
            setOnClickListener {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1004)
                } else {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
        })
        root.addView(Button(this).apply {
            text = "小米 / 红米 权限指引"
            setOnClickListener {
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("MIUI / 澎湃 OS 授权步骤")
                    .setMessage(
                        "1. 设置 → 应用设置 → 应用管理 → Personal Agent → 权限 → 短信，选择「始终允许」。\n" +
                        "2. 若该处没有短信开关：打开「手机管家 → 应用管理 → 权限 → 短信」，或关闭开发者选项里的「MIUI 优化」后重启再试。\n" +
                        "3. 若开启后仍读不到短信（MIUI 的空白通行证）：本应用已支持用「通知使用权」兜底，只能读取开启之后的新短信。\n" +
                        "4. 通知使用权：设置 → 通知与控制中心 → 通知使用权 → 勾选 Personal Agent。\n" +
                        "5. 后台保活：设置 → 应用设置 → 应用管理 → Personal Agent → 省电策略选「无限制」，并允许自启动。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            }
        })
        root.addView(Button(this).apply {
            text = "检查当前权限状态"
            setOnClickListener {
                val sms = checkSelfPermission(android.Manifest.permission.READ_SMS) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val cal = checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val notif = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this@SettingsActivity).contains(packageName)
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("权限状态")
                    .setMessage(
                        "短信读取：" + (if (sms) "已授权" else "未授权（可用通知监听兜底）") + "\n" +
                        "日历读写：" + (if (cal) "已授权" else "未授权") + "\n" +
                        "通知使用权：" + (if (notif) "已开启" else "未开启")
                    )
                    .setPositiveButton("去开启通知使用权") { _, _ ->
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }
        })
        root.addView(Button(this).apply {
            text = "授予短信读取权限"
            setOnClickListener {
                requestPermissions(arrayOf(android.Manifest.permission.READ_SMS), 1001)
            }
        })

        root.addView(Button(this).apply {
            text = "保存设置"
            setOnClickListener {
                store.save(
                    ModelConfig(
                        providerId = preset.id,
                        label = preset.label,
                        baseUrl = baseUrl.text.toString().trim(),
                        apiKey = apiKey.text.toString().trim(),
                        textModel = textModel.text.toString().trim()
                            .ifEmpty { preset.textModel },
                        visionModel = visionModel.text.toString().trim(),
                        supportsVision = visionModel.text.toString().trim().isNotEmpty()
                    )
                )
                store.saveMail(
                    mailHost.text.toString().trim(),
                    mailPort.text.toString().trim().toIntOrNull() ?: 993,
                    mailUser.text.toString().trim(),
                    mailPass.text.toString().trim(),
                    smtpHost.text.toString().trim(),
                    smtpPort.text.toString().trim().toIntOrNull() ?: 465
                )
                store.ttsEnabled = ttsSwitch.isChecked
                store.alwaysOn = alwaysOnSwitch.isChecked
                store.alwaysOnInterval = intervalField.text.toString().trim().toIntOrNull()?.coerceIn(5, 240) ?: 15
                store.sandboxStrict = strictSwitch.isChecked
                store.confirmWrites = confirmSwitch.isChecked
                com.pagent.app.core.agent.ConfirmationGate.enabled = confirmSwitch.isChecked
                store.evolutionEnabled = evoSwitch.isChecked
                val svcIntent = Intent(this@SettingsActivity, com.pagent.app.platform.ProactiveService::class.java)
                if (alwaysOnSwitch.isChecked) {
                    androidx.core.content.ContextCompat.startForegroundService(this@SettingsActivity, svcIntent)
                } else {
                    stopService(svcIntent)
                }
                Toast.makeText(this@SettingsActivity, "已保存", Toast.LENGTH_SHORT).show()
                finish()
            }
        })

        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        title = "设置"
    }
}
