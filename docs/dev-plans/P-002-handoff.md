# P-002 交接记录 · 运行时体验与扩展增强

- 对应计划：[P-002-RuntimeUxPhase2.md](P-002-RuntimeUxPhase2.md)
- 施工方式（2026-11-28）：四组并行（各自 worktree），依次合并进 `P002` 分支；未 push。

## 基线验证（合并后的 `P002`）

- `backend/`：`JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean verify` 退出码 0，单元测试 511 个全过，`MemoryLedgerScenarioIT` 1/1。
- `frontend/`：`npm run build` 退出码 0（仅原有 chunk > 500 kB 警告）。
- 未运行：真实模型 + 真实界面的手动检查（T02 / T04 / T06 的界面部分），等用户试用。

## 各组落地

### 1. 用量面板（T01/T02）
- `UsagePlugin`（`response` 钩子，`BaseAgent` 自动接在插件链最后，不写进 Mode）→ `UsageLog` 追加 `storage/usage/YYYY-MM.jsonl`；`UsageStats` 聚合；`GET /api/usage?range=all|30d|7d`（不合法 400，无计价字段）。
- 前端 `pages/UsageSettings.tsx`，路由 `#/settings/usage`；图表手绘 SVG，无新依赖；热力图按当前可见区间 P95 封顶，`>P95` 的峰值日用单一琥珀色单独标出，侧栏在 `#/settings/usage` 下同样高亮「模型设置」；外层样式类改用 `.usage-page`（避免与模型设置页 `.usage` 冲突）。
- 口径：`input` 一律含缓存命中；`provider` 记的是协议（openai / anthropic / chatgpt），不是设置里的服务商 id；「消息」= 模型回复次数；只统计 `AgentLoopEngine` 循环内的调用（辅助模型、档案导入等不计）。

### 2. 流式 delta（T03/T04）
- `ModelCaller.stream`：每 50ms 合并增量，经 `LoopObserver.delta` → `RuntimeEvents.publishTransient` 推内存态 `delta` SSE（不进环形缓冲、无序号、不重放）；整段收完才走 `plugins.response`、落盘、执行工具。模型不支持流式时退回 `call`。
- 停止：立即取消流并抛 `ModelCaller.Stopped`，引擎按 `LoopEnd.Stopped` 结束，半截回复**不落盘**（与之前会话 agent 保留回复的行为不同）。
- 前端 `useLiveUpdates` 维护 `streaming` 段，持久化消息进入视图的同一次渲染里移除，避免闪烁与重复。
- 顺带修复：OpenCode 会话头改在调用线程写入（流式拦截器线程看不到 `ScopedValue`）；Gemini thought signature 也从流式块记录。
- 限制：Anthropic 思考受 Spring AI 2.0.1 限制，收完时一次出现（正文逐字）；中途打开/重连的页面只看到之后的增量。

### 3. 上下文压缩（T05/T06 + P002-T09-fix）
- `CompactionPlugin`（`context` 钩子，须排在 `plugins:` 最后；`modes/session.md` 和 `modes/apply.md` 已加）：上次输入 token（通过 `UsagePlugin.tokens(..., provider).input()` 换算，含 Anthropic 缓存 token）+ 新增估算 ≥ 80% 窗口时，用主模型生成结构化摘要，断点追加 `sessions/<id>/compactions.jsonl`（Session）或 `jobs/<id>/compactions.jsonl`（工作台投递段）；发给模型的是「摘要锚点 + 约 20% 窗口的近期原文」。`transcript.jsonl` 与 `run.conversation()` 原文不动。
- 投递工作台（`apply`）压缩：摘要阶段额外注入当前 `StateView`（`ApplicationState` 里的阶段、Plan 步骤、字段现状、决定和站点规律）以及早期用户原话/插话，侧重保留简历选择、用户约束与控件踩坑；`JobController` 同步读取 `compactions.jsonl`，工作台复用 `CompactionDivider` 展示断点；丢弃工作台时一并清理断点文件；`JobThreadService` 抽出 `newAgent(...)` 统一传入 `contextWindow`（补齐 `workFollowup` 与 `portalCheck`）。
- 超长兜底：新增 `Plugin.overflow(RuntimeException)`；`AgentLoopEngine.call()` 捕获错误，插件认出超长后强制压缩（只留 2 条）重试一次。合并时与流式组整合为：`send()` 走 `ModelCaller.stream`，`call()` 外层保留 `Stopped → null` 与超长重试。
- 窗口：`models.yaml` 的 `assignments.main.context_window` 优先，否则 `ModelPresets.contextWindow(model)` 按模型名取保守默认值（未知 128k）；设置页暂无窗口输入框。
- 前端：`kind: "compaction"` 消息 → `CompactionDivider` 可折叠分隔条，展开看摘要，上方原文仍可滚动查看。
- 注意：用户自定义过的 `storage/modes/session.md` 或 `storage/modes/apply.md` 需手动加 `compaction`；摘要只用主模型；followup 线程未启用。

### 4. 外部 Skill（T07/T08）
- `SkillLibrary`（`harness/context/`）+ `SkillController`（`/api/skills`：列表、目录导入、zip 导入、`PATCH` 启停、`DELETE` 软删进 `.trash`）；zip-slip 整包拒绝（含 Windows `\` 路径分隔符归一化），目录导入不复制符号链接（入口 `SKILL.md` 为符号链接时也拒绝），同名拒绝（400）。
- 停用 = skill 目录里的 `.disabled` 标记文件；`SkillCatalog` 跳过停用项。导入/停用从**下一次运行**起生效。预置 skill 删除后下次启动会被 seeder 补回（停用状态不会被覆盖）。
- `run_skill_script`（工具集 `skill-scripts`，已加入 apply / session / followup 三个 Mode）：只跑已启用 skill 的 `scripts/` 内文件（realpath 校验），环境变量从空构造（PATH、HOME、USER、LANG、TMPDIR、PYTHONIOENCODING、SKILL_DIR），默认超时 60s、最长 300s，停止/超时连子孙进程一起结束，输出截断 12,000 字符。
- 前端 `pages/SkillSettings.tsx`，挂在 Settings「运行」子页。
- 已知边界：只隔离环境变量，未做 OS 沙箱，脚本仍可读磁盘文件（含 `.env`）；PATH 按 macOS/Linux 写，未处理 Windows。

## 下一步（等用户指令）

1. 用户手动试用：用量页双视图与筛选；Session/工作台里正文与思考逐字流式、停止、刷新一致；长 Session 与长投递工作台到 80% 出现压缩分隔条且能继续；导入一个外部 skill 并运行其脚本。
2. 试用通过后把 T02 / T04 / T06 标为 done，再决定是否合并 PR。
3. 全项目代码体检识别出的 6 项大块治理待办已登记在 [P-002-RuntimeUxPhase2.md](P-002-RuntimeUxPhase2.md#后续大块治理待办全项目体检记录待确认后单独立项实施)，待后续按需单独立项。
