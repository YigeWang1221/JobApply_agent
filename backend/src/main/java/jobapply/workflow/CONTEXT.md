# `jobapply.workflow`

## 模块职责

编排对话与申请工作流：管理 `SessionRunner` 对话线程、`JobThreadService` 统一 Job 线程（贯通投递段与后续段）、`StatusCheckBatch` 官网状态批量核查，以及面向前端 SSE 的 `RuntimeEvents` 事件流与运行限额配置。

## 文件 / 子包地图

| 文件 | 职责与核心内容 |
| --- | --- |
| `JobThreadService.java` | 统一 Job 线程调度：按 `phase` 分派 `apply`/`followup`、Worker 池与同站并发配额、队列、插话 `Inbox`、附件暂存与台账收尾 |
| `SessionRunner.java` | Session 对话入口：新建、发消息、运行中插话、重新生成（`regenerate`）、停止、删除 Session/Project 与接收申请回报 |
| `StatusCheckBatch.java` | 单个与批量查官网状态：独立排队与同站并发控制、调度 `portal-check` Subagent、批准/驳回状态建议、批末自动为异常门户开页 |
| `RuntimeEvents.java` | 应用级内存环形事件日志（`BUFFER = 2_000`）与 SSE 订阅/补发（`Last-Event-ID`），追踪 `Activity` 与 `InFlight`；流式增量 `delta`（P002-T03）只推给在线订阅，不进缓冲、不占序号 |
| `ToolCallLimits.java` | 读写 `settings/tool-calls.yaml`，提供全局共享的 `perRun` / `perMessage` 工具调用上限（0 表示不限） |
| `ApplicationStatus.java` | 申请线程对外 HTTP 状态 DTO record（含嵌套 `Attachment` record） |
| `ApplicationException.java` | 请求拒绝异常基类及 `NotFound`、`Conflict`、`BadRequest` 子类 |
| `package-info.java` | 包说明（申请线程职责边界） |

## 核心对外接口 / 入口

- `SessionRunner`：`create`、`send`、`regenerate`、`stop`、`delete`、`deleteProject`、`status`、`inserted`、`attachments`、`rename`。
- `JobThreadService`：`start`、`reply`、`stop`、`closeTabs`、`discard`、`status`、`followupStatus`、`followupTurns`、`concurrency`、`setConcurrency`、`portalCheck`、`whileIdle`。
- `StatusCheckBatch`：`check`、`checkMany`、`stopChecks`、`checks`、`checkingOf`、`approve`、`reject`。
- `RuntimeEvents`：`subscribe`、`changed`、`subrun`、`browser`、按 session/job/followup 查询 `Activity` 与 `InFlight`。

## 关键不变量与注意事项

- **经 `AgentLauncher` 起运行（P-003）**：`JobThreadService`（投递段、后续段、查状态共用一份 `AgentServices`）与 `SessionRunner` 各持有一个 `agents.AgentLauncher`，不再自己拼 `AgentServices` / `BaseAgent` / `OpenCodeSession`；开场白取 `apply` Mode 的 `templates.opening-*`（先排简历时 `AgentRun.start(..., resumeFirst=true)`），查状态任务取 `portal-check` Mode 的 `templates.task`。
- **Phase 决定 Mode 与内存态判活**：`JobThreadService` 只依据 `job.md` 的 `phase`（`JobStatus#applySegment` / `followupOpen`）选择 `apply` 或 `followup`；`running` / `queued` 仅以内存运行表为准，文件记录 `running` 而内存无记录时对外返回 `interrupted`。
- **并发配额与锁顺序**：投递段同时最多 `workerLimit`（上限 `MAX_WORKERS = 6`）、同站点最多 `perSiteLimit`（持久化于 `settings/workers.yaml`），后续段不占配额；`StatusCheckBatch` 共用同套限流数值但独立计数；锁顺序严格遵守先 `StatusCheckBatch`（或 `SessionRunner`）再 `JobThreadService`。
- **校验前置与 C 级硬拒绝**：所有抛出 `ApplicationException` 的请求均在写盘或改状态前拒绝；`applyReply` 拒绝回答 `fieldClass == "C"` 的问题；投递段运行中 `Inbox` 插话只接收纯文本消息。
- **`delta` 不可补发**：`LoopObserver.delta` → `publishTransient(DELTA, …)`，事件 `seq = 0`、不进环形缓冲、不更新 Session↔Job 关联；重连不补发，整段回复以落盘记录和 `step` / `message` / `status` 为准。
- **异步事件投递**：`RuntimeEvents` 通过虚拟线程 `delivery` 在锁外顺序推送，单个连接积压满 `BUFFER` 条时主动取消订阅并触发 `dropped` 回调以防阻塞业务写盘与循环。

## 验证命令

在 `backend/` 目录下运行：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean verify
```
