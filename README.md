# Personal Agent（Android）

> 一个跑在自己手机上的个人 Agent：能对话、能听会说、能看图、能调工具、能记住你、能定时主动办事。
> 纯 Kotlin + 原生 Android，单模块，安装包约 5 MB，无跨语言运行时。

[![Android CI](https://github.com/xtdx/personal-agent-android/actions/workflows/android.yml/badge.svg)](https://github.com/xtdx/personal-agent-android/actions/workflows/android.yml)
![minSdk](https://img.shields.io/badge/minSdk-26-blue)
![targetSdk](https://img.shields.io/badge/targetSdk-33-blue)
![Kotlin](https://img.shields.io/badge/Kotlin-1.8.22-purple)
![License](https://img.shields.io/badge/license-MIT-green)

**[⬇ 下载最新 APK](https://github.com/xtdx/personal-agent-android/releases/latest)**（签名一致，可直接覆盖安装升级）

## 为什么是原生 Android

短信、通知监听、无障碍、前台常驻、精确闹钟这些能力，只有原生能稳定拿到。TypeScript / Python 方案在安卓上要么多带一个运行时（包体和保活都吃亏），要么仍需原生桥接——等于两套技术栈。所以选 Kotlin + 原生，`core` 层刻意不依赖 Android API，可以直接跑 JVM 单测。

## 能力一览

| 分类 | 已实现 |
|---|---|
| 对话 | 多轮上下文、16 条原文窗口 + 超长历史滚动摘要、最多 6–10 步工具循环、流式逐字输出 |
| 语音 | 系统 ASR 输入、系统 TTS 朗读 |
| 视觉 | 相册选图 → 压缩至 768px → 自动切多模态模型 |
| 模型 | GLM / MiniMax / Kimi / DeepSeek 官方接口，支持自定义 baseUrl + model |
| 工具 | 时间、沙箱读写、受限 Shell、HTTP、天气（Open-Meteo 免密钥）、搜索（Bing RSS 主通道）、短信读写、邮件 IMAP/SMTP、日程读写、闹钟增删查、应用列表、微信通知读取与无障碍代发 |
| 技能 | 一句话生成技能（声明式 HTTP / Shell 工具），可启停 |
| 渐进加载 | 工具分 tier：常用给全参数，扩展只给名称（先 `tool_load`）；技能用 `skill_read` 按需读全文 |
| 记忆 | 规则 + 模型双层抽取，近似去重；画像与记忆点可看可改 |
| 历史 | 任务维度档案（任务 id / 时间 / 原始请求 / 工具链 / 回复），`history_grep` 检索；保留期 1/3/6 个月 |
| 任务 | 普通 + 主动两套列表，输入自动对账，到点触发执行，自动判定完成并移出；三级优先级 P0 紧急 / P1 普通 / P2 可延后 |
| 依赖编排 | 前置任务没完成先挂 `blocked`，上游完成自动放行下游；失败按 5→10→20 分钟退避重试，默认 2 次，超限标 `failed` 并通知 |
| 调度 | 统一优先队列：用户直发 > 主动提醒 > 后台例行；同 key 排队期合并；用户发言让后台任务在下一步检查点主动让路 |
| 子智能体 | `spawn_subagent` 把重活派给独立上下文的帮手，只读工具、最多 6 步、并发 2、深度 1，只带回结论 |
| 可靠性 | 持久化 workflow：每步落库，进程被杀后重启自动从断点续跑，已完成步骤不重放，最多恢复 2 次；副作用幂等：发短信/发邮件/建日程按「轮次+工具+参数」去重，中断也不会重复发送 |
| 上下文 | 工具结果三态（无结果 / 失败 / 长结果），超 1600 字符自动落盘只回预览与路径；轻量意图路由：闲聊解释不进工具循环，省一轮模型调用 |
| 监控 | `monitor_add` 条件监控：盯 JSON 字段阈值（价格、库存）或整页变化，脚本自己轮询（最小 15 分钟），命中才唤醒 Agent，6 小时冷却 |
| 主动 | Always-On 前台常驻：平时睡着，短信 / 通知到达即事件唤醒，15 分钟定时兜底；开机恢复 |
| 安全 | 写文件 / 发消息 / 申请权限前必须确认；沙箱越界拦截；演化改动人工审核 |

## 界面原则：Intelligent UI

界面默认不打扰，有该做的事才出现：

- 主界面只有对话与输入框，记忆/技能/演化/任务/设置收进右上角「⋯」。
- 顶部建议条默认隐藏，仅在「有任务在办 / 24h 内到点 / 今天有日程 / 有闹钟」时渲染，最多 4 条；点一下即**预填意图并执行**。
- 任务变更、工具调用、任务结果插进对话流，不另开页面。
- 设置页常用项直给，低频项收进「显示高级设置」。

## 快速开始

```bash
# 需要 JDK 11 + Android SDK（platform 33 / build-tools 33）
export JAVA_HOME=/path/to/jdk-11
export ANDROID_HOME=/path/to/android-sdk

./gradlew :app:testDebugUnitTest   # 单元测试
./gradlew :app:assembleDebug       # 调试包
./gradlew :app:assembleRelease     # 发布包（需自备签名）
```

签名：复制 `keystore.properties.example` 为 `keystore.properties` 并填入口令；`keystore.properties` 与 `.jks` 均已被 `.gitignore` 排除。

首次启动：填个账号名（无需密码） → 初始化向导（申请短信/日历/通知权限，采最近短信、14 天日程、邮件、闹钟）→ 生成画像与记忆点 → 进对话；再到「设置」选供应商（DeepSeek / 智谱 GLM / Kimi，或自定义）→ 填 API Key → 点「拉取可用模型列表」→ 下拉选模型。地址会自动填好，不用查文档。

## 架构

```
com.pagent.app
├── MainActivity / AuthActivity / OnboardingActivity / SettingsActivity
├── MemoryActivity / SkillsActivity / EvolutionActivity / TaskActivity
├── core/
│   ├── agent/     AgentRuntime、AgentQueue、SubAgent、Workflow、Tools、Prompts、Confirmation、
│   │              ConversationMemory、MemoryExtractor、EvolutionEngine、SkillGenerator
│   ├── llm/       LlmClient（OpenAI 兼容）、ModelConfig、ProviderPresets
│   ├── task/      TaskManager（对账 / 排序 / 完成判定）
│   ├── storage/   Db（SQLite v9）
│   ├── sandbox/   Sandbox
│   ├── profile/   ProfileBuilder
│   └── AuthStore / SettingsStore
└── platform/      AgentApplication（启动恢复未完成执行）、ASR、TTS、图片、通知监听、
                   微信无障碍、短信/邮件/日程/闹钟/搜索、ProactiveService/Engine、
                   TaskScheduler/TaskRunner/AlarmReceiver
```

调度层：所有执行入口（用户输入、主动检查、到点任务）统一进 `AgentQueue`，按 用户 > 主动 > 后台 出队，用户发言会打断正在跑的后台任务。主循环只做"拆任务 + 判断"，需要多步检索/比对/汇总时交给子智能体。

Agent 循环：装配系统提示（人格 + 技能索引 + 工具索引 + 排序任务清单 + 记忆）→ 历史（摘要 + 16 条原文）→ 循环调用与工具执行（含确认闸门、多协议解析）→ 强制收尾结论 → 记忆抽取、任务完成判定、历史压缩、演化反思（均在后台）。

设计细节见 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)，界面原则见 [`docs/UI-DESIGN.md`](docs/UI-DESIGN.md)，版本记录见 [`docs/CHANGELOG.md`](docs/CHANGELOG.md)。

## 权限

侧载应用，不依赖 Google Play 政策，但仍需系统授权：

- `READ_SMS` / `RECEIVE_SMS` / `SEND_SMS`：短信读写（部分厂商 ROM 会拒绝或返回空数据，已内置通知监听兜底）
- `READ_CALENDAR` / `WRITE_CALENDAR`：日程读写
- `QUERY_ALL_PACKAGES`：已安装应用列表
- `POST_NOTIFICATIONS` / `FOREGROUND_SERVICE` / `RECEIVE_BOOT_COMPLETED`：通知、常驻、开机恢复
- `SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM`：任务与闹钟精确触发
- 通知使用权：读取短信/微信通知（短信权限的替代通道）
- 无障碍服务：微信代发（可选）

系统闹钟无读取 API，因此闹钟是自建表 + `AlarmManager`，不接管系统时钟应用。

## 安全边界

- **确认闸门**：`fs_write` / `shell` / `sms_send` / `mail_send` / `wechat_send` / `calendar_create` / `alarm_create` / `alarm_delete` / `request_permission` 执行前必须用户确认；无界面、超时 120s、拒绝一律不执行；后台定时任务需显式开启「后台写：允许」。
- **沙箱不是系统级隔离**：同进程同 UID，防误操作不防恶意代码。真隔离需要 `isolatedProcess` 服务。
- **本地优先**：账号（随机盐 + SHA-256）、API Key、邮箱密码、对话与记忆均只存本机。

详见 [`SECURITY.md`](SECURITY.md)。

## 已知限制

- 微信无官方接口：只能读通知 + 无障碍代发，拿不到历史聊天。
- 系统闹钟不可读；日历依赖 `CalendarContract`，部分 ROM 只读。
- 小米/红米等 ROM 可能拒绝短信权限，通知兜底只能拿开启后的新短信。
- 搜索走 Bing RSS，中文垂直领域结果质量有限。
- 后台精确触发受厂商省电策略影响，需允许自启动并关闭省电限制。

## Roadmap

- [ ] 沙箱迁到 `isolatedProcess`（真 UID 隔离）
- [x] 三级优先队列与用户抢占
- [x] 子智能体（独立上下文、只读工具）
- [x] 任务依赖的多步编排与失败重试
- [x] 持久化 workflow（进程被杀后从断点续跑，不重放已完成步骤）
- [ ] 记忆向量检索（当前为关键词 + 规则）
- [x] 对话流式输出（SSE，工具噪声自动过滤）

## 贡献与许可

欢迎 Issue / PR，先看 [`CONTRIBUTING.md`](CONTRIBUTING.md)。本项目采用 [MIT](LICENSE) 许可。

第三方依赖：OkHttp、AndroidX、javax.mail（android-mail）。使用第三方模型接口产生的费用与合规责任由使用者承担。
