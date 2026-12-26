# Dev Tree
<!-- devtree:1 -->
<!-- docs: designs=docs/system-design plans=docs/dev-plans -->
<!-- devtree:config: {"protectedBranches":["main","master"],"branchPattern":"feat/<topic>","language":"zh","bridgeClaudeMd":true} -->

## P-001 [Archived] v1.0.0 基线（C000–C031）
Design: [base](docs/system-design/base.md) | [architecture](docs/system-design/architecture.md) | [agent_runtime](docs/system-design/agent_runtime.md) | [workflow](docs/system-design/workflow.md) | [memory](docs/system-design/memory.md) | [tracking](docs/system-design/tracking.md) | [ui](docs/system-design/ui.md) | [archive-index](docs/dev-plans/archive/INDEX.md)
ContextDoc: [harness](backend/src/main/java/jobapply/harness/CONTEXT.md) | [agents](backend/src/main/java/jobapply/agents/CONTEXT.md) | [workflow](backend/src/main/java/jobapply/workflow/CONTEXT.md) | [tools](backend/src/main/java/jobapply/tools/CONTEXT.md) | [frontend](frontend/src/CONTEXT.md) | [appbuild](appbuild/CONTEXT.md)

### Archived Baseline

- [x] **v1.0.0 全部历史计划（C000–C031）已完成并冻结归档** <!-- id: P001-T01 -->
  Context: 只读历史基线，禁止向本 Plan 追加任何新任务；新功能/重构从 P-002 起独立建 Plan。
  Code: docs/dev-plans/archive/INDEX.md
  Verify: v1.0.0 已发布，全部 62 份 C000–C031 历史计划归档至 docs/dev-plans/archive/。

## P-002 运行时体验与扩展增强（用量、流式、压缩、外部 Skill）
Design: [agent_runtime](docs/system-design/agent_runtime.md) | [ui](docs/system-design/ui.md) | [memory](docs/system-design/memory.md) | [P-002-RuntimeUxPhase2](docs/dev-plans/P-002-RuntimeUxPhase2.md) | Handoff: [P-002-handoff](docs/dev-plans/P-002-handoff.md)
ContextDoc: [harness](backend/src/main/java/jobapply/harness/CONTEXT.md) | [config](backend/src/main/java/jobapply/config/CONTEXT.md) | [workflow](backend/src/main/java/jobapply/workflow/CONTEXT.md) | [tools](backend/src/main/java/jobapply/tools/CONTEXT.md) | [persistence](backend/src/main/java/jobapply/persistence/CONTEXT.md) | [api](backend/src/main/java/jobapply/api/CONTEXT.md) | [frontend](frontend/src/CONTEXT.md)

### 1. Settings 用量与缓存命中率面板

- [x] **后端采集 Token 与缓存命中率并暴露聚合接口** <!-- id: P002-T01 -->
  Context: 在 Plugin.response 挂载 UsagePlugin 采集 Token 与缓存命中率（不计价），落盘 storage/usage/YYYY-MM.jsonl 并提供 GET /api/usage?range=all|30d|7d。
  Code: docs/dev-plans/P-002-RuntimeUxPhase2.md, backend/src/main/java/jobapply/harness/CONTEXT.md, backend/src/main/java/jobapply/persistence/CONTEXT.md, backend/src/main/java/jobapply/api/CONTEXT.md
  Verify: 单测覆盖三协议 Usage/缓存字段解析与 all/30d/7d 聚合，mvn -B clean verify 通过，接口不含计价字段。

- [x] **Settings 新增用量面板（概览热力图 + 模型分布）** <!-- id: P002-T02 -->
  Context: 在 Settings 新增「用量」页签（#/settings/usage），照用户截图实现 概览/模型 双视图与 全部/30天/7天 筛选，只展示用量与命中率。
  Code: docs/dev-plans/P-002-RuntimeUxPhase2.md, frontend/src/CONTEXT.md
  Verify: npm run build 通过；Settings 页双视图、日历热力图、堆叠柱状图、模型明细与缓存命中率渲染正常。

### 2. 模型流式 delta 输出

- [x] **后端流式 ModelCaller 与内存 SSE delta 推送** <!-- id: P002-T03 -->
  Context: 扩展 ModelCaller 走流式接口并经 RuntimeEvents 推送内存态 delta SSE（兼容 OpenAI/Anthropic/ChatGPT Responses），整段完成后统一落盘。
  Code: docs/dev-plans/P-002-RuntimeUxPhase2.md, backend/src/main/java/jobapply/harness/CONTEXT.md, backend/src/main/java/jobapply/config/CONTEXT.md, backend/src/main/java/jobapply/workflow/CONTEXT.md
  Verify: 三协议流式与 stop 取消单测通过，mvn -B clean verify 通过，不逐 token 写盘。

- [x] **前端流式增量渲染与落盘消息无缝切换** <!-- id: P002-T04 -->
  Context: 在 eventStream.ts、useLiveUpdates.ts 与 chat/ 增量拼接 text/thinking delta，落盘或 caught_up/reset 后无缝切换持久化消息。
  Code: docs/dev-plans/P-002-RuntimeUxPhase2.md, frontend/src/CONTEXT.md
  Verify: npm run build 通过；真实对话正文与思考逐字流式出现，工具执行与刷新后无重复或丢失。

### 3. Session 上下文自动压缩（80%）

- [x] **后端 80% 阈值检测与 CompactionPlugin 摘要锚点** <!-- id: P002-T05 -->
  Context: 新增 CompactionPlugin 挂于 Plugin.context，Session 上下文达到 80% 窗口或报超长错误时生成摘要锚点，原始 transcript.jsonl 完整保留。
  Code: docs/dev-plans/P-002-RuntimeUxPhase2.md, backend/src/main/java/jobapply/harness/CONTEXT.md, backend/src/main/java/jobapply/persistence/CONTEXT.md, backend/src/main/java/jobapply/config/CONTEXT.md
  Verify: 单测覆盖 80% 触发、摘要锚点拼接、超长兜底重试及 transcript.jsonl 原文不变；mvn -B clean verify 通过。

- [ ] **前端压缩锚点提示条与长对话验证** <!-- id: P002-T06 -->
  Context: 在 Session 对话区呈现可折叠的早期上下文压缩分隔条，支持继续向上浏览完整历史原文。
  Code: docs/dev-plans/P-002-RuntimeUxPhase2.md, frontend/src/CONTEXT.md
  Verify: npm run build 通过；长 Session 达到 80% 触发压缩后界面展示清晰且可继续多轮调研。

### 4. 外部 Skill 导入与脚本（两步走）

- [x] **Step 1：外部 SKILL.md 导入与启停管理界面** <!-- id: P002-T07 -->
  Context: Step 1：实现从本地目录或压缩包导入标准 SKILL.md（含 references/）至 storage/playbook/skills/，支持列表、启停与软删。
  Code: docs/dev-plans/P-002-RuntimeUxPhase2.md, backend/src/main/java/jobapply/harness/CONTEXT.md, backend/src/main/java/jobapply/persistence/CONTEXT.md, frontend/src/CONTEXT.md
  Verify: 导入外部 SKILL.md 后 SkillCatalog 立即可见、read_skill 可读、禁用不注入；mvn -B clean verify 与 npm run build 通过。

- [x] **Step 2：Skill scripts/ 密钥隔离执行工具** <!-- id: P002-T08 -->
  Context: Step 2（Step 1 稳定后推进）：实现 run_skill_script 隔离执行 Skill 自带 scripts/，彻底剥离 .env/personal.env 与密钥环境变量。
  Code: docs/dev-plans/P-002-RuntimeUxPhase2.md, backend/src/main/java/jobapply/tools/CONTEXT.md, docs/reference/agent-platform/E-skill-scripts.md
  Verify: 测试验证子进程环境不含任何密钥、仅限目标 Skill scripts/ 且超时可中止；mvn -B clean verify 通过。

### 5. P-002 收尾修补（-fix）

- [x] **P-002-fix：投递工作台压缩、结构化 FillEvent 透传及前后端收尾小修** <!-- id: P002-T09 -->
  Context: P-002-fix：投递工作台（apply）基于 Plan+现状+用户对话的上下文压缩（含三协议缓存 token 及 workFollowup/portalCheck 统一 contextWindow）、FillEvent 结构化 options/needDay 透传、SkillLibrary 符号链接与 Windows zip 边界、#/settings/usage 侧栏高亮与 .usage-page 冲突修复、用量热力图 P95 峰值单独着色、JobPage Files offered 同步；另已把全项目体检大块治理待办记入 P-002-RuntimeUxPhase2.md。
  Code: backend/src/main/java/jobapply/harness/plugins/CompactionPlugin.java, backend/src/main/java/jobapply/harness/plugins/ApplicationStatePlugin.java, backend/src/main/java/jobapply/tools/BrowserException.java, backend/src/main/java/jobapply/tools/FillEvent.java, backend/src/main/java/jobapply/workflow/JobThreadService.java, backend/src/main/java/jobapply/harness/context/SkillLibrary.java, frontend/src/App.tsx, frontend/src/pages/UsageSettings.tsx, frontend/src/pages/JobPage.tsx, frontend/src/styles.css
  Verify: mvn -B test（ApplicationState*/CompactionPluginTest/SkillLibraryTest/UsagePluginTest/UsageStatsTest/SkillScriptRunnerTest/RuntimeEventsTest）与 npm run build 全部通过。

## P-003 借 Mode / Plugin / Skill 架构清理补丁式代码
Design: [architecture](docs/system-design/architecture.md) | [agent_runtime](docs/system-design/agent_runtime.md) | [memory](docs/system-design/memory.md) | [ui](docs/system-design/ui.md) | [P-003-PluginSkillRefactor](docs/dev-plans/P-003-PluginSkillRefactor.md) | Handoff: [P-003-handoff](docs/dev-plans/P-003-handoff.md)
ContextDoc: [harness](backend/src/main/java/jobapply/harness/CONTEXT.md) | [workflow](backend/src/main/java/jobapply/workflow/CONTEXT.md) | [tools](backend/src/main/java/jobapply/tools/CONTEXT.md) | [persistence](backend/src/main/java/jobapply/persistence/CONTEXT.md) | [api](backend/src/main/java/jobapply/api/CONTEXT.md) | [frontend](frontend/src/CONTEXT.md)

### 1. Agent 装配与插件收口（A，先做）

- [x] **统一 AgentLauncher 与 Mode 承接业务文本** <!-- id: P003-T01 -->
  Context: 用 AgentLauncher 替换 JobThreadService/SessionRunner/OpenCodeSession 的手写装配；NEEDS_JOB 改 Mode frontmatter needs-job，删 Modes.forJob；开场白、portal-check 任务文本、CompactionPlugin 摘要提示词移进 Mode；deferred() 改用 run 上 resumeFirst 结构化标志。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, backend/src/main/java/jobapply/harness/CONTEXT.md, backend/src/main/java/jobapply/workflow/CONTEXT.md
  Verify: mvn -B clean verify 通过；各入口只经 AgentLauncher 装配，Java 中不再有业务开场白/摘要提示词文本。

- [x] **ending 插件合一与运行时杂项收口** <!-- id: P003-T02 -->
  Context: LimitNotePlugin、ConversationEndingPlugin、ApplicationStatePlugin 结束逻辑与两份 STOPPED 常量合成一个 ending 插件；重复读用量并入 UsagePlugin；PlaybookSeeder.seed() 改为启动一次；「申请 Agent/对话 Agent」旧称清理。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, backend/src/main/java/jobapply/harness/CONTEXT.md
  Verify: mvn -B clean verify 通过；真实投递与 Session 结束提示正常。

### 2. 控件工具瘦身 + 按特征的 Skill（B）

- [x] **PageScripts 拆 JS 资源与结构化回读** <!-- id: P003-T03 -->
  Context: PageScripts 内嵌 JS 拆成 resources/browser/*.js，月份解析合一、返回结构化 JSON；删 readBackMatched，verified 结构化交 ApplicationStatePlugin；PlaywrightMcpClient 中文业务提示移进 components skill；web_fetch 描述中 ATS API 地址移进 broad-search skill。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, backend/src/main/java/jobapply/tools/CONTEXT.md
  Verify: mvn -B clean verify 通过；常见下拉/日期快捷工具真实页面仍可用。

- [x] **按页面特征补/改 Skill** <!-- id: P003-T04 -->
  Context: 依真实运行数据补/改特征 skill（自绘下拉/combobox、滚轮日期、只读级联、可重复条目、上传简历后逐项回读、多步向导与确认框、登录验证码交接、投递额度、链接去重、SPA 加载等待），沉淀 lessons.md 填写偏好；站点 playbook 不再扩充。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, backend/src/main/java/jobapply/harness/CONTEXT.md
  Verify: SkillCatalog 列出新 skill；storage/eval/cases K01–K26 题卡与真实投递复跑不劣于改前。

### 3. 运行态与调度收敛 + 批量查状态闭环（C，依赖 A）

- [x] **JobThreadService 单份运行态对象与 bug 修复** <!-- id: P003-T05 -->
  Context: 7 个并发容器收成单份运行态对象，三份收尾清理合一；修 discard() 未清 running 与 workFollowup 入口漏检 discarded；SessionRunner、StatusCheckBatch 走同一 launcher。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, backend/src/main/java/jobapply/workflow/CONTEXT.md
  Verify: mvn -B clean verify 通过；丢弃运行中岗位后不再残留 running，丢弃后 followup 不再启动。

- [x] **statusChecks SSE 与需登录岗位闭环** <!-- id: P003-T06 -->
  Context: RuntimeEvents 增 statusChecks 事件，CheckBar.tsx 去掉轮询与定时器；需登录/查不了的岗位保留 Tab 入口，登录后可重查；SubRuns.tsx 轮询改事件驱动（可选）。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, backend/src/main/java/jobapply/workflow/CONTEXT.md, frontend/src/CONTEXT.md
  Verify: mvn -B clean verify 与 npm run build 通过；真实批量查状态无轮询请求，需登录岗位可点开登录后重查。

### 4. 存储去双轨与 Job.extra 强类型（D）

- [x] **Views 单轨、Turn.kind 与一次性迁移** <!-- id: P003-T07 -->
  Context: Views 只出 steps 删 tools 双轨（含前端回退与 ToolStep）；Turn 加 kind 替代中文前缀解码；一次性迁移旧 plan/NOTE 前缀/无状态结果后删兜底分支，确认无 LOGIN_OVERRIDE 后删 recordLoginOverride。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, backend/src/main/java/jobapply/api/CONTEXT.md, backend/src/main/java/jobapply/persistence/CONTEXT.md, frontend/src/CONTEXT.md
  Verify: 迁移跑完后 mvn -B clean verify 与 npm run build 通过；存量岗位在界面正常显示。

- [x] **Job.extra 强类型、JobLedger 拆分与 Tracker 减负** <!-- id: P003-T08 -->
  Context: Job.extra 核心键强类型化（手工键保留）；TrackerWriter 删 score/eligibility/next_action/blocker 四列；tracker/标签生成出锁去抖异步；JobLedger 按方法簇拆分；FillReportWriter 另存结构化 JSON；前端删未读字段；architecture.md 改成两个 workspace 实际存储。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, docs/system-design/architecture.md, backend/src/main/java/jobapply/persistence/CONTEXT.md
  Verify: mvn -B clean verify 通过；job.md 无四列，tracker 与界面数据一致。

### 5. 前端拆分（E）

- [x] **JobPage 子组件拆分与 styles.css 按域拆分** <!-- id: P003-T09 -->
  Context: JobPage.tsx 13 个子组件搬到 pages/job/ 不改逻辑；styles.css 按域拆分，删死类、清侧栏 4 处 !important（保留 body.resizing）、合并重复选择器。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md, frontend/src/CONTEXT.md
  Verify: npm run build 通过；页面外观与交互不变。

### 6. 总验收

- [x] **P-003 总门禁与真实投递跑通** <!-- id: P003-T10 -->
  Context: A–E 完成后跑总门禁，并由用户在本机 Chrome 真实投递从打开页面走到提交前。
  Code: docs/dev-plans/P-003-PluginSkillRefactor.md
  Verify: backend JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean verify 与 frontend npm run build 退出码 0；真实投递跑通。

## P-004 [Archived] 设置浮窗、用量补全与可选插话模式
Design: [ui](docs/system-design/ui.md) | [agent_runtime](docs/system-design/agent_runtime.md) | [P-004-SettingsUsageInterject](docs/dev-plans/archive/P-004-SettingsUsageInterject.md) | Handoff: [P-004-handoff](docs/dev-plans/archive/P-004-handoff.md)
ContextDoc: [frontend](frontend/src/CONTEXT.md) | [workflow](backend/src/main/java/jobapply/workflow/CONTEXT.md) | [api](backend/src/main/java/jobapply/api/CONTEXT.md)

2026-12-14 用户确认 P004-T01 至 P004-T05 全部验证通过，已结项归档。

### 1. 设置与用量展示

- [x] **设置改为类 ChatGPT 悬浮窗口 + 用量热力图/卡片悬浮提示** <!-- id: P004-T01 -->
  Context: 设置从整页改为遮罩上的模态框（左侧分类：模型/资料/用量/通用），Esc/遮罩/× 关闭回原页，#/settings 深链保留；用量热力图格子与概览卡片悬浮显示日期、Token、消息、缓存命中等。
  Code: docs/dev-plans/archive/P-004-SettingsUsageInterject.md, frontend/src/CONTEXT.md
  Verify: frontend npm run build 退出码 0；用户目测浮窗开关与悬浮提示。

- [x] **工作台与 Session 显示上下文占用** <!-- id: P004-T02 -->
  Context: 用最近一次响应 promptTokens / 模型 contextWindow（与 CompactionPlugin 口径一致）在投递工作台「用量」与 Session 对话显示已用/窗口/百分比。
  Code: docs/dev-plans/archive/P-004-SettingsUsageInterject.md, frontend/src/CONTEXT.md, backend/src/main/java/jobapply/api/CONTEXT.md
  Verify: mvn -B clean verify 与 npm run build 退出码 0；用户目测能看到占用。

### 2. 插话模式

- [x] **运行中消息可选「插话 / 排队」** <!-- id: P004-T03 -->
  Context: 输入框可切换插话（现状 steer）与排队（本轮结束后作为新消息发出），打断并发送保留，选择记住、通用设置可改默认；不改 AgentLoopEngine 主循环。
  Code: docs/dev-plans/archive/P-004-SettingsUsageInterject.md, frontend/src/CONTEXT.md, backend/src/main/java/jobapply/workflow/CONTEXT.md
  Verify: mvn -B clean verify 与 npm run build 退出码 0；用户实测排队消息在本轮结束后才被处理。

- [x] **上下文占用面板（类 Claude Code Context 面板）** <!-- id: P004-T04 -->
  Context: 用户 2026-12-05 追加：点开 Session 输入框旁的上下文指示弹出面板——「N% used · 已用/窗口」分色进度条、按类别拆分（系统提示词、工具定义、Skill、记忆/资料、消息、压缩摘要、自动压缩余量、剩余空间）各自 token 与百分比、可调自动压缩阈值；同时查清运行中输入框看不到上下文指示与插话/排队切换的原因。
  Code: docs/dev-plans/archive/P-004-SettingsUsageInterject.md, frontend/src/CONTEXT.md, backend/src/main/java/jobapply/harness/CONTEXT.md
  Verify: mvn -B clean verify 与 npm run build 退出码 0；用户目测面板。

### 3. Web Search 提供方

- [x] **Web Search 设置与多提供方搜索/读取（浏览器只留给核验与投递）** <!-- id: P004-T05 -->
  Context: 用户 2026-12-05 批准：设置加「Web Search」，provider = auto/deepseek/exa/parallel/firecrawl/tavily/zhipu/brave/searxng/duckduckgo/off；DeepSeek 单独填官方 key（不复用模型 key），走 /v1/tools/search 与 /v1/tools/fetch；auto 顺序：DeepSeek（填了才用）→ 无 key Parallel/Exa（会话粘住、失败换）→ Firecrawl → 已填 key 的 Tavily/智谱/Brave → DuckDuckGo/SearXNG；429 冷却 Retry-After/60s、额度用完冷却 15 分钟、401/403 不回退直接报、点名不回退；web_fetch 直读不够先走 DeepSeek/Parallel/Firecrawl fetch 再开 Chrome；提示词/skill 改为找岗位读详情走接口、浏览器只用于官网核验/登录站/投递。不做 deep_search，不改调研页开关策略，不用 Tavily/TinyFish 无 key 模式。
  Code: docs/dev-plans/archive/P-004-SettingsUsageInterject.md, backend/src/main/java/jobapply/tools/CONTEXT.md, backend/src/main/java/jobapply/config/CONTEXT.md, frontend/src/CONTEXT.md
  Verify: mvn -B clean verify 与 npm run build 退出码 0；用户实测 Session 找岗位时不再频繁开关页面。

## P-005 本机 Computer Use（取代 Playwright MCP 为主力 + macOS 原生应用）
Design: [agent_runtime](docs/system-design/agent_runtime.md) | [workflow](docs/system-design/workflow.md) | [ui](docs/system-design/ui.md) | [实现参考](docs/reference/research-agent-design.md#p-005-computer-use) | [P-005-LocalComputerUse](docs/dev-plans/P-005-LocalComputerUse.md) | [P-005-handoff](docs/dev-plans/P-005-handoff.md)
ContextDoc: [agents](backend/src/main/java/jobapply/agents/CONTEXT.md) | [harness](backend/src/main/java/jobapply/harness/CONTEXT.md) | [config](backend/src/main/java/jobapply/config/CONTEXT.md) | [tools](backend/src/main/java/jobapply/tools/CONTEXT.md) | [workflow](backend/src/main/java/jobapply/workflow/CONTEXT.md) | [api](backend/src/main/java/jobapply/api/CONTEXT.md) | [frontend](frontend/src/CONTEXT.md) | [appbuild](appbuild/CONTEXT.md)

### 1. 止血与两端核心跑通

- [x] **清理无关噪音并打通 Chrome Computer Use** <!-- id: P005-T01 -->
  Context: 第一刀+第二刀·Chrome（以现有 P005 底层为 Base）：还原无关噪音（10 个 SKILL.md、未测 Win/Linux 脚本、browser_visual 残留、AnthropicChatModel OFF、过宽 IMAGE_ECHO）；改造 visual.js/ChromeVision/ChromeSession/BrowserToolPolicy，输出清晰截图、仅精准遮密码与真 C 级框、点击前 1 次硬提交检查、统一 crop/点击坐标、放开 Cmd+A/C/X/V/Z 与普通按钮/图标按钮；修正多模态协议与弹窗时序，保 {KEY} 占位符与编号上传。
  Code: docs/dev-plans/P-005-LocalComputerUse.md, backend/src/main/resources/browser/visual.js, backend/src/main/java/jobapply/tools/ChromeVision.java, backend/src/main/java/jobapply/tools/ChromeSession.java, backend/src/main/java/jobapply/harness/policies/BrowserToolPolicy.java, backend/src/main/java/jobapply/config/ChatGptResponsesChatModel.java
  Verify: 用户监控下，在日常 Chrome 真实招聘页（另一标签页在前台时）由真实多模态模型看到清晰画面、按坐标操作自绘控件与输入、读回核对并停在提交前，无串页与误拦截。

- [x] **清理 macOS 原生桌面过度防御与开发态直跑** <!-- id: P005-T02 -->
  Context: 第二刀·macOS：去掉整窗涂灰与 360 节点炸弹、开启子窗口/弹窗采集、只遮 AXSecureTextField 与秘密文件窗口、去掉双次 inspect 判等误杀；放开 Cmd+C/X/V 等编辑快捷键、去掉 move/scroll 提交检查与 .mouseMoved/切窗误判接管、去掉全文 isClassC 误杀；修 IPC 阻塞与超时并提供开发态独立编译启动入口。
  Code: docs/dev-plans/P-005-LocalComputerUse.md, appbuild/macos/JobApply/DesktopCapture.swift, appbuild/macos/JobApply/DesktopWindow.swift, appbuild/macos/JobApply/DesktopInput.swift, appbuild/macos/JobApply/DesktopBridge.swift, backend/src/main/java/jobapply/tools/DesktopTools.java
  Verify: 在「文本编辑」新建未保存文稿、写作并调换顺序，移动窗口与中途停止接管修改后继续，确认清晰看图、无重复输入或按键残留、插话不误中断。

### 2. 架构收口与双场景验收

- [x] **架构瘦身、插件化收口与精准底线测试** <!-- id: P005-T03 -->
  Context: 第三刀（真机跑通后收口）：合并重复的 apply.md 与 apply-computer-use.md（Plugin 按驱动动态注入简短指引）；抽出 PlaywrightSession/ChromeSession 公共层；把 desktop 从 SessionRunner 割裂状态机拆薄并以串行插件/工具接入 Session（保留简历/搜索/记忆）；按用户确认将 Computer Use 设为默认主力驱动、Playwright MCP 保留为设置备选；只留精准守底线测试。
  Code: docs/dev-plans/P-005-LocalComputerUse.md, backend/src/main/resources/modes/apply.md, backend/src/main/java/jobapply/tools/BrowserSession.java, backend/src/main/java/jobapply/workflow/SessionRunner.java, backend/src/main/java/jobapply/agents/BaseAgent.java
  Verify: apply Mode 只剩一份主干、Session 无需切孤岛模式即可串行调用本机操作、Playwright/CDP 切换互斥清晰；mvn -B clean verify 与 npm run build 退出码 0。

- [x] **macOS 打包与双场景实机验收** <!-- id: P005-T04 -->
  Context: 在同一份 macOS 安装包验证 Computer Use 主力驱动与切回 Playwright MCP 的互斥切换，并完成 macOS 原生应用与日常 Chrome 真实申请（停在 prep.awaiting_review）两项实机验收。
  Code: docs/dev-plans/P-005-LocalComputerUse.md, docs/dev-plans/P-005-handoff.md, appbuild/CONTEXT.md, frontend/src/CONTEXT.md
  Verify: backend mvn -B clean verify、frontend npm run build 与 ./appbuild/build.sh macos 退出码均为 0；用户实机验收原生应用与停在 prep.awaiting_review 的真实申请。

### 3. 后段性能评估

- [x] **纯视觉 Computer Use 提速（收口、批动作、Overview）** <!-- id: P005-T05 -->
  Context: 按首轮 394 轮实机基线走纯视觉路线：1）收口工具（Computer Use 模式下移除 browser_fill_form/select_option/set_date，填表统一走 computer_use，仅保留 browser_file_upload 与限 C 级 {KEY} 的 browser_type）；2）computer_use 支持 actions[] 批动作（逐项底线检查、首错即停）与批尾约 220ms 稳定等待；3）新增纯视觉 overview 全页脱敏缩略图（带 scrollY 标尺）与 scroll_to 纵向直跳，确认历史截图仅保留最新一轮。
  Code: docs/dev-plans/P-005-LocalComputerUse.md, docs/dev-plans/P-005-handoff.md, backend/src/main/resources/browser/visual.js, backend/src/main/java/jobapply/tools/ChromeVision.java, backend/src/main/java/jobapply/tools/BrowserTools.java, backend/src/main/java/jobapply/tools/BrowserFillTools.java, backend/src/main/java/jobapply/harness/policies/BrowserToolPolicy.java, backend/src/main/java/jobapply/harness/plugins/JobPagePlugin.java
  Verify: 后端构建与相关单测通过；真实长表单投递中可单轮批动作填多框、overview+scroll_to 跳转且不再双轨冲突，轮次显著低于 394 轮基线。

## system-structure-html 系统架构可视化（长期维护）
Design: [system-structure-html](docs/dev-plans/system-structure-html.md) | [architecture](docs/system-design/architecture.md) | [agent_runtime](docs/system-design/agent_runtime.md)
ContextDoc: [harness](backend/src/main/java/jobapply/harness/CONTEXT.md) | [workflow](backend/src/main/java/jobapply/workflow/CONTEXT.md) | [tools](backend/src/main/java/jobapply/tools/CONTEXT.md) | [frontend](frontend/src/CONTEXT.md)

### 1. 首版页面

- [ ] **首版 6 页架构可视化 HTML 套件** <!-- id: SSH-T01 -->
  Context: 在 docs/system-design/html/ 建 6 个独立单文件 HTML 页（总览、后端分层、Agent 运行时、端到端流程、状态与数据、问题与分歧），左图右详情面板，代码路径以当前代码为准；长期随代码更新。
  Code: docs/dev-plans/system-structure-html.md, docs/system-design/html/
  Verify: 浏览器打开各页导航/tabs/节点交互/暗色模式正常无报错；抽查代码路径真实存在；用户目测验收。

## P-006 Computer Use 视觉感知与轨迹 RAG + 视频/多模态理解插件
Design: [agent_runtime](docs/system-design/agent_runtime.md) | [memory](docs/system-design/memory.md) | [workflow](docs/system-design/workflow.md) | [ui](docs/system-design/ui.md) | [Skydive 调研](docs/reference/research-skydive.md) | [P-006-ComputerUseVisualRagAndVideo](docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md)
Handoff: [P-006-handoff](docs/dev-plans/P-006-handoff.md)
ContextDoc: [harness](backend/src/main/java/jobapply/harness/CONTEXT.md) | [tools](backend/src/main/java/jobapply/tools/CONTEXT.md) | [memory](backend/src/main/java/jobapply/memory/CONTEXT.md) | [config](backend/src/main/java/jobapply/config/CONTEXT.md) | [frontend](frontend/src/CONTEXT.md)

### 第一部分：Computer Use 本地视觉感知、稳定回执与操作轨迹 RAG

- [ ] **解耦 batch 回执与四段耗时埋点** <!-- id: P006-T01 -->
  Context: 第一部分：把 batch 动作回执（已执行步数、停止步骤、原因及状态码）从 Frame 截图解耦，弹窗或文件选择框挡图时不再丢失进度；在 run-log.jsonl 按同源时钟补四段耗时（画面→命令就绪、就绪→开始、执行、输入结束→可用新图，不含画面与隐私内容）。
  Code: docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md, backend/src/main/java/jobapply/tools/ChromeVision.java, backend/src/main/java/jobapply/tools/BrowserSession.java, backend/src/main/java/jobapply/tools/BrowserFillTools.java, backend/src/main/java/jobapply/persistence/RunLog.java
  Verify: 弹窗/文件框挡图时工具结果仍准确回报已执行 N/M 步与停止原因，run-log.jsonl 产出四段同源时钟耗时且不含截图或隐私；mvn -B clean verify 退出码 0。

- [ ] **内存短窗稳态采帧与目标级防重排（stale_context）** <!-- id: P006-T02 -->
  Context: 第一部分：用内存短窗连续采帧与帧差稳定检测替代固定 220ms 盲等；坐标动作前核对帧代次、用户输入状态及目标邻域 patch diff，网页重排或用户介入时跳过旧坐标动作并返回 skipped / stale_context + 已执行步数 + 最新画面。
  Code: docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md, backend/src/main/java/jobapply/tools/ChromeVision.java, backend/src/main/java/jobapply/tools/BrowserFillTools.java, backend/src/main/java/jobapply/tools/CONTEXT.md
  Verify: 真实页面稳定后可早于 220ms 交帧、展开动效时不再截半成品图，目标区重排或用户介入时跳过旧坐标动作并返回 skipped/stale_context + 新图；mvn -B clean verify 退出码 0。

- [ ] **局部视觉有效性信号与视觉打转检测** <!-- id: P006-T03 -->
  Context: 第一部分：写动作前后算目标邻域及视口变化量，无明显变化时在工具回执中给模型客观提示；为内存帧计算轻量感知指纹（dHash）并接入 LoopDetector / LoopReminderPlugin，识别坐标微调下的视觉死循环（回到 t-2/t-3 状态）。
  Code: docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md, backend/src/main/java/jobapply/harness/plugins/LoopDetector.java, backend/src/main/java/jobapply/harness/plugins/LoopReminderPlugin.java, backend/src/main/java/jobapply/tools/ChromeVision.java, backend/src/main/java/jobapply/harness/CONTEXT.md
  Verify: 点偏或控件无响应时工具回执带出画面无变化提示，连续微调坐标视觉打转时触发 LoopReminderPlugin 提醒（帧指纹仅留内存不落盘）；mvn -B clean verify 退出码 0。

- [ ] **高摩擦轨迹蒸馏与主动操作 RAG 闭环** <!-- id: P006-T04 -->
  Context: 第一部分：从 runs/*.json 与 run-log.jsonl 自动筛出高摩擦后成功脱困片段，由现有 LLM 提炼为脱敏操作经验卡并复用 multilingual-e5-small 入库（严禁截图/C 级明文）；在插件层实现进页预检与卡壳（无效点击/stale_context/视觉打转）救援检索双时机主动注入。
  Code: docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md, backend/src/main/java/jobapply/memory/ExperienceIndex.java, backend/src/main/java/jobapply/memory/ExperienceSources.java, backend/src/main/java/jobapply/memory/ExperienceModel.java, backend/src/main/java/jobapply/harness/plugins/JobPagePlugin.java, backend/src/main/java/jobapply/memory/CONTEXT.md
  Verify: 真实投递日志能筛出高摩擦脱困片段并生成脱敏经验卡入库（不含截图与 C 级明文），再次进同类页或触发卡壳时主动检索注入上下文；mvn -B clean verify 退出码 0，并完成真实招聘页对比验收。

### ──────── 第二部分：面向非视频 / 纯文本模型的视频与多模态理解插件 ────────

- [ ] **本地关键帧提取与时间轴拼图底座** <!-- id: P006-T05 -->
  Context: 第二部分：实现本地视频/帧序列按场景变化与帧差去重抽关键帧、生成带时间戳的 Contact Sheet 拼图与按时间段放大取帧（临时产物仅在内存或即用即清目录，不落盘 Base64），并预留可选本地音轨转写（ASR）通道与优雅降级。
  Code: docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md, backend/src/main/java/jobapply/tools/CONTEXT.md, backend/src/main/java/jobapply/harness/CONTEXT.md
  Verify: 对本机真实短片可按场景变化抽帧并产出带时间戳拼图与按段放大帧，ASR 不可用时平滑退回纯画面模式，临时文件用完即清；mvn -B clean verify 退出码 0。

- [ ] **按模型能力自动分流的多模态理解插件** <!-- id: P006-T06 -->
  Context: 第二部分：实现按主模型能力自动分流的多模态理解 Harness 插件——支持静图的模型（如 deepseek-v4.1-flash）直接接收关键帧拼图与时间轴，纯文本模型走 ModelRegistry 新增的可选 vision 辅助模型转译为带时间戳的结构化视觉摘要，不改 AgentLoopEngine 主循环骨架。
  Code: docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md, backend/src/main/java/jobapply/config/ModelRegistry.java, backend/src/main/java/jobapply/config/ModelSettingsService.java, backend/src/main/java/jobapply/harness/CONTEXT.md, frontend/src/pages/ModelSettings.tsx
  Verify: 设置页可配置可选 vision 用途，静图主模型（如 deepseek-v4.1-flash）直收关键帧拼图，纯文本主模型经 vision 辅助模型转译拿到带时间戳摘要；mvn -B clean verify 与 frontend npm run build 退出码 0。

- [ ] **双场景接入（Session 视频分析 + Computer Use 动态采样）** <!-- id: P006-T07 -->
  Context: 第二部分：接入两大场景——① Session 视频文件分析工具（面试录屏、宣讲会、作品 Demo、页面复现录屏）；② Computer Use 按需短时动态采样观察（2–3 秒内浓缩 before→peak→settled 关键帧捕捉瞬态弹窗/动画，不拖慢常规动作）。
  Code: docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md, backend/src/main/java/jobapply/tools/ChromeVision.java, backend/src/main/java/jobapply/tools/BrowserTools.java, backend/src/main/java/jobapply/tools/CONTEXT.md, frontend/src/CONTEXT.md
  Verify: mvn -B clean verify 与 frontend npm run build 退出码 0；用户实机分别用 deepseek-v4.1-flash 与纯文本+vision 辅助模型跑通 Session 视频理解与 Computer Use 动态观察，临时文件自动清理。

## P-007 中英文切换与侧栏 Session 列表
Design: [ui](docs/system-design/ui.md) | [P-007-LanguageAndSidebarFixes](docs/dev-plans/P-007-LanguageAndSidebarFixes.md) | Handoff: [P-007-handoff](docs/dev-plans/P-007-handoff.md)
ContextDoc: [frontend](frontend/src/CONTEXT.md)

### 第一部分：两个小修复

- [x] **设置中的中英文切换** <!-- id: P007-T01 -->
  Context: 「设置 → 通用」切换中文 / English，默认中文，整个前端即时生效不刷新；自写 i18n.ts（t(中文, 英文)），不引依赖，一次做完；后端文字、Agent 回复与用户数据不翻译，代码用来判断或存储的中文不动。
  Code: docs/dev-plans/P-007-LanguageAndSidebarFixes.md, frontend/src/i18n.ts, frontend/src/pages/GeneralSettings.tsx, frontend/src/CONTEXT.md
  Verify: frontend npm run build 退出码 0；切到 English 后逐页除计划列明的内容外没有中文，草稿保留，刷新后仍是 English。

- [x] **侧栏每个 Project 默认 5 个 Session 与独立滚动区** <!-- id: P007-T02 -->
  Context: 每个 Project 先显示最新 5 个 Session（工作台不计数），「展开更多 / 收起」切换；当前打开的不在前 5 时额外显示；中间列表单独滚动，滚动条看得清且不被宽度手柄盖住。
  Code: docs/dev-plans/P-007-LanguageAndSidebarFixes.md, frontend/src/App.tsx, frontend/src/styles/layout.css, frontend/src/styles/components.css
  Verify: frontend npm run build 退出码 0；用户目测 5 条限制、展开收起、当前 Session 可见与明暗主题下的滚动条。
