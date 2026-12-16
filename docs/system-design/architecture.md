# JobApply 文件架构

状态：**已确认**（2026-10-22；2026-11-25 按 C030 目标演进对齐）。

Spring Boot 在 `backend/`。图中的 `backend/` 子目录是包，物理路径为 `backend/src/main/java/jobapply/...`。

## 目录树

```text
JobApply_Agent/
├── backend/                    # Spring Boot
│   ├── config/                 # 系统、模型与运行配置
│   ├── agents/                 # 外置 Mode 规格与角色装配
│   ├── harness/                # 单 Base Agent 运行时
│   │   ├── runtime/            # AgentLoopEngine、ToolRegistry、EventBus
│   │   ├── plugins/            # PluginChain、6 个 Capability Plugins、SegmentBoundaryPlugin
│   │   ├── context/            # 上下文构建与裁剪
│   │   └── policies/           # 硬提交词与 C 级占位符策略
│   ├── workflow/               # 统一工作流：SessionService、JobThreadService、SubagentExecutor、Worker 池与台账
│   ├── memory/                 # 资料、Skill、站点与公司记忆、本地 RAG 检索
│   ├── tools/                  # Agent 工具、Chrome 驱动与原生窗口连接
│   ├── domain/                 # 业务数据结构
│   ├── persistence/            # 文件持久化（Markdown / YAML frontmatter / JSONL）
│   └── api/                    # 本地 Web / SSE API
├── frontend/                   # 前端：React + Vite + TypeScript
├── appbuild/                   # 桌面打包与 macOS 原生窗口操作
├── storage/                    # 数据与产物（隐私数据不进 Git）
└── docs/
```

## 目录与模块

| 路径 | 模块 | 职责 |
| --- | --- | --- |
| `backend/config` | 系统配置 | 系统、模型与运行配置 |
| `backend/agents` | Mode & 装配 | 声明式 `resources/modes/*.md` 解析与上下文装配 |
| `backend/harness` | Base Agent Harness | 统一单个 `AgentLoopEngine` + `ToolRegistry` + `PluginChain` + `EventBus`。`plugins/` 承载 `WebSearch`、`BrowserRead`、`BrowserFill`（内嵌硬提交守卫与 `{KEY}` 占位符替换/遮值）、`ApplicationState`、`Tracking`、`Memory` 与 `SegmentBoundaryPlugin` |
| `backend/workflow` | Workflow | 统一工作流：`SessionService`（Session 对话）、`JobThreadService`（单 Job Thread 上经 `SegmentBoundary` 切换 `apply` / `followup` Mode）、`SubagentExecutor`（Depth=2/3 单向 Subagent 树与 `subruns/<subId>.json`）、Worker 池（并发 + 排队） |
| `backend/memory` | Memory | 个人资料四层记忆、Skill、站点/公司记录、本地 ONNX 经验检索（`cache/rag/`） |
| `backend/tools` | Tool Gateway | 注册与分发工具。Chrome 默认使用 Playwright MCP，开启 Computer Use 后统一改用 Java 直连 CDP，只有投递段装配 `computer_use`。Session 的 `desktop` 经私有 Unix 域套接字请求 macOS 外壳操作原生窗口 |
| `backend/domain` | 领域结构 | Project、Session、Job、Round、Fact、PrepState（5 态）等业务数据结构 |
| `backend/persistence` + `storage/` | Persistence | 统一读写 `storage/` 下的 Markdown / YAML frontmatter / JSONL（含 Job 线程两段 `runs/<job-id>.json`、`jobs/<job-id>/followup/` 与 `subruns/<subId>.json`）；启动时一次性存储迁移（`StorageMigration`） |
| `backend/api` | 对外接口 | 仅监听 `127.0.0.1` 的 REST 与 SSE（`/api/events`）接口 |
| `frontend/` | 前端 | React + Vite + TypeScript；开发时通过 Vite 代理 `/api`，打包后由 Spring Boot 提供静态资源 |
| `appbuild/macos/JobApply/` | macOS 外壳 | Swift 启动后端并承载工作区，定位原生窗口、采集画面与辅助功能信息、执行输入和停止接管。详见[运行时设计](agent_runtime.md#本机与标签页观察p-005) |

## 领域对象与存储演进

`domain` 涵盖 Project、Session、Job（`phase` + `PrepState` + `rounds`）、Fact（带作用域与来源）、Company 额度。所有状态的单一事实来源均是 `storage/` 下的 Markdown / YAML frontmatter 与 JSONL 文件；`storage/` 不做版本控制，查询与经验检索由文件直读与 `cache/rag/` 本地向量检索承载。存储格式见 [memory.md](memory.md)「存储格式」。

**Job 线程是两个 workspace，不合并存储（P-003 用户确认）**：界面上投递段和后续段显示在同一个工作台里，存储仍是两处，由 `JobThreadStore` 管理，现在在哪一段只看 `job.md` 的 `phase`：

| 段 | 存储 | 内容 |
| --- | --- | --- |
| 投递段（`apply` Mode） | `storage/runs/<job-id>.json`（`AgentRun`）；附件 `uploads/<job-id>/attachments/` | 一次申请的运行状态、对话（`conversation`）、申请状态 `state`、`lastPage`、用量 |
| 后续段（`followup` Mode） | `projects/<p>/jobs/<job-id>/followup/transcript.jsonl` + `followup.md`；附件 `followup/attachments/` | 后续对话（格式同 Session 的 `transcript.jsonl`）、上一次运行的状态和错误 |

两段附件互为后备。对话里的一条（`AgentRun.Turn`）带 `kind`：`report`（申请线程回报）/ `status`（一次运行的结束说明），界面按 `kind` 显示；发给模型的 note 仍以原来的中文前缀开头。

**`job.md` 核心键强类型（P-003 D）**：`Job.extra()` 里的核心键经 `domain` 的值对象读写——`CheckSchedule`（`applied_at` / `last_checked_at` / `next_check_at` / `next_check_pinned`）、`Closure`（`outcome_reason` / `closed_at` / `reopen_to`）、`PortalState`（`portal_check` / `status_proposal` / `portal_stage`）、`LeadNotes`（`verified` / `official_url` / `lead_note`）、`ResumeChoice`（`resume_choice`）、`Rounds`（`rounds` / `next_event`）；落盘键名与结构不变，手工键原样保留。

**派生文件异步生成**：`JobLedger` 写完 `job.md` 和事件后只登记变化，`session.md` 的 tags / jobs 与 `tracker/*`、`jobs-index.md`、`exports/applications.csv`、复盘汇总由 `DerivedFiles` 在 `StorageLock.WRITES` 锁外去抖（约 300 ms）异步生成，最后写文件时才进锁。

**一次性存储迁移**：应用启动时（选好数据位置以后）`StorageMigration` 把旧格式改成新格式（C019 前的 `plan` → `state.steps`、note 前缀 → `kind`、没有状态的工具结果补状态、没有 `lastPage` 的已投递提示补 `showsSubmitted`、只有 Markdown 的填写报告生成 `fill-report.json`），幂等，改前把原文件备份进 `storage/.migrations/<时间>/`；读的代码里不再留兜底分支。

**测试目录边界（2026-12-16 精简）**：`backend/src/test/` 仅保留守 `dev-limit.md` 与数据防损底线的精准测试（`SubmitGuard` / `BrowserToolPolicy` / `FieldClassGuard` / `SnapshotRedactor` / `PersonalPlaceholder` / `CdpConnection` / `ApplicationComputerUse` / `DesktopTools` / `DesktopSession` / `SkillScriptRunner` / `SkillLibrary` / `DeleteSessionProject` / `EnvFile` / `ChatGptTokenStore` / `ChatGptIdToken` / `StateValue` / 启动零副作用），不维护假浏览器/假服务端仿真器、假表单夹具、手动测试脚本或 CRUD 样板单测。
