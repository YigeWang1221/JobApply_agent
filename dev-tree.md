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

- [ ] **前端流式增量渲染与落盘消息无缝切换** <!-- id: P002-T04 -->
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