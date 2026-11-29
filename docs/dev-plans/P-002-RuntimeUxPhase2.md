# P-002 · 运行时体验与扩展增强（用量、流式、压缩、外部 Skill）

- 对应设计：[agent_runtime.md](../system-design/agent_runtime.md)、[ui.md](../system-design/ui.md)、[memory.md](../system-design/memory.md)
- 参考材料：[gap-context-compaction.md](../reference/gap-context-compaction.md)、[E-skill-scripts.md](../reference/agent-platform/E-skill-scripts.md)
- 涉及模块：[harness/CONTEXT.md](../../backend/src/main/java/jobapply/harness/CONTEXT.md)、[config/CONTEXT.md](../../backend/src/main/java/jobapply/config/CONTEXT.md)、[workflow/CONTEXT.md](../../backend/src/main/java/jobapply/workflow/CONTEXT.md)、[tools/CONTEXT.md](../../backend/src/main/java/jobapply/tools/CONTEXT.md)、[persistence/CONTEXT.md](../../backend/src/main/java/jobapply/persistence/CONTEXT.md)、[api/CONTEXT.md](../../backend/src/main/java/jobapply/api/CONTEXT.md)、[frontend/src/CONTEXT.md](../../frontend/src/CONTEXT.md)
- 状态：已施工合并进 `P002`（2026-11-28），已补充 `P002-T09` 收尾修补（2026-11-29），T02/T04/T06 待用户界面验收；交接见 [P-002-handoff.md](P-002-handoff.md)

---

## Goal

围绕已落地的 `BaseAgent + AgentLoopEngine + PluginChain` 运行时，集中补齐四项运行时体验与扩展能力：
1. **Settings 用量与缓存命中率面板**（只统计用量与缓存命中率，不计价）；
2. **模型流式 `delta` 输出**（内存 SSE 实时推送，整段结束后落盘）；
3. **Session 上下文自动压缩**（达到模型窗口 **80%** 自动触发，保留 `transcript.jsonl` 原文）；
4. **外部 Skill 导入与脚本执行**（分两步：Step 1 纯文档 `SKILL.md` 导入管理；Step 2 `scripts/` 密钥隔离执行）。

---

## 不做

- **不做按 Mode 模型路由**、**不做 SQLite FTS5 / `index.sqlite`**（已由用户确认移除）。
- **不做计价**：不引入单价表、不做费用估算。
- 不逐 token 写盘；不删除或改写 `transcript.jsonl` 原文；不绕过 `BrowserFillTools` 硬提交守卫；绝不向 Skill 脚本暴露 `.env` / `personal.env` 或任何密钥环境变量。

---

## Scope

### 1. Settings 用量与缓存命中率面板（不计价）
- **后端**：新增 `UsagePlugin`（挂于 `Plugin.response`）读取 Spring AI `Usage`（`promptTokens`、`completionTokens`、三协议缓存命中 Token、`model`、`provider`、`mode`、`sessionId` / `jobId`、时间戳），按月追加写 `storage/usage/YYYY-MM.jsonl`；提供 `GET /api/usage?range=all|30d|7d` 聚合接口。
- **前端**：`Settings.tsx` 新增「用量」页签（`#/settings/usage`），按用户提供的紧凑卡片样式实现：
  - 顶部左侧 `概览 / 模型` 切换、右侧 `全部 / 30 天 / 7 天` 筛选；
  - `概览` 视图：KPI 卡片（会话数、消息数、Token 总量、缓存命中率、活跃天数、高峰时段、最常用模型）+ GitHub 风格日历热力图；
  - `模型` 视图：按日堆叠柱状图 + 模型明细列表（色点、模型名、`in · out`、缓存命中率、占比百分比）。

### 2. 模型流式 `delta` 输出
- **后端**：扩展 `ModelCaller`（含 `ChatGptResponsesChatModel` 等适配器）支持 `stream()`，将 `text` / `thinking` 增量经 `RuntimeEvents` 仅在内存 SSE 推送 `delta`（按 `session` / `job` 作用域隔离），整段响应结束后再统一落盘并执行工具；支持 `stop` 立即取消流。
- **前端**：`eventStream.ts` / `useLiveUpdates.ts` / `chat/` 增量拼接流式气泡与思考折叠区，收到落盘完成、`caught_up` 或 `reset` 后无缝切换持久化消息。

### 3. Session 上下文自动压缩（80% 触发）
- **后端**：`ModelConfig` / `ModelPresets` 维护默认/可覆盖的 `contextWindow`；新增 `CompactionPlugin`（挂于 `Plugin.context`），结合最近响应 `promptTokens` 与新增消息估算达到 **80%** 窗口时触发压缩（同时支持服务商报超长时的兜底压缩重试）；调用辅助/主模型生成结构化摘要锚点并追加写入断点记录，仅将「摘要锚点 + 最近保留轮次」发给模型，`transcript.jsonl` 原文完整保留。
- **前端**：Session 对话区在压缩断点处显示可折叠的「已自动压缩早期上下文」提示条，向上可继续回看完整历史原文。

### 4. 外部 Skill 导入与脚本执行（两步走）
- **Step 1（纯文档导入）**：提供后端导入/管理接口与前端界面，支持从本地目录或 `.zip` 导入标准 `SKILL.md`（含 `references/`）到 `storage/playbook/skills/<name>/`，支持启停开关与软删进 `.trash/`；`SkillCatalog` 跳过已禁用 Skill。
- **Step 2（脚本执行，Step 1 稳定后实施）**：实现受控 `run_skill_script` 工具，仅允许执行已启用 Skill 目录下 `scripts/` 内文件，限定超时与输出截断，子进程**显式构造干净环境变量**彻底剥离 `.env` / `personal.env` 与任何密钥。

### 5. P-002 收尾修补（-fix，对应任务 P002-T09）
- **投递工作台（`apply`）上下文压缩**：`CompactionPlugin` 扩展支持 `apply` 模式，结合 `StateView` 中的阶段、Plan、字段现状及早期用户原话/插话生成摘要，断点追加写入 `jobs/<id>/compactions.jsonl`（`run.conversation()` 原文不动），工作台界面复用 `CompactionDivider` 展示，丢弃工作台时一并清理断点；同步按三协议口径统计缓存 token。
- **用量热力图与侧栏高亮**：热力图按当前可见区间 P95 封顶，`>P95` 峰值日用单一琥珀色单独标出；`#/settings/usage` 时侧栏同步高亮「模型设置」。
- **`SkillLibrary` 边界修复**：`importDirectory` 拒绝符号链接入口 `SKILL.md`；`unzip` 对 Windows `\` 路径分隔符归一化后再校验越界。
- **结构化透传与零风险小修**：
  - `BrowserException.ToolFailed` / `FillEvent.NotFilled` 透传脱敏后的 `options` 与 `needDay`，`ApplicationStatePlugin` 移除 `OPTION_LINE` 正则与 `contains("need_day")` 文本反解析；
  - `UsageSettings.tsx` 与 `styles.css` 将用量页外层 `.usage` 改为 `.usage-page`，解决与 `ModelSettings.tsx` `.usage` 的样式冲突；
  - `JobThreadService` 抽出 `newAgent(...)` 统一传入 `contextWindow`（补齐 `workFollowup` 与 `portalCheck`）；
  - `JobPage.tsx` 的 `Files` 子组件在 `offered` 非空更新时同步刷新 `assets` 状态。

---

## Acceptance

1. **用量面板**：后端单测覆盖三协议用量/缓存字段解析与 `all/30d/7d` 聚合（无计价字段）；Settings「用量」页双视图与三档筛选渲染准确。
2. **流式 `delta`**：三协议流式与 `stop` 取消单测通过；真实对话文本与思考逐字流式渲染，刷新后与落盘记录一致。
3. **上下文压缩**：单测覆盖 80% 触发、摘要锚点拼接、超长兜底重试与 `transcript.jsonl` 原文不变；长 Session 达到 80% 后可自动压缩并继续调研。
4. **外部 Skill（两步）**：Step 1 导入后 `SkillCatalog` 立即可见且 `read_skill` 可读；Step 2 验证子进程环境不含任何密钥且超时可中止。
5. **总门禁**：`backend/` 下 `JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean verify` 退出码 `0`；`frontend/` 下 `npm run build` 退出码 `0`。

---

## 后续大块治理待办（全项目体检记录，待确认后单独立项实施）

> **2026-11-29**：第 1–5 项已并入 [P-003-PluginSkillRefactor.md](P-003-PluginSkillRefactor.md)；第 6 项仍按需。

> 本节记录多 Agent 全项目代码体检中识别出的大块改造位置、要求与业务思路；**不属于当前 `P-002` 执行范围**，待 `P-002` 验收后再由用户决定优先级与立项时机。

1. **批量查状态需登录页保留与闭环交互**
   - **涉及位置**：`backend/src/main/java/jobapply/workflow/StatusCheckBatch.java`、`backend/src/main/java/jobapply/workflow/RuntimeEvents.java`、`frontend/src/dashboard/CheckBar.tsx`（L148–L180）。
   - **要求与思路**：日常一对一投递只开 1–2 个 Tab，重点解决批量查状态时部分站点会话过期需登录的问题——能查的查完即关 Tab；需登录 / 查不了的岗位留下来并在查状态条下方展示对应 Tab 入口，点击直接跳转对应网页登录后再重查；后端补齐 `statusChecks` SSE 事件推送，删掉 `CheckBar.tsx` 里 `2s` 轮询 + `1.5s / 6s` 双定时器盲猜重拉。
2. **控件脚本瘦身 + Skill / Plugin / MCP 承接长尾**
   - **涉及位置**：`backend/src/main/java/jobapply/tools/PageScripts.java`（900 行）、`backend/src/main/java/jobapply/tools/PlaywrightMcpClient.java`（873 行）。
   - **要求与思路**：保留快捷工具针对 80% 常见下拉/日期控件提速的优势，但把内嵌 JS 文本块拆成独立 `.js` 资源文件、合并 3 份重复的月份解析，并让 JS 直接返回结构化 JSON（替代 `readBackMatched` 中文子串反推）；遇到长尾奇葩控件（如 180 次盲点箭头、特殊级联），不再往通用 JS 里叠特判补丁，转由 P-002 搭好的外部 Skill + Plugin + MCP 体系沉淀承接。
3. **`JobThreadService` 与并发调度拆分**
   - **涉及位置**：`backend/src/main/java/jobapply/workflow/JobThreadService.java`（1,439 行）、`SessionRunner.java`（529 行）、`StatusCheckBatch.java`（386 行）。
   - **要求与思路**：拆出独立的按站限流调度器与「投递段 / 后续段」执行单元，把散在 7 个并发容器（`discarded`、`stopRequested`、`inbox`、`live`、`releaseWhenDone`、`queued`、`running`）的手工同步清理收敛成单份运行态对象（顺带根治 `discard` 未清 `running` 与 `workFollowup` 入口漏检 `discarded`），消除三处复制的调度样板。
4. **`Job.extra()` 强类型化与 `JobLedger` / `Views` 减负**
   - **涉及位置**：`backend/src/main/java/jobapply/persistence/JobRepository.java`、`JobLedger.java`（1,076 行）、`TrackerWriter.java`（449 行）、`backend/src/main/java/jobapply/api/Views.java`（653 行）。
   - **要求与思路**：将 `Job.extra()` 中十余个核心业务键抽取为强类型子值对象（如 `CheckSchedule`、`PortalState`、`ClosureInfo`），按子域拆分 `JobLedger` 并优化全局写锁内全盘扫盘写放大；清理 `Views.java` 中旧 `tools` 双轨、`Turn.NOTE` 中文前缀解码及与业务/HTTP 耦合的辅助方法。
5. **前端 `styles.css` 与 `JobPage.tsx` 模块化拆分**
   - **涉及位置**：`frontend/src/styles.css`（4,703 行）、`frontend/src/pages/JobPage.tsx`（1,145 行）。
   - **要求与思路**：将 `styles.css` 按域拆分为多份样式文件（如 `base` / `layout` / `chat` / `dashboard` / `settings`），清理跨千行覆写、4 处侧栏 `!important` 及改版遗留死样式（`.cards` / `.projgrp` / `.projbody` / `.ptag`）；将 `JobPage.tsx` 右栏十余个面板拆到独立组件文件。
6. **（按需）浏览器底座与供应商推理状态槽**
   - **涉及位置**：`backend/src/main/java/jobapply/tools/OwnerBrowser.java`（625 行）+ `resources/browser/*.cjs`、`backend/src/main/java/jobapply/domain/AgentRun.java` + `GeminiThoughtSignatures.java`（228 行）+ `ChatGptResponsesChatModel.java`。
   - **要求与思路**：`@playwright/mcp 0.0.83` 的 `.cjs` 补丁在继续使用期间须保留且谨慎升级；若未来需要彻底摆脱 URL 猜标签页与私有 API 劫持，可评估替换为直接暴露 `targetId` 的薄 CDP/Playwright sidecar；若后续重度使用 Gemini 3 / ChatGPT 套餐，可在 `AgentRun.Turn` 增加透传的供应商状态槽替代底层内存 LRU + 字节流劫持。
