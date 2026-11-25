# Personal Agent（Android）开发计划

## 1. 语言与框架选型

**结论：Kotlin + 原生 Android（单模块，纯 Kotlin 内核），不用跨语言运行时。**

| 候选 | 优势 | 为什么不选 |
|---|---|---|
| Kotlin + 原生（选定） | 短信、通知监听、无障碍、前台服务、摄像头/麦克风全部原生可及；单进程内存可控；无额外运行时 | — |
| TypeScript + Node（nodejs-mobile） | 与主流 harness 生态一致，Playwright 可用 | 安卓上无浏览器自动化、保活差、安装包大、系统能力仍需原生桥 |
| Python（Chaquo/Kivy） | 模型侧生态好 | 启动慢、包体大、后台常驻与权限适配差 |
| Flutter / RN | 跨端 | 系统级能力仍需原生插件，等于两套栈 |

架构分四层，纯 Kotlin 但按职责隔离，`core` 不依赖 Android API，可直接跑 JVM 单测：

```
ui/          Compose 之外用原生 View：对话、记忆、技能、演化审阅、设置
platform/    ASR、TTS、相册、短信、邮件、通知监听、微信桥、前台服务
core/
  llm/       供应商注册表、OpenAI 兼容客户端、多模态路由
  agent/     运行循环、工具注册表、技能引擎、提示词版本库、演化引擎
  memory/    会话库、记忆库、上下文装配、巩固（Dreamer）
  sandbox/   工作目录、受限 shell、文件与网络策略
storage/     SQLite（SQLiteOpenHelper）+ 文件版本库
```

## 2. 八项需求的实现方案

| # | 需求 | 方案 | 关键风险与对策 |
|---|---|---|---|
| 1 | 语音聊天 | `SpeechRecognizer`（在线/离线由系统决定）做 ASR，`TextToSpeech` 做 TTS；支持「长按说话」与「自动朗读回复」；ASR 失败回退到录音上传转写接口 | 系统 ASR 依赖 Google 服务；提供可插拔 ASR Provider（系统 / 自建 Whisper 兼容接口） |
| 2 | 图片输入 + 模型路由 | 相册/拍照 → 压缩到 ≤1024px、base64；`ModelRouter` 按输入模态选模型：纯文本走 textModel，含图走 visionModel；未配 visionModel 时明确拒绝并给出替代 | 各家中转平台字段差异，统一走 OpenAI `image_url` 格式 |
| 3 | Sandbox | 应用私有 `files/sandbox/<session>/`：受限工作目录 + `sh` 白名单命令 + 超时/输出上限；文件工具只能在该目录内读写；网络出站走域名白名单；关闭 shell 即「严格模式」 | 无 root 无法做内核级隔离，定位是「防误操作」而非「防恶意代码」，文档中明确 |
| 4 | 安卓运行 + 短信/邮件/微信 | 短信：`Telephony.Sms` 只读查询（需 READ_SMS）；邮件：IMAP over SSL（Jakarta Mail），支持多账户与只读同步；微信：通知监听读取消息 + 无障碍代发（用户手动开启，非官方接口） | 微信无官方 API，只能通知/无障碍，稳定性与合规风险高；默认关闭，逐项授权 |
| 5 | 历史与记忆展示 | SQLite 三表：`conversation`、`message`、`memory`；记忆页按「事实/偏好/情节」分组，可编辑、删除、看来源与时间 | 记忆膨胀 → 定期巩固与置信度剪枝 |
| 6 | 自定义 Skill | 用户自然语言描述需求 → `SkillGenerator` 产出 `SKILL.md + tools.json`（声明式 HTTP/Shell 工具，不执行任意代码）→ schema 校验 → 落盘热加载 | 生成质量不稳 → 生成后强制预览 + 试运行 + 失败回滚 |
| 7 | 自主修改 prompt/skill/tools | 每轮结束 `Reflection` 生成补丁（JSON diff）；三段式守卫：核心规则区不可改、schema 必须校验通过、默认需用户确认；全量版本化，可回滚；历史回放做 A/B | 自我改写失控 → 白名单字段 + 变更审阅页 + 一键回滚 |
| 8 | 多模型接入 | 统一 OpenAI 兼容客户端：智谱 GLM、MiniMax、Kimi、DeepSeek 官方预置（baseUrl + 默认模型），另支持任意自定义 baseUrl/model/apiKey，可配 vision 模型 | 各家字段差异（如 MiniMax 的 `bot_setting`）→ 适配层按 providerId 分支 |

## 3. 分期计划与验收

| 期 | 内容 | 验收标准 |
|---|---|---|
| P0（已完成） | 工程骨架、模型网关、设置页、对话闭环、APK 可编译 | 装包后配置 Key 即可对话；错误有明确提示 |
| P1 | 会话持久化 + 记忆抽取 + 历史页 | 重启后历史与记忆仍在，可编辑删除 |
| P2 | 语音（ASR/TTS）+ 图片输入 + 多模态路由 | 长按说话可回复；发图自动切多模态模型 |
| P3 | Sandbox + 工具（文件/Shell/HTTP/时间/计算） | 能在沙箱内建文件、跑命令，越界被拒 |
| P4 | 手机能力：短信读取、IMAP 邮件、通知监听、微信桥 | 逐项授权后可查短信/邮件，微信可读可发 |
| P5 | Skill 引擎 + 自动生成 + 管理页 | 一句需求生成可用技能并试运行成功 |
| P6 | 自演化：提示词/技能/工具版本化、审阅、回滚、回放 | 改动能看到 diff、能回滚、指标不倒退 |
| P7 | 打磨与发布包 | Release 签名、权限引导、体积与耗电优化 |

## 4. 数据模型（SQLite）

```sql
conversation(id, title, created_at, updated_at)
message(id, conversation_id, role, content, image_path, tokens, created_at)
memory(id, kind, text, keywords, confidence, source, updated_at)   -- kind: fact|preference|episode
skill(id, name, description, body, tools_json, version, enabled, created_at)
prompt_version(id, scope, content, version, created_at)            -- scope: system|skill|tools
evolution_log(id, target, diff, status, created_at)                -- status: proposed|applied|rolled_back
```

## 5. 安全与合规边界

- 短信、通知、无障碍均需用户在系统设置中逐项开启，App 内提供引导与「一键关闭」。
- 微信能力不调用任何非官方协议、不注入、不爬取服务器数据；仅通知监听与界面操作，且默认关闭。
- 自演化永不修改「安全与权限规则」区块；越权动作在生效前二次确认。
- 沙箱定位为防误操作，不承诺对抗恶意代码；不申请 root。

## 6. 当前进度

- v0.1（versionCode 1）：工程骨架 + 模型网关（四家预置 + 自定义）+ 设置页 + 对话闭环，已编译出 debug APK。
- 下一步：P1 持久化与记忆展示。

## 7. 进度更新（v0.8）

P1–P7 已完成主体实现，均编译进 Release 包：

- P1：SQLite 落库（会话/消息/记忆/技能/提示词版本/演化日志/通知），记忆页可编辑删除，历史随会话恢复。
- P2：系统 ASR + TTS 语音对话；相册选图后压缩编码，自动切多模态模型。
- P3：沙箱（白名单命令、超时、输出截断、路径越界拦截、严格模式）；工具含文件读写、shell、HTTP、时间、记忆检索、技能读取。
- P4：短信读取、IMAP 邮件（只读）、通知监听落库、微信通知读取与无障碍代发。
- P5：一句话生成技能（输出 SKILL.md 式说明 + 声明式工具），技能可启停、删除、查看；声明式 HTTP/Shell 工具已接入运行循环。
- P6：每轮反思生成改动建议，演化页可应用/拒绝；人格规则与技能说明版本化追加，安全词拦截。
- P7：Release 签名（keystore/pa-release.jks），versionCode 3 / versionName 0.8。
