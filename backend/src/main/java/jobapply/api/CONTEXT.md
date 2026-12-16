# jobapply.api

## 模块职责

提供本地 Web 前端所需的 HTTP/SSE REST 接口（无独立 DTO 映射层，直接由 Controller 与 `Views` 组合只读视图与请求记录），同时负责同源与写接口内容类型防护（`LocalRequestGuard`）及全局异常到标准错误 JSON 的映射（`ApiErrors`）。

## 文件 / 子包地图

| 文件 | 职责 |
| --- | --- |
| `LocalRequestGuard.java` | `OncePerRequestFilter` 请求守卫：校验 `Origin` 白名单并限制写请求须为 JSON（上传除外） |
| `ApiErrors.java` | `@RestControllerAdvice` 全局异常处理，统一映射为 `{"error": "<原因>"}` 与对应 HTTP 状态码 |
| `Views.java` | 只读视图组装器，构建 `JobView`（核心键经 `Job` 的强类型访问读取，查官网直接出 `PortalState.Check` / `PortalState.Proposal`）、`RoundView` 及折叠对话消息流：Agent 消息只出 `steps`（P-003 D 删了旧 `tools` 双轨），回报 / 结束说明按 `AgentRun.Turn.kind` 显示（不解码中文前缀）；P-002：Session 消息在压缩断点处插一条 `kind: "compaction"`，`text` 为摘要 |
| `ProjectController.java` | `/api/projects`、`/api/jobs`：Project 列表/创建/更新/软删除、全局 Job 列表、新建 Session（201） |
| `SessionController.java` | `/api/sessions/{id}`：读写对话、发消息（202 后台跑；`queue: true` 运行中排队，`desktop: true` 选择本机操作）、`DELETE /queued/{index}` 取消排队、视图带 `queued` 与上下文占用 `context`（`{tokens, window, parts}`）、附件上传/读取、调研重生成与停止 |
| `ApplicationController.java` | `/api/jobs/{jobId}`：投递段启动/状态/回复（202；`queue: true` 排队，`DELETE /application/queued/{index}` 取消，状态带 `queued`、`usage.context/window/parts`，P-004）、附件、停止、填写报告与工作区清理 |
| `FollowupController.java` | `/api/jobs/{id}/followup`：投递后「后续」段对话、发消息（202；`queue` 排队、`DELETE /queued/{index}` 取消、视图带 `queued`，P-004）、附件、单岗查状态与停止 |
| `JobController.java` | `/api/jobs/{id}`：Job 详情、候选池 `PATCH /lead`、手动标记已投/未投、结果记录、重开与轮次复盘读取 |
| `EventController.java` | `GET /api/events` SSE 实时事件流（支持 `session`/`job` 过滤、`Last-Event-ID` 补发与 25 秒心跳） |
| `SubRunController.java` | `/api/sessions/{id}/subruns`、`/api/jobs/{id}/subruns`、`/api/projects/{project}/subruns/{subId}` 子运行查询 |
| `StatusCheckController.java` | `/api/status-checks`（读进度 / 开始 / `stop`）、`POST /api/status-checks/{jobId}/show`（把用户的 Chrome 切到要处理的门户页，浏览器出错 503）、`/api/status-proposals/{approve,reject}` 官网状态建议核准/驳回；进度变化经 `/api/events` 的 `statusChecks` 事件推送（P-003 C） |
| `LeadGroupController.java` | `POST /api/lead-groups` 候选池公司名与地点归并（失败仍返回 200 并附 `error`） |
| `BrowserController.java`、`BrowserTabsController.java` | `/api/browser` 连接状态与重连、`/api/browser/tabs` 标签页列表及工作台转交标签页 |
| `ComputerUseSettingsController.java` | `GET/PUT /api/settings/computer-use`（`{enabled: boolean}`），关闭时使用 Playwright MCP，开启后投递直连 Chrome。投递或浏览器操作进行中切换返回 409，保留原设置 |
| `AssetController.java`、`SourceController.java`、`ImportRunController.java` | `/api/assets` 原件上传/备注/删除、`/api/sources` 来源登记与目录浏览、`/api/import-runs` 估算/整理/决策 |
| `ProfileController.java` | `/api/profile` 事实分组浏览、项目卡中英修改与画像生成/确认 |
| `ModelSettingsController.java`、`PersonalSettingsController.java` | `/api/settings/models`（提供方/Key/测试/用途/ChatGPT SIWC 登录）、`/api/settings/personal`（C 级敏感信息） |
| `WorkerSettingsController.java`、`CheckSettingsController.java`、`ToolCallSettingsController.java`、`CompactionSettingsController.java` | 申请并发数、查状态间隔天数（全局与 Project 覆盖）、工具调用上限设置；自动压缩阈值 `GET/PUT /api/settings/compaction`（`{threshold, defaultThreshold}`，P-004 T04） |
| `WebSearchSettingsController.java` | 设置「Web Search」（P-004 T05）：`GET/PUT /api/settings/web-search`（`{provider, providers, keys:[{id, keySet, stored, env}]}`，provider 不认识 400）、`PUT /keys/{id}`（`{key}`，写 `.env`）、`DELETE /keys/{id}`；只回是否已填，不回显 key |
| `UsageController.java` | `GET /api/usage?range=all|30d|7d` 设置页「用量」聚合（总览 KPI、按日、按模型；只有 Token 与缓存命中率，不计价；range 不合法 400） |
| `SkillController.java` | `/api/skills`（P-002）：列出 skill、`POST /import`（本机目录）与 `POST /import/zip`（multipart）导入、`PATCH /{name}` 启停、`DELETE /{name}` 软删进回收站 |
| `AppStorageController.java`、`RagController.java`、`package-info.java` | `/api/app/storage` 数据目录检查与迁移配置、`/api/rag` 本地嵌入模型状态与下载触发、包说明 |

## 核心对外接口 / 入口

- 实时事件流：`EventController.events`（`GET /api/events`）消费 `RuntimeEvents`，支持 `reset`/`caught_up` 对齐与断线重连；`delta` 事件（`{session, job, kind, text}`，P002-T03）不带 SSE id，浏览器的 `Last-Event-ID` 停在上一条真事件上。
- 长任务异步入口：`SessionController`、`ApplicationController`、`FollowupController`、`ImportRunController` 的触发写接口立即返回 `202 Accepted`，前端通过 `GET /api/events` 或轮询 `GET` 获取进度。
- 本机操作（P-005）：Session 视图 `desktopAvailable` 标识 macOS 外壳可用，`desktop` 反映最近一次选择，`desktopPaused` 标识正在交回控制或等待用户继续。沿用 `POST /stop` 接管，以 `desktop: true` 发非排队消息继续。运行中切换模式、暂停队列未清时切到调研、对桌面执行 `regenerate` 均返回 409。桌面和 Chrome 视觉工具的过程摘要只取动作名。
- 系统配置与状态：`ModelSettingsController`、`PersonalSettingsController`、`AppStorageController`、`BrowserController`、`ProjectController`。

## 关键不变量与注意事项

- **本地请求守卫（`LocalRequestGuard`）**：带 `Origin` 头时仅放行 `ApiProperties.allowedOrigins()`（无 `Origin` 如 `curl` 直接放行），否则返回 `403`；除 `GET/HEAD/OPTIONS` 外写请求必须为 `application/json`，仅 `POST /api/assets` 与 `/api/jobs/*/application|followup/attachments`、`/api/sessions/*/attachments`、`/api/skills/import/zip` 允许 `multipart/form-data`，否则返回 `415`。
- **绝不泄漏密钥与 C 级真值**：`ModelSettingsController` 仅返回 `keySet` 与末四位；`PersonalSettingsController` 仅返回键的「已设置/未设置」状态；`ApiErrors` 对未捕获或业务异常统一返回 `{"error": ...}` 且不泄露密钥。
- **并发与生命周期冲突**：线程运行中或浏览器被占用时相关启动/切换请求返回 `409 Conflict`；`AppStorageController.save` 仅写入 `app.yaml` 并要求重启生效，不热切换也不搬迁旧数据。

## 验证命令

在 `backend/` 目录执行：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
