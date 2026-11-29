# P-002 · 运行时体验与扩展增强（用量、流式、压缩、外部 Skill）

- 对应设计：[agent_runtime.md](../system-design/agent_runtime.md)、[ui.md](../system-design/ui.md)、[memory.md](../system-design/memory.md)
- 参考材料：[gap-context-compaction.md](../reference/gap-context-compaction.md)、[E-skill-scripts.md](../reference/agent-platform/E-skill-scripts.md)
- 涉及模块：[harness/CONTEXT.md](../../backend/src/main/java/jobapply/harness/CONTEXT.md)、[config/CONTEXT.md](../../backend/src/main/java/jobapply/config/CONTEXT.md)、[workflow/CONTEXT.md](../../backend/src/main/java/jobapply/workflow/CONTEXT.md)、[tools/CONTEXT.md](../../backend/src/main/java/jobapply/tools/CONTEXT.md)、[persistence/CONTEXT.md](../../backend/src/main/java/jobapply/persistence/CONTEXT.md)、[api/CONTEXT.md](../../backend/src/main/java/jobapply/api/CONTEXT.md)、[frontend/src/CONTEXT.md](../../frontend/src/CONTEXT.md)
- 状态：已施工合并进 `P002`（2026-11-28），T02/T04/T06 待用户界面验收；交接见 [P-002-handoff.md](P-002-handoff.md)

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

---

## Acceptance

1. **用量面板**：后端单测覆盖三协议用量/缓存字段解析与 `all/30d/7d` 聚合（无计价字段）；Settings「用量」页双视图与三档筛选渲染准确。
2. **流式 `delta`**：三协议流式与 `stop` 取消单测通过；真实对话文本与思考逐字流式渲染，刷新后与落盘记录一致。
3. **上下文压缩**：单测覆盖 80% 触发、摘要锚点拼接、超长兜底重试与 `transcript.jsonl` 原文不变；长 Session 达到 80% 后可自动压缩并继续调研。
4. **外部 Skill（两步）**：Step 1 导入后 `SkillCatalog` 立即可见且 `read_skill` 可读；Step 2 验证子进程环境不含任何密钥且超时可中止。
5. **总门禁**：`backend/` 下 `JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean verify` 退出码 `0`；`frontend/` 下 `npm run build` 退出码 `0`。
