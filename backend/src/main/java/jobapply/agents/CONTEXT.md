# `jobapply.agents`

## 模块职责

负责 Base Agent 的外置 `Mode` 加载与装配，以及受限深度的单向 Subagent 任务委托执行。所有运行场景（Session、投递段、后续段及各类子任务）均通过替换 `Mode` 配置复用同一 `AgentLoopEngine` 循环。

## 文件 / 子包地图

| 文件 | 职责与核心内容 |
| --- | --- |
| `Mode.java` | 不可变 `Mode` record（系统提示词、工具集、`allowTools`、插件列表、子 Mode、`dropReplyWhenStopped`、`toolCallLimit`、`limitNote`、`SkillScope`） |
| `Modes.java` | 从 `storage/modes/<name>.md`（优先）或 classpath `modes/<name>.md` 解析 Mode；提供 `get` 与 `forJob` |
| `BaseAgent.java` | 按 `Mode` 从 `ToolRegistry` 装配 `ToolBox` 与 `PluginChain`，驱动 `AgentLoopEngine`；提供 `run`/`apply`/`session`/`followup`/`subagent` |
| `SubagentExecutor.java` | Depth=2 单向 Subagent 树执行器：`bind` 提供 `delegate` 能力，`run` 隔离上下文与浏览器标签页并持久化 `SubRun` |
| `package-info.java` | 包说明（C030 Base Agent 装配） |

## 核心对外接口 / 入口

- `Modes.get(StorageLayout layout, String name)` / `Modes.forJob(StorageLayout layout, boolean applySegment)`：加载指定 Mode 或按 `job.md` 的阶段选择 `APPLY` / `FOLLOWUP`。
- `Modes` 内置常量：`SESSION`、`APPLY`、`FOLLOWUP`、`WEB_RESEARCH`、`REFLECT`、`PORTAL_CHECK`、`RESUME_MATCH`、`INTERVIEW_PREP`。
- `BaseAgent.run(Mode, RunContext, List<AgentRun.Turn>, RunControl, Consumer<AgentRun.Turn>)`：通用运行入口；场景快捷入口为 `apply(...)`、`session(...)`、`followup(...)`、`subagent(...)`。
- `BaseAgent.plugins` 支持的插件名：`application-state`、`job-page`、`page-elision`、`loop-reminder`、`conversation-ending`、`limit-note`、`old-results`、`research-context`、`followup-context`、`compaction`（P-002，只用于 Session，须排最后；窗口由 `BaseAgent(model, services, contextWindow)` 传入，2 参构造按模型名取默认值）。
- 除 Mode 声明的插件外，`BaseAgent.plugins` 总在链尾自动追加 `UsagePlugin`（P-002 用量，接口格式按主模型类型判断：`AnthropicChatModel` → anthropic、`ChatGptResponsesChatModel` → chatgpt、其余 → openai）。
- `SubagentExecutor.tabOwner(String subRunId)`：生成子运行独立的标签页所有者标识 `sub:<subRunId>`。
- `SubagentExecutor.Frame(String runId, int depth)`：记录在 `RunContext` 中的调用树层级节点（Session 为 0，Job 线程为 1）。

## 关键不变量与注意事项

- **Mode 不缓存且严格校验**：`Modes.get` 每次运行现读现解析；`Modes.parse` 校验 `tool-call-limit`（仅 `per-run` / `per-message`）、`tools` 工具集与 `subagents` 存在性，`BaseAgent` 装配时校验 `allow-tools` 与 `plugins`（错误直接抛 `IllegalArgumentException`，不回退内置文件）。
- **单向 Subagent 树与深度上限**：Session 为第 0 层，Job 线程与一级 Subagent 为第 1 层，`SubagentExecutor.MAX_DEPTH = 2`（达到第 2 层时 `allowed` 为空，不再提供 `delegate`）；仅能委托父 Mode `subagents:` 声明的子 Mode。
- **Job 强绑定与结果隔离**：`NEEDS_JOB`（`resume-match`、`portal-check`、`interview-prep`、`reflect`）未提供 `job` 时拒绝起跑；子运行对话存入 `projects/<p>/subruns/<id>.json`（`SubRunStore`），不进父运行对话，`forParent` 仅返回最多 `MAX_RESULT`（3,000 字）结果。
- **子运行清理与无用户交互**：子运行 `RunControl` 不传 `inbox`（不可问用户），`stop` 跟随父运行；通过 `OpenCodeSession.call("jobapply-" + id, ...)` 调用模型；`finally` 块必然调用 `services.browser().release(owner)` 关闭其开出的标签页。
- **Playbook 初始化与浏览器重连**：每次 `BaseAgent.run` 开始时先执行 `new PlaybookSeeder(services.layout(), services.clock()).seed()`，若 `services.browser() != null` 则调用 `retryOnNextUse()` 预留重连机会。
- **Skill 目录范围过滤**：`Mode.SkillScope`（`groups`、`excludeGroups`、`exclude`）仅控制上下文列出的 skill 目录，`read_skill` 仍可按名读取任意可用 skill。

## 验证命令

在 `backend/` 目录下运行：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
