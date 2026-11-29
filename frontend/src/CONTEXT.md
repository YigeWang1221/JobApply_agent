# frontend/src 模块地图

## 模块职责
JobApply 前端 React 19 + TypeScript 单页应用源码（共 79 个文件），承担 Project/Session/工作台对话、Dashboard 统计看板、模型与个人资料设置以及 macOS WKWebView 外壳桥接。

## 文件 / 子目录地图

| 路径 | 职责与核心导出 |
| --- | --- |
| `main.tsx` | 应用入口：初始化主题、`macapp` 样式标记与 `shell.onBack`，挂载 `<StorageGate><App /></StorageGate>` |
| `App.tsx` | 主框架 `App`、可折叠侧栏 `Sidebar` / `SidebarRail`、工作台状态圆点与路由内容切换 |
| `route.ts` | 无依赖 Hash 路由（`Route`、`parseRoute`、`go`、`replaceRoute`）与内存返回栈（`back`、`pruneStack`、`useCanGoBack`） |
| `api.ts` | 后端 REST 封装 `api`、`ApiError`、`errorText` 及全量接口类型定义（P-003 D：删了 `ToolStep` 与后端输出但前端不读的字段，Agent 消息只有 `steps`） |
| `shell.ts` | macOS 原生桥 `shell`（封装 `window.webkit.messageHandlers.jobapply` 与 `window.__jobapplyShell`） |
| `theme.ts` | 主题切换 `initTheme`、`applyTheme`、`useTheme`（`system` / `light` / `dark`，持久化于 `jobapply:theme`） |
| `status.tsx` | 三领域状态映射（`LEAD`/`PREP`/`PHASE`/`OUTCOME`/`APPLICATION`/`FOLLOWUP`）及共用组件 `JobState`、`CheckChip`、`SubmitConfirm`、`OutcomeDialog` |
| `toast.tsx` | 全局轻提示 `toast` 与 `<Toasts />` |
| `BrowserBanner.tsx` | 订阅全局 `browser` 事件展示断连/卡死提示条与手动重连 |
| `DeleteConfirm.tsx` / `DiscardWorkspace.tsx` | 删除 Project/Session（移入 `storage/.trash/`）与关闭/删除工作台确认框 |
| `RenameTitle.tsx` / `ResizeHandle.tsx` | 标题/侧栏行内改名组件；`ResizeHandle` / `ResizablePanel` 左右拖拽伸缩（`KEEP_MAIN = 400`） |
| `styles.css` | 样式入口：只按层叠顺序 `@import` 下面 `styles/` 的 12 份文件（顺序即覆盖关系，不要调换） |
| `styles/` (12 文件) | 按域拆分的样式（P-003 E）：`base.css`（暖纸/森林绿设计变量 `:root`、`:root[data-theme="dark"]` 与系统深色适配、元素重置）、`layout.css`（应用外框与侧栏）、`components.css`（面板、列表、chip、按钮与表单控件、工具类）、`chat.css`（对话）、`job.css`（申请工作台标题行与右栏）、`widgets.css`（轻提示、改名、侧栏行按钮、提交前确认卡）、`dashboard.css`、`usage.css`（设置页「用量」）、`chrome.css`（侧栏说明、浏览器状态条、确认框、拖拽手柄、「更多」菜单）、`outcome.css`（投递失败 / 不投了、时间线）、`settings.css`、`portal.css`（查状态） |
| `chat/` (13 文件) | 对话核心：`eventStream.ts`（SSE 单通道复用）、`useLiveUpdates.ts`、`process.ts`（`toTurns` 轮次折叠；过程只读后端 `steps`，状态由后端给）、`MessageList.tsx`、`ProcessBlock.tsx`、`SubRuns.tsx`、`Composer.tsx`、`Markdown.tsx`、`CopyButton.tsx`、`ChatSkeleton.tsx`、`icons.tsx`、`draft.ts`、`useAttachments.ts` |
| `dashboard/` (16 文件) | Dashboard 看板：`Dashboard.tsx`（`Tab`/`TabBar`/`TabBody`）、`metrics.ts`、`CheckBar.tsx`、`Kpis.tsx`、`Approvals.tsx`、`RecentSessions.tsx`、`Funnel.tsx`、`Weekly.tsx`、`Upcoming.tsx`、`FollowUps.tsx`、`Reviews.tsx`、`Board.tsx`、`Failures.tsx`、`Timeline.tsx`、`LeadPool.tsx`、`AppsTable.tsx` |
| `pages/` (17 文件) | 页面视图：`Global.tsx`（Project/Dashboard 合并页）、`SessionPage.tsx`、`JobPage.tsx`（申请工作台与后续段的主组件，子组件在 `pages/job/`）、`Settings.tsx`、`StorageLocation.tsx`（含 `StorageGate`）、`ModelSettings.tsx`、`WorkerSettings.tsx`、`ToolCallSettings.tsx`、`CheckSettings.tsx`、`UsageSettings.tsx`（P-002「用量」：概览 KPI + 日历热力图 / 模型堆叠柱 + 明细）、`PersonalSettings.tsx`、`RagSettings.tsx`、`SkillSettings.tsx`（P-002 Skill 导入/启停/删除卡片，挂在「运行」子页）、`Assets.tsx`、`Sources.tsx`、`ImportReview.tsx`、`Profile.tsx` |
| `pages/job/` (7 文件) | 申请工作台子组件（P-003 E 从 `JobPage.tsx` 拆出，逻辑不变）：`Fold.tsx`（右栏折叠块 `Fold`，开合记在 localStorage）、`Followup.tsx`（后续段 `FillSegment`、`PortalCheckBar` 查状态条、`checkSource`）、`PanelBlocks.tsx`（右栏 `StatusNote`、`Rounds`、`ResumeRank`、`HandTab`、`Events`）、`Progress.tsx`（进度：计划步骤与字段行）、`ReplyForm.tsx`（回复表单 `Questions`、`Files`、`SlotPicker`、`replyKey`、`mergeAttachments`）、`Report.tsx`（填写报告分节视图）、`shared.ts`（`WAITING`、`shortTime`、`describe`） |

## 核心对外接口 / 入口
- **页面路由（`route.ts`）**：`#/global[/<project>]`、`#/session/<id>`、`#/job/<id>`、`#/settings/<models|profile|usage>`（旧 `#/project/<id>` 兼容落入 `global`）。
- **数据与实时流**：REST 统一经 `api.ts` 调用 `/api/*`；SSE 经 `eventsUrl` + `subscribe` 连接 `/api/events`（全局、`?session=`、`?job=`），`useLiveUpdates` 将增量事件合并重读（250ms 去抖）并保留 30s 运行中保底轮询；`delta` 事件（P002-T03）不触发重读，拼进 `streaming` 流式段，由 `MessageList` 渲染成流式气泡 + `StreamingThinking` 思考折叠区。`statusChecks` 事件（P-003 C，只在全局流）带批量查状态的完整进度：`dashboard/CheckBar.tsx` 打开时读一次 `/api/status-checks`、之后只跟着它更新（重连 `caught_up` / `reset` 时再读），不轮询；条下面 `AttentionRow` 每份要处理的门户一行：「去 Chrome 里看」（`api.showStatusCheck`）、「重查」（`api.checkStatus`）。
- **原生外壳协议（`shell.ts`）**：调用 `pickFolder`、`restartBackend`、`reveal`、`startDrag`、`setTheme`，注册 `onBack` 响应 macOS 返回菜单与 `⌘[`。

## 关键不变量与注意事项
- **SPA 路由与内存返回栈**：`route.ts` 在内存维护上限 `MAX_STACK = 50` 的访问栈；切换 Dashboard 的 Project 使用 `replaceRoute` 仅替换栈顶；`App.tsx` 刷新侧栏后调 `pruneStack` 清除已删除对象，防止 `back()` 退回 404。
- **主题 Tokens 同步**：`styles/base.css` 通过 `:root[data-theme="dark"]` 与 `@media (prefers-color-scheme: dark)` 驱动全套颜色变量；`theme.ts` 变更模式时同时写 `data-theme` 并调 `shell.setTheme` 同步原生窗口外观。
- **SSE 作用域隔离**：`useLiveUpdates` 在 Session 页只认不带 `job` 的 `activity`，忽略它派生的申请线程进度；收到 `caught_up` 或 `reset`（后端重启）时清空临时 `activity` 并触发整页重读。
- **流式段无缝切换**：流式段收到这一页自己的 `activity` / `step` / `message` / `status` 或 `caught_up` / `reset` 时标记为已收完（settled），在随后那次重读返回、持久化消息进入视图的同一次渲染里移除；`restart` 增量丢弃未收完的段；`running` 变为 false 或换页时清空。Session 页只认不带 `job` 的增量。
- **写请求防护头**：`api.ts` 中非 `GET` 的 JSON 请求必须带 `Content-Type: application/json`（无请求体时发 `{}`），仅 `uploadFile` 使用 `FormData`。
- **上下文压缩分隔条（P-002）**：Session 消息里 `kind: "compaction"` 的消息由 `chat/process.ts` 的 `toTurns` 变成带 `compaction` 的独立 Turn，`MessageList` 渲染为可折叠的「已自动压缩早期上下文」分隔条（点开看摘要）；断点之上的原文照常显示、可往上翻。
- **三领域状态分离**：`status.tsx` 主标签永远显示申请生命周期（`phase` / `prepState` / `outcome`），`RunChip` 仅在运行中/等待/失败/中断时挂载；`SubmitConfirm` 仅在用户于 Chrome 手动提交后确认记为 `applied`。

## 验证命令
```bash
cd frontend && npm run build
```
