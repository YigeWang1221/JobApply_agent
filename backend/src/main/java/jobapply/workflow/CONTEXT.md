# `jobapply.workflow`

## 模块职责

编排对话与申请工作流：管理 `SessionRunner` 对话线程、`JobThreadService` 统一 Job 线程（贯通投递段与后续段）、`StatusCheckBatch` 官网状态批量核查，以及面向前端 SSE 的 `RuntimeEvents` 事件流与运行限额配置。

## 文件 / 子包地图

| 文件 | 职责与核心内容 |
| --- | --- |
| `RunTable.java` | 进程内运行态（P-003 C）：每个运行对象一条 `Run` 记录（类别 `lane`、排队/在跑、网站、`payload`、停止、丢弃、插话、`releaseWhenDone` / `deleteWhenDone`、收尾补写的 `notes`、P-004 排队消息 `queue`：`enqueue` / `queued` / `unqueue` / 收尾 `drain` 先插话后排队），按站限流 `dispatch`、按实例收尾 `finish`、运行线程池 |
| `JobThreadService.java` | 统一 Job 线程调度：按 `phase` 分派 `apply`/`followup` 两种执行单元、Worker 与同站并发配额、队列、插话、附件暂存与台账收尾（收尾统一走 `retire`） |
| `SessionRunner.java` | Session 对话入口：新建、按消息选择调研或本机操作、插话、调研重新生成（`regenerate`）、停止与桌面接管、删除 Session/Project 与接收申请回报 |
| `StatusCheckBatch.java` | 单个与批量查官网状态：排队与同站并发（共用 `RunTable.dispatch`）、调度 `portal-check` Subagent、批准/驳回状态建议、批末为异常门户开页、要用户处理的门户 `attention` 与切页 `show`、推 `statusChecks` 事件 |
| `RuntimeEvents.java` | 应用级内存环形事件日志（`BUFFER = 2_000`）与 SSE 订阅/补发（`Last-Event-ID`），追踪 `Activity` 与 `InFlight`；流式增量 `delta`（P002-T03）只推给在线订阅，不进缓冲、不占序号；全局 `statusChecks` 事件（P-003 C）带批量查状态的完整进度 |
| `ToolCallLimits.java` | 读写 `settings/tool-calls.yaml`，提供全局共享的 `perRun` / `perMessage` 工具调用上限（0 表示不限） |
| `ApplicationStatus.java` | 申请线程对外 HTTP 状态 DTO record（含嵌套 `Attachment` record） |
| `ApplicationException.java` | 请求拒绝异常基类及 `NotFound`、`Conflict`、`BadRequest` 子类 |
| `package-info.java` | 包说明（申请线程职责边界） |

## 核心对外接口 / 入口

- `SessionRunner`：`create`、`send`（第 4 参 `queue`，第 5 参 `desktop` 默认 false）、`desktop`、`desktopPaused`、`queued`、`unqueue`、`regenerate`、`stop`、`delete`、`deleteProject`、`status`、`inserted`、`attachments`、`rename`。
- `JobThreadService`：`start`、`reply`、`stop`、`closeTabs`、`discard`、`status`、`followupStatus`、`followupTurns`、`followupQueued`、`unqueue`（P-004；`Reply.queue` 选排队）、`concurrency`、`setConcurrency`、`portalCheck`、`whileIdle`。
- `StatusCheckBatch`：`check`、`checkMany`、`stopChecks`、`checks`、`checkingOf`、`show`、`approve`、`reject`。
- `RuntimeEvents`：`subscribe`、`changed`、`subrun`、`browser`、`statusChecks`（包内）、按 session/job/followup 查询 `Activity` 与 `InFlight`。

## 关键不变量与注意事项

- **经 `AgentLauncher` 起运行（P-003）**：`JobThreadService`（投递段、后续段、查状态共用一份 `AgentServices`）与 `SessionRunner` 各持有一个 `agents.AgentLauncher`，不再自己拼 `AgentServices` / `BaseAgent` / `OpenCodeSession`；开场白取 `apply` Mode 的 `templates.opening-*`（先排简历时 `AgentRun.start(..., resumeFirst=true)`），查状态任务取 `portal-check` Mode 的 `templates.task`。
- **Phase 决定 Mode 与内存态判活**：`JobThreadService` 只依据 `job.md` 的 `phase`（`JobStatus#applySegment` / `followupOpen`）选择 `apply` 或 `followup`；`running` / `queued` 仅以内存运行表（`RunTable`）为准，文件记录 `running` 而内存无记录时对外返回 `interrupted`。
- **运行态只有一份（P-003 C）**：三个服务各一张 `RunTable`，只在持有者的实例锁里增删查；循环线程查停止 / 丢弃（`volatile`）和取插话（记录自己的锁）不拿服务锁。一次运行收尾只认自己那条记录：`discard` 把记录标成丢弃并马上移出（在跑的名额立刻放给排队的下一个），旧线程停下时不再写运行记录、对话、状态；`workFollowup` 开始前也先查丢弃。
- **并发配额与锁顺序**：投递段同时最多 `workerLimit`（上限 `MAX_WORKERS = 6`）、同站点最多 `perSiteLimit`（持久化于 `settings/workers.yaml`），后续段不占配额；`StatusCheckBatch` 共用同套限流数值与 `RunTable.dispatch` 但独立计数；锁顺序严格遵守先 `StatusCheckBatch`（或 `SessionRunner`）再 `JobThreadService`。
- **插话 vs 排队（P-004）**：循环只用 `Run#take` 取收件箱；排队的消息循环看不到，收尾时 `drain()` 和剩下的插话一起交给 `resumeWithInserted` / `continueWithInserted` 开下一次运行。不改 `AgentLoopEngine`。
- **桌面接管（P-005）**：显式选择本机操作时，用户消息 `kind=desktop`，同一次运行沿用该模式。停止、需用户处理、异常或达到上限时，未读插话写回对话，排队消息留在内存 `pausedQueues`，可取消。只有明确发消息才恢复，`Run#takeWhileRunning` 防止旧循环取走停止后新发的指示。恢复这一轮正常结束后才发原队列。重启不恢复内存队列，保留用户消息上的模式，不将桌面动作按调研的「重新生成」重放。
- **上下文占用（P-004）**：Session 运行用 `events.observer(...).withContext(...)` 把每次调模型的上下文 token / 窗口写进 `session.md`（`SessionRepository.writeContext`）；投递段由 `Workbench.contextUsed` 记进 `AgentRun.Usage.context/window`。T04：带按类别明细（`ContextUse.parts`，Session 写 `session.md` 的 `context_parts`、投递段写 `AgentRun.Usage.parts`）；Session 每次写完发一次 `changed`，投递段每次调模型后马上 `saveProgress`（经进度回调存盘并发 `changed`），子任务等长工具期间界面也是最新的。
- **校验前置与 C 级硬拒绝**：所有抛出 `ApplicationException` 的请求均在写盘或改状态前拒绝；`applyReply` 拒绝回答 `fieldClass == "C"` 的问题；投递段运行中插话（`RunTable.Run#say`）只接收纯文本消息。
- **`delta` 不可补发**：`LoopObserver.delta` → `publishTransient(DELTA, …)`，事件 `seq = 0`、不进环形缓冲、不更新 Session↔Job 关联；重连不补发，整段回复以落盘记录和 `step` / `message` / `status` 为准。
- **异步事件投递**：`RuntimeEvents` 通过虚拟线程 `delivery` 在锁外顺序推送，单个连接积压满 `BUFFER` 条时主动取消订阅并触发 `dropped` 回调以防阻塞业务写盘与循环。

## 验证命令

在 `backend/` 目录下运行：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean verify
```
