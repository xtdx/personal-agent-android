# 架构说明

## 1. 分层

```
UI (Activity)          MainActivity / TaskActivity / MemoryActivity / SkillsActivity /
                       EvolutionActivity / SettingsActivity / AuthActivity / OnboardingActivity
platform/              Android 专属能力：ASR、TTS、相册、通知监听、无障碍、短信、邮件、
                       日程、闹钟、搜索、前台服务、AlarmManager、BroadcastReceiver
core/
  agent/               AgentRuntime（循环）、AgentQueue（优先队列）、SubAgent（子智能体）、
                       Tools（注册表）、Confirmation（闸门）、Prompts、MemoryExtractor、
                       EvolutionEngine、SkillGenerator
  llm/                 LlmClient（OpenAI 兼容）、ModelConfig、ProviderPresets
  task/                TaskManager（对账 / 排序 / 完成判定）
  storage/             Db（SQLiteOpenHelper，v9）
  sandbox/             Sandbox（目录 + 白名单 shell）
  profile/             ProfileBuilder（画像，LLM/规则双路径）
  AuthStore/SettingsStore
```

`core` 不依赖 Android API（除 Context 透传的部分），因此 `SandboxTest`、`AgentQueueTest` 可在 JVM 直跑。

## 2. Agent 循环

```
装配系统提示（人格 + 技能索引 + 工具索引(分 tier) + 任务清单(排序后) + 记忆 + 协议）
→ 历史（近 16 条，含图片首轮）
→ while step < limit:
     chat()
     解析工具调用：单行 JSON / DSML / OpenAI 风格 / 函数式
     需要确认 → ConfirmationGate 阻塞等待用户
     执行 → 结果回灌（附"完成就直接回答"指令）
→ 收尾：若最后一步是工具调用且没有文字，强制一次"只给结论"的调用
→ 记忆抽取（规则 + 模型）→ 任务完成判定 → 演化反思（可选）
```

**流式输出**：主循环的对话请求走 `LlmClient.chatStream`（SSE），增量经 `StreamFilter` 过滤后回调 UI 逐字渲染。`StreamFilter` 先攒一小段判断这一轮是不是工具调用 JSON——是就整段吞掉（不展示 `{"tool":...}`），否则放行并转为透传；服务端忽略 `stream` 参数直接返回整包 JSON 时自动降级。工具调用后的收尾请求仍走非流式，避免最后一句闪一下。后台任务不注册流式回调，行为不变。

**协议兼容**：主协议是单行 `{"tool":"x","args":{...}}`；DeepSeek 的 `<||DSML||...>`、OpenAI 的 `{"name","arguments"}`、`fn({...})` 都能解析，展示层会剥掉所有标签，避免把原始标记暴露给用户。

## 3. 调度：优先队列与子智能体

所有会"动起来"的任务都进同一个队列，而不是各自起线程：

| 优先级 | 入口 | 语义 |
|---|---|---|
| `USER` (0) | 用户输入 | 最高，入队即对正在跑的后台/主动任务发中断信号 |
| `PROACTIVE` (1) | 事件唤醒、主动检查、P0 到点任务 | 用户不在场时的"该说一句" |
| `BACKGROUND` (2) | 到点任务、例行刷新 | 剩余时间里跑，可被随时让路 |

- **去重**：同一 `dedupKey` 在排队期合并，不重复跑（短信连发、同一任务被多次唤起）。
- **抢占是协作式的**：队列只置一个 `interruptRequested` 标志，由 `AgentRuntime` 在每一步循环开头调用 `checkpoint()` 检查；命中则把该任务置回 `pending` 并返回，不强杀线程，避免写操作半途中断。
- **子智能体**：`spawn_subagent(brief)` 起一个全新上下文的帮手，只带任务说明和用户事实，不继承主对话。它只能调用只读白名单工具（查询/检索/读取），最多 6 步，并发 2，深度 1（不再嵌套）。结论以纯文本回灌主循环——主循环的上下文只增长一段结论，而不是中间所有工具输出。需要写操作时，子智能体在结论里写明建议，由主流程走确认闸门执行。

## 3.1 持久化 workflow（durable run）

一轮 Agent 循环落成一条 `runs` 记录，每一步的工具往返写进 `run_steps`：

```
runs(id, conv_id, task_id, kind, user_text, image_url, status, step, budget, attempt, error, created_at, updated_at)
run_steps(id, run_id, idx, role, content, created_at)
```

- **断点续跑**：进程被系统杀掉时 run 停在 `running`。`AgentApplication` 启动时扫一遍，把 `updated_at` 早于本次启动时刻的视为中断，重新入队从 `run_steps` 重建上下文继续。
- **不重放副作用**：已完成步骤的工具结果已经在库里，恢复后直接复用这些结果，只跑后续步骤；若崩溃恰好发生在"已发出工具调用、结果未落库"的间隙，会补一条提示让模型先用只读方式核对实际状态。
- **有界重试**：`attempt` 最多 2 次，`step >= budget` 或超次数的直接标 `failed`，避免每次开机反复重跑必然失败的活。
- **保留期**：非 running 的 run 保留 7 天，`cleanupRuns()` 清理孤儿步骤。

判定规则在 `core/agent/Workflow.kt`（纯函数，JVM 可测），执行编排在 `platform/AgentApplication.kt`。

## 4. 数据模型（SQLite，v11）

| 表 | 关键字段 | 用途 |
|---|---|---|
| conversations | id, title | 会话 |
| messages | conversation_id, role, content, image_path | 对话流（含工具结果） |
| memories | kind, text, keywords, confidence, source | 长期记忆，近似去重 |
| profile | content | 用户画像 |
| skills | name, description, body, tools_json, enabled | 技能 |
| prompt_versions | scope, content, version | 提示词版本 |
| evolution_log | target, payload, status | 演化提议（proposed/applied） |
| notifications | pkg, title, body | 通知监听缓存（短信/微信兜底） |
| alarms | label, hour, minute, enabled | 自建闹钟 |
| tasks | kind, title, detail, deps, status, trigger_at, repeat_rule, last_run, allow_write, priority | 任务（priority: 0 紧急 / 1 普通 / 2 可延后） |
| task_records | task_id, request, tool_log, reply | 任务维度执行档案（可 grep） |
| summaries | conversation_id, content, upto_id | 超长对话的滚动摘要 |
| runs | status, step, budget, attempt, updated_at | 一轮执行的持久化记录（durable run） |
| run_steps | run_id, idx, role, content | 该轮每一步的上下文快照，用于断点续跑 |
| side_effects | key, tool, status, attempts, result | 副作用幂等：同一轮同一动作只发一次 |
| monitors | url, path, op, value, interval_min, last_hash, last_hit, hits | 条件监控：脚本轮询，命中才唤醒 Agent |

## 5. 工具系统

- **tier 0（核心）**：完整参数直接进系统提示 —— 时间、文件读写、shell、http、天气、搜索、短信、邮件、日程、闹钟、应用列表、记忆检索、技能读取。
- **tier 1（扩展）**：只给名称，模型先 `tool_load` 取参数，减少上下文占用。
- **动态工具**：技能可声明 HTTP / Shell 工具，运行时并入 `dynamicSpecs()`。
- **确认闸门**：`fs_write`、`shell`、`sms_send`、`mail_send`、`wechat_send`、`calendar_create`、`alarm_create`、`alarm_delete`、`request_permission`。无界面即拒绝，超时 120s 拒绝；后台任务需 `allow_write` 才在该线程内预授权。
- **副作用幂等**：`Idempotency.GUARDED` 里的工具按 `sha256(runId|tool|排序后的参数)` 建键。已 `done` → 复用结果不再执行；`started` 中断 → 允许带提示重试一次；尝试满 2 次 → 拒绝并交回用户。解决断点续跑、超时重试重复发短信的问题。
- **结果归一化**：所有工具返回值过 `ToolResult.normalize` —— 短句按开头 12 字判定失败，空结果标〔无结果〕，超 1600 字符写入 `tool-results/<run>_<step>_<tool>.txt` 并只回预览+路径，避免长网页撑满上下文。

## 5.1 意图路由与条件监控

- **轻量路由**（`IntentRouter`）：含动作词或带附件 → 完整工具循环；纯问答/致意/翻译 → `runQuick`，只带基础人格+记忆+最近对话，不注入工具与任务清单，也跳过任务对账（对账本身要调模型）。拿不准一律走完整循环。
- **条件监控**（`monitors` + `MonitorEngine`）：取数与判断在脚本层，`Monitor.evaluate` 支持 JSON 路径阈值与整页哈希变化；命中后建一条 `proactive` 任务走统一队列，6 小时冷却；`MonitorScheduler` 独立请求码排 AlarmManager，开机与进程启动都重新挂上。

## 6. 超长历史压缩

- 原文窗口 16 条，消息总数超过 16 + 8 即触发一次压缩（后台线程，不阻塞回复）。
- 压缩输入 = 已有摘要 + 窗口外新增消息（每条截 300 字），输出 300–600 字条目化摘要，保留偏好/决定/任务状态/未决问题/关键结论，丢弃寒暄与时效信息，并覆盖已被推翻的旧结论。
- 结果存 `summaries`，`upto_id` 标记已压缩边界；下一轮提示词 = 摘要 + 最近 16 条原文。
- 原始消息不删，`history_grep` 仍可检索；摘要受历史保留期约束。

## 7. 任务系统

- 排序：P0/P1/P2 优先，其次主动任务组在前；组内无依赖按创建时间，有依赖取 `max(自身时间, 依赖链时间)`，带环保护。
- 执行：`TaskRunner.enqueue()` 交 `AgentQueue`，P0 走 `PROACTIVE`、其余走 `BACKGROUND`，排队而非抢占线程。
- `sync()`：新输入 → 与现有清单对账，输出 add/update/delete（重复、冲突合并，完成/取消直接删）。
- 触发：`TaskScheduler` + `AlarmManager`（精确闹钟不可用时降级），`TaskAlarmReceiver` → `TaskRunner` 后台跑一轮完整 Agent，结果通知 + 广播回前台，按 `repeat_rule` 续排；开机 `BootReceiver` 重挂。
- 依赖编排：`TaskGraph`（纯逻辑）按标题建依赖图。执行前若有未完成前置，任务置 `blocked` 并挂 10 分钟兜底检查；上游完成（自动判定或手动点完成）时 `releaseDependents()` 立刻把下游改回 `pending` 并入队，支持多级串联。找不到的前置任务视为已满足，避免改名/删任务把下游永久卡死。
- 失败重试：跑失败按 `TaskGraph.backoffMillis()` 退避重排（5 → 10 → 20 分钟，上限 1 小时），默认最多 2 次；超限置 `failed` 并通知。成功的任务重置计数，并按 `repeat_rule` 续排下一次。
- 完成判定：每轮针对任务做一次 JSON 判定，完成置 `done`（列表自动消失），并写「自动判定完成」记录。
- 历史：`task_records` 落原始请求、工具链、回复，`history_grep` 做 LIKE 检索；保留期 1/3/6 个月，启动与切换时清理。

## 8. 记忆

1. 规则层：30 组标记（身份/居住/偏好/忌口/预算/习惯），命中即截句入库。
2. 模型层：用户句 + 回复摘要 + 已有记忆 → 只输出稳定的本人事实/偏好，最多 3 条。
3. 去重：归一化后完全相同或互相包含视为同条，更新文本与置信度取高。
4. 使用：系统提示注入 top 12；`memory_search` 合并记忆与历史记录检索。

## 9. Always-On

设计是"平时睡着、有事才醒"，不是持续轮询：

- **事件唤醒**：`SmsReceiver`（新短信）、`NotificationRelayService`（通知到达，同包名 60s 内只醒一次）、`TaskAlarmReceiver`（到点任务）都直接投递到 `AgentQueue`，不另起临时线程。
- **定时兜底**：`ProactiveService` 前台常驻，默认 15 分钟（5–240 可调）补一次检查，防事件漏掉。
- **不打扰**：20 分钟内不重复推送；邮件 30 分钟节流；通知文案优先用模型给一句话建议，无模型则纯事实摘要。通知文案优先用模型给一句话建议，无模型则纯事实摘要。

## 10. 沙箱

`filesDir/sandbox` + `resolve()` 规范化校验防越界；命令白名单 15 个；`..` 拒绝；15s 超时强杀；输出截断；`strict` 模式禁执行。**注意**：同进程同 UID，不是系统级隔离，防误操作不防恶意代码。真隔离需迁 `isolatedProcess` 服务。

## 11. 安全与隐私

- API Key、邮箱密码只存本机 SharedPreferences。
- 账号：随机盐 + SHA-256，本地校验，不联网。
- 演化改动必须人工 apply；安全词（忽略安全/绕过/无需确认…）直接拦截。
