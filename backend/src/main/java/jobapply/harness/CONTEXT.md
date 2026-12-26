# `jobapply.harness`

## 模块职责

自研单 Agent 运行时核心（Model → Tool → Model）：提供唯一的插件化执行引擎、按运行上下文装配的工具箱、每轮上下文与页面快照组装，以及写操作白名单、硬提交拦截、C 级隐私脱敏与 URL SSRF 防护策略。

## 文件 / 子包地图

| 子包 | 文件数 | 职责与关键类 |
| --- | --- | --- |
| `harness/` | 1 | `package-info.java`（模块入口包说明） |
| `runtime/` | 10 | `AgentLoopEngine`（唯一循环）、`Loop`、`LoopEnd`、`LoopEvent`、`LoopObserver`、`ModelCaller`、`RunControl`、`ToolBox`、`ToolRegistry` |
| `plugins/` | 18 | `Plugin`、`PluginChain`、`ContextView`、`UsagePlugin`、`ApplicationStatePlugin`、`JobPagePlugin`、`DesktopPlugin`（P-005 本机桌面插件）、`PageElisionPlugin`、`LoopDetector`、`LoopReminderPlugin`、`EndingPlugin`（P-003 收尾合一）、`OldResultsPlugin`、`ResearchContextPlugin`、`FollowupContextPlugin`、`CompactionPlugin`（P-002 Session 上下文压缩）、`ContextMeterPlugin`（P-004 上下文明细）、`OperationExperiencePlugin`（P-006 T04 操作经验主动注入） |
| `policies/` | 10 | `BrowserToolPolicy`、`SubmitGuard`、`SubmitWords`、`FieldClassGuard`、`FieldIntent`、`GuardDecision`、`SnapshotRedactor`、`WebUrlPolicy`、`ToolNotAllowedException` |
| `context/` | 7 | `Conversation`、`FillContext`、`PopupView`、`SkillCatalog`、`SkillLibrary`（P-002 Skill 导入/启停/软删）、`StateView` |

## 核心对外接口 / 入口

- `AgentLoopEngine.run()`：按停止检查 → `inbox` 插话 → 工具上限 → `ContextView` 组装 → `ModelCaller.stream`（增量经 `LoopObserver.delta` 推给界面，P002-T03）→ 顺序工具执行（`toolBefore` / `ToolBox.run` / `toolAfter`）推进直至返回 `LoopEnd`（`Answered` / `Stopped` / `Ended` / `Summarized`）。
- `ToolRegistry.toolsFor(toolsets, allow, ctx)` / `ToolRegistry.toolsets()`：按 Mode 工具集（`desktop`、`browser-fill`、`apply-control`、`workbench-fill`、`research`、`followup`、`portal-check`、`workbench-followup`、`experience`、`reflect`、`delegate`、`skill-scripts`）与 `allowTools` 装配 `ToolBox`。
- `ModelCaller.stream(model, prompt, stop, deltas)`：订阅 `ChatModel.stream()`，在调用线程上按 `STREAM_TICK_MS = 50` 合并推出 `Delta`（`text` / `thinking` / 重试前的 `restart`），收完后拼成与 `call` 同形的 `ChatResponse`（正文、`reasoningContent` 思考、工具调用、原样保留的 `Usage`）；模型不支持流式时退回 `call`；`stop` 为 true 时立即取消订阅（断开连接）并抛 `ModelCaller.Stopped`，引擎按 `LoopEnd.Stopped` 结束。
- `Plugin` / `PluginChain`：生命周期钩子 `prompt`、`tools`、`context`、`overflow(RuntimeException)`（P-002：服务商报上下文超长时插件答应缩小上下文就重试一次）、`response`、`toolBefore`、`toolAfter`、`on(LoopEvent, Loop)`；事件含 `Started`、`PageShown`、`Heard`、`RoundDone`、`LimitReached`、`Finished`。
- 策略入口：`BrowserToolPolicy.check`、`SubmitGuard.click` / `readOnly` / `pageWarning`、`FieldClassGuard.check` / `withoutClassC`、`SnapshotRedactor.redact` / `withoutValues`、`WebUrlPolicy.check`、`FieldIntent.from` / `strip`。
- 上下文入口：`Conversation.messages`、`FillContext.context` / `sendable`、`StateView.render`、`PopupView.of`、`SkillCatalog.scan` / `load` / `autoInclude` / `disabled` / `directory`；`SkillLibrary.list` / `importDirectory` / `importZip` / `setEnabled` / `remove`。

## 关键不变量与注意事项

- **投递工具装配（P-005）**。`browser-fill` 只按本次驱动注册一组工具。默认使用原有 Playwright 工具，既不注册 `computer_use` 也不取图。开启后鼠标和普通按键只从 `computer_use` 发出，保留结构化核对、表单辅助和上传。所有操作由本轮的 `ToolBox` 分派。
- **临时画面（P-005）**。启用 Computer Use 后，`JobPagePlugin` 在首次打开投递页时经 `Loop.showPage` 交付首帧，并按当前驱动向系统提示动态注入简短指引。先匹配简历的申请延迟到第一次浏览器调用。`AgentLoopEngine` 按调用 ID 暂存工具返回的脱敏 JPEG，首帧说明在 `plugins.context(view)` 前并入视图以便 `ContextMeterPlugin` / `CompactionPlugin` 统计，`Conversation.attachObservations` 将工具画面安全合并到工具结果后且 `# 申请状态` 始终保持在上下文末尾；ChatGPT Responses API 走原生 `function_call_output.output` 图片数组。图片只在内存中随紧接的一次模型请求及其重试发送，不进入 `Turn`、用户附件、压缩摘要、事件或报告。中断时缺回执的操作记为结果未知，提示先观察再继续。
- **流式只给界面看，不逐 token 写盘**：增量只经 `LoopObserver.delta` → `RuntimeEvents` 内存推送；整段收完后才走 `plugins.response`、`reply` 落盘与工具执行，和非流式时完全一样。Anthropic 的流式分片不带思考原文（Spring AI 2.0.1），思考在收完时从最后一片的 `anthropicThinkingContents` 读出、一次推出。
- **唯一循环与瞬态重试**：所有场景共享 `AgentLoopEngine`；`ModelCaller.call` / `stream` 仅对瞬态异常指数退避重试（上限 `MODEL_RETRY = 2 分钟`），`NON_TRANSIENT` 异常或 `stop` 为 true 时立即抛出；工具异常在 `ToolBox.run` 转为 `ToolOutcome` 交回模型。
- **硬边界只写在代码里**：`BrowserToolPolicy` 禁止模型调 `browser_tabs`（仅 `SYSTEM` 可用）、禁止 `browser_press_key` 和 `computer_use` 的按键动作发送回车和空格、限制 `navigate` 同站点且 `target` 必须命中最新快照 `ref`、上传路径须在 `uploadsDir` 内；`SubmitGuard` 硬拒绝命中 `SubmitWords` 的提交按钮及包含提交词的对话框内确认按钮；`WebUrlPolicy` 拦截非 http(s)、URL 凭证及内网/回环/云元数据 SSRF 地址。
- **C 级隐私零明文进模型**：`FieldClassGuard` 拦截 C 级字段交给用户（仅已登记且 `personal.env` 有值的 `{KEY}` 占位符放行）；`SnapshotRedactor.withoutValues` 将真实值还原为 `{KEY}`，`redact` 遮罩 C 级节点为 `[已省略]`；`FillContext.sendable` 仅放行 `FORMS_AND_RESUME` 且非 `DISCREPANCY` 论断及合法占位符。
- **快照省略与打转提醒**：`Conversation` 对无结果调用补 `INTERRUPTED`，仅保留最新整页（或 `PopupView` 弹出层及基准整页 `LatestPage#base`），仅最近 `IMAGE_TURNS = 3` 条用户消息附带图片；`LoopDetector` / `LoopReminderPlugin` 仅追加提醒，不强制中断。P-006 T03 起 `LoopDetector.record` 返回 `Reminder(rule, text)`，另按 `ToolOutcome.VisualSignal.frameHash`（256 位 dHash，只在内存）检测视觉打转：写动作后画面回到 t-2/t-3 且不同于 t-1，连续两次即提醒，文字以 `提醒：画面在来回打转（visual_loop）` 开头，过程日志 `loop_detected` 的 `decision=visual_loop`。
- **操作经验主动注入（P-006 T04）**：`OperationExperiencePlugin` 由 `BaseAgent` 在含 `job-page` 的 Mode 里自动接上（不写进 Mode 文件，排在 `loop-reminder` 之后以便看到它追加的提醒），只调 `ExperienceIndex.operations` 检索 `operation` 类型卡片：① `LoopEvent.PageShown` 或浏览器工具后页面「站点 + 标题」变化时取同站点卡片（`PageShown` 时作为一条 note，其余附在工具结果末尾）；② 工具结果命中 `memory.StuckSignal`（failed/rejected、`stale_context`、`noVisibleChange` / 「画面无明显变化」、以「提醒：」开头含「连续 / 打转」的行）时做救援检索（同站点优先，可跨站点）。同一次运行同一张卡只推一次；无卡片或检索出错时不加任何文字。卡片是参考，不是规则，不拦截、不改主循环。
- **申请状态自动记账与起页时机**：`ApplicationStatePlugin` 在 `toolAfter` 消费 `FillEvent` 自动更新 `ApplicationState` 与报告草稿，结束时把 `LoopEnd` 写成这次运行的 `AgentRun`（用 `EndingPlugin.STOPPED` / `summarized`）；用量由 `UsagePlugin` 回调 `Workbench.modelCalled` 计数并记 `RunLog`；`JobPagePlugin` 在 `LoopEvent.Started` 且未延迟（`!browser.deferred()`，看 `AgentRun.resumeFirst`）时校验/打开岗位页并注入页面警告。
- **用量插件（P-002）**：`UsagePlugin` 挂在 `response` 钩子，由 `BaseAgent` 自动接在每次运行的插件链最后（不写进 Mode `plugins:`），把三协议用量统一成「输入含缓存命中」后追加 `storage/usage/YYYY-MM.jsonl`：openai 取 `Usage.getCacheReadInputTokens()`（缺省读原始 `prompt_tokens_details.cached_tokens`）；anthropic 的 `input_tokens` 不含缓存，加回 `cache_read` 与 `cache_creation`；chatgpt（Responses）读原始用量 Map 的 `input_tokens_details.cached_tokens`。没报用量不记，写盘失败只记日志不打断运行。可带一个 `Listener`，每次调模型都回调统一口径的输入/输出 token（申请工作台计数用）。
- **收尾合一（P-003）**：`EndingPlugin` 由 `BaseAgent` 自动接上（不写进 Mode）：`LimitReached` 时加 Mode `limit-note` 的 `NOTE`；`Finished` 时 `REPLY`（Session、后续段）写给用户的回复 / `STOPPED` / 总结加「回复继续」，`HAND_BACK`（子运行）不补，`STATE`（申请）交给 `ApplicationStatePlugin` 写进申请状态。
- **上下文占用（P-004）**：`LoopObserver.context(ContextUse)`（默认空）与 `withContext(listener)` 包装；由 `BaseAgent` 在带 `compaction` 的 Mode 里经 `UsagePlugin` 回调报出（输入 token 与 `CompactionPlugin` 同一口径）。T04 明细：`ContextMeterPlugin`（只量不改，`BaseAgent` 接在收尾插件之后、用量插件之前）在 `tools` 记工具定义估算、在 `context` 把最终那份 `ContextView` 按类别估算（系统提示词、工具定义、上下文里 `# skill 目录` 一节、其余上下文＝资料与记忆、`tail` 申请状态、最新页面快照、首条 `ANCHOR` 锚点＝压缩摘要、其余对话＝消息），`use(tokens, window)` 按真实输入 token 等比校正（零头补在最大项）。
- **上下文压缩（P-002）**：`CompactionPlugin` 用上一次回复的 `promptTokens` + 新对话估算（中日韩字 1 token、其余 4 字符 1 token），达到窗口的阈值时（默认 `TRIGGER = 0.8`；P-004 T04 起构造时可传 `DoubleSupplier threshold`，`BaseAgent` 传全局设置 `CompactionSettingsFile`，每次调模型前读，不在 (0, 1) 时按 0.8）从后往前留约 `KEEP = 0.2` 窗口的原文（至少 2 条、不从工具结果中间切开；超长兜底只留 2 条），之前的连同旧摘要交给主模型写结构化摘要，断点追加到 `compactions.jsonl`；发给模型的是 `NOTE` 锚点（`ANCHOR` + 摘要）+ 断点之后的原文，最新页面下标随之平移。摘要的系统提示词由 Mode 的 `templates.compaction` 传入（插件里没有业务提示词）；投递段另把申请状态一并交给摘要模型。必须排在 Mode `plugins:` 最后；断点 `from` 是原始对话下标，所以只用于 Session 和申请工作台（`BaseAgent` 对后续段拒绝装配）。写不出摘要时只记日志、这次不压缩。
- **Skill 渐进加载与预算**：`SkillCatalog.scan` 仅解析 `SKILL.md` frontmatter（损坏文件隔离到 `unavailable()` 不拖垮目录）；正文在 `load(name)` 时按 `BODY_BUDGET = 8_000` 字符截断加载。
- **Skill 按页面特征写（P-003）**：预置 skill 的 `description` 写「看到什么页面特征时用」，不按公司 / 平台写；控件工具（选下拉、设日期）只回状态码 + 选项原文，怎么处理写在 components skill 里；`apply-form` 末尾有「页面特征 → skill」索引。选下拉 / 设日期的「已核对」由 `FillEvent.Filled.readBack()`（脚本读回的结构化结果）决定，不从说明文字反推。
- **Skill 启停与导入（P-002）**：skill 目录里有 `.disabled` 标记文件即停用，进 `disabled()`、不进 `skills()`（上下文不列、`read_skill` 读不到、`run_skill_script` 不能跑）。`SkillLibrary` 导入外部标准 skill 到 `playbook/skills/<name>/`：先在 `playbook/.importing/<uuid>/` 暂存（zip 条目越出解压目录即整体拒绝），用与扫描同一套 `SkillCatalog.parse` 校验，同名拒绝，再一步挪入；软删经 `Trash.moveSkill` 挪进 `storage/.trash/`。

## 验证命令

在 `backend/` 目录下运行：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
