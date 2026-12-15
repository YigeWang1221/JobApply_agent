# `jobapply.agents`

## 模块职责

负责 Base Agent 的外置 `Mode` 加载与装配，以及受限深度的单向 Subagent 任务委托执行。所有运行场景（Session、投递段、后续段及各类子任务）均通过替换 `Mode` 配置复用同一 `AgentLoopEngine` 循环。

## 文件 / 子包地图

| 文件 | 职责与核心内容 |
| --- | --- |
| `Mode.java` | 不可变 `Mode` record（系统提示词、工具集、`allowTools`、插件列表、子 Mode、`dropReplyWhenStopped`、`toolCallLimit`、`limitNote`、`SkillScope`、`needsJob`、`templates`）；`template(key, vars)` 取模板并替换 `{名字}` |
| `Modes.java` | 从 `storage/modes/<name>.md`（优先）或 classpath `modes/<name>.md` 解析 Mode；提供 `get`；storage 里的文件缺 `needs-job` / `templates` 某段时用内置同名 Mode 的 |
| `AgentLauncher.java` | P-003：起一次 Agent 运行的唯一入口（Job 线程、Session、查状态）：每次运行取当前主模型、启动时（或第一次运行前）补一次预置 skill（`PlaybookSeeder`）、给浏览器留一次重连 |
| `BaseAgent.java` | 按 `Mode` 从 `ToolRegistry` 装配 `ToolBox` 与 `PluginChain`，驱动 `AgentLoopEngine`；提供 `run`/`apply`/`session`/`desktop`/`followup`/`subagent`；`run` 统一带 OpenCode 对话 id |
| `SubagentExecutor.java` | Depth=2 单向 Subagent 树执行器：`bind` 提供 `delegate` 能力，`run` 隔离上下文与浏览器标签页并持久化 `SubRun` |
| `resources/modes/apply.md` | 申请工作台唯一投递提示主干（驱动无关；当前驱动的简短操作指引由 `JobPagePlugin` 动态注入） |
| `resources/modes/session.md` | Session 对话主干（调研、候选池、简历匹配、开工作台；开启本机操作时由 `DesktopPlugin` 叠加桌面工具与指引） |
| `package-info.java` | 包说明（C030 Base Agent 装配） |

## 核心对外接口 / 入口

- `Modes.get(StorageLayout layout, String name)`：加载指定 Mode（Job 线程按 `job.md` 的阶段调 `apply` 或 `followup`）。
- `AgentLauncher(Supplier<ChatModel> model, IntSupplier contextWindow, AgentServices services)`：`apply(AgentRun, RunControl, Consumer<AgentRun>)`、`followup(project, job, session, history, control, appended)`、`session(project, session, history, control, appended)`、`subagent(modeName, project, session, job, parentRunId, depth, task, control)`、`mode(name)`（读 Mode 取模板）、`requireModel()`、`services()`。调用方不再自己建 `AgentServices` / `BaseAgent` / `OpenCodeSession` 包装。
- `Modes` 内置常量：`SESSION`、`DESKTOP`、`APPLY`、`FOLLOWUP`、`WEB_RESEARCH`、`REFLECT`、`PORTAL_CHECK`、`RESUME_MATCH`、`INTERVIEW_PREP`。
- `BaseAgent.run(Mode, RunContext, List<AgentRun.Turn>, RunControl, Consumer<AgentRun.Turn>)`：通用运行入口；场景快捷入口为 `apply(...)`、`session(...)`、`desktop(...)`、`followup(...)`、`subagent(...)`。
- `BaseAgent.plugins` 支持的插件名：`application-state`、`job-page`、`page-elision`、`loop-reminder`、`old-results`、`session-attachments`、`research-context`、`followup-context`、`compaction`（Session 或申请工作台，须排最后；摘要提示词取 Mode 的 `templates.compaction`；窗口由 `BaseAgent(model, services, contextWindow)` 传入，2 参构造按模型名取默认值）。旧名 `conversation-ending` / `limit-note` / `ending` 认得但跳过（收尾已自动接上）。
- 除 Mode 声明的插件外，`BaseAgent.plugins` 总在链尾自动追加 `EndingPlugin`（P-003 收尾合一：有 `application-state` → `STATE`，子运行 → `HAND_BACK`，其余 → `REPLY`）和 `UsagePlugin`（P-002 用量，接口格式按主模型类型判断：`AnthropicChatModel` → anthropic、`ChatGptResponsesChatModel` → chatgpt、其余 → openai；申请工作台另由它回调 `Workbench.modelCalled` 计数）。
- `SubagentExecutor.tabOwner(String subRunId)`：生成子运行独立的标签页所有者标识 `sub:<subRunId>`。
- `SubagentExecutor.Frame(String runId, int depth, boolean subagent)`：记录在 `RunContext` 中的调用树层级节点（Session 为 0，Job 线程为 1；`subagent` 标出子运行）。

## 关键不变量与注意事项

- **投递模式选择（P-005）**。`AgentLauncher.mode` 与 `BaseAgent.apply` 均统一加载单份 `apply.md`，不再维护两份拷贝；`JobPagePlugin.context` 按当前是否启用 Computer Use 动态向系统提示追加简短驱动指引。开关只影响 Chrome 投递，不改变 Session 本机操作的入口。
- **本机操作（P-005）**。`AgentLauncher.desktop(project, session, history, control, appended)` 返回 `LoopEnd`，由 `AgentLauncher` 上的实例级 `ReentrantLock` 保证本机前台输入独占（争用时以 `Ending.Waiting` 交还控制，不再使用 `BaseAgent` 静态全局锁）。底层仍复用统一的 `session` Mode（完整保留简历、候选池、调研与记忆工具），仅以插件形式叠加 `desktop` 工具集与 `DesktopPlugin`（负责附件加载与桌面操作指引）。
- **Mode 不缓存且严格校验**：`Modes.get` 每次运行现读现解析；`Modes.parse` 校验 `tool-call-limit`（仅 `per-run` / `per-message`）、`tools` 工具集与 `subagents` 存在性，`BaseAgent` 装配时校验 `allow-tools` 与 `plugins`（错误直接抛 `IllegalArgumentException`，不回退内置文件）。
- **单向 Subagent 树与深度上限**：Session 为第 0 层，Job 线程与一级 Subagent 为第 1 层，`SubagentExecutor.MAX_DEPTH = 2`（达到第 2 层时 `allowed` 为空，不再提供 `delegate`）；仅能委托父 Mode `subagents:` 声明的子 Mode。
- **Job 强绑定与结果隔离**：Mode frontmatter `needs-job: true`（内置的 `resume-match`、`portal-check`、`interview-prep`、`reflect`）未提供 `job` 时拒绝起跑；子运行对话存入 `projects/<p>/subruns/<id>.json`（`SubRunStore`），不进父运行对话，`forParent` 仅返回最多 `MAX_RESULT`（3,000 字）结果。
- **子运行清理与无用户交互**：子运行 `RunControl` 不传 `inbox`（不可问用户），`stop` 跟随父运行；OpenCode 对话 id 由 `BaseAgent.run` 统一带上（`jobapply-<mode>-<运行 id>`）；`finally` 块必然调用 `services.browser().release(owner)` 关闭其开出的标签页。
- **Playbook 初始化与浏览器重连**：`AgentLauncher` 只执行一次 `PlaybookSeeder.seed()`：建 launcher（应用启动）时 storage 根目录已存在就当场补，否则（还没选数据位置）等第一次运行前补，每次运行前若 `services.browser() != null` 则调用 `retryOnNextUse()` 预留重连机会。
- **业务文字在 Mode 里**：开场白（`apply` 的 `templates.opening-chosen` / `opening-skipped` / `opening-resume-first`）、查状态任务（`portal-check` 的 `templates.task`）、压缩摘要提示词（`templates.compaction`）都写在 `resources/modes/*.md` 的 frontmatter；用户 storage 里的旧 Mode 缺这些段时用内置的。
- **Skill 目录范围过滤**：`Mode.SkillScope`（`groups`、`excludeGroups`、`exclude`）仅控制上下文列出的 skill 目录，`read_skill` 仍可按名读取任意可用 skill。

## 验证命令

在 `backend/` 目录下运行：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
