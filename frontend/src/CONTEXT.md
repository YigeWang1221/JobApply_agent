# frontend/src 模块地图

## 模块职责
JobApply 前端 React 19 + TypeScript 单页应用源码（共 84 个文件，不含本文件），承担 Project/Session/工作台对话、Dashboard 统计看板、模型与个人资料设置以及 macOS WKWebView 外壳桥接。

## 文件 / 子目录地图

| 路径 | 职责与核心导出 |
| --- | --- |
| `main.tsx` | 应用入口：初始化语言与主题、`macapp` 样式标记与 `shell.onBack`，挂载 `<StorageGate><App /></StorageGate>` |
| `App.tsx` | 主框架 `App`、可折叠侧栏 `Sidebar` / `SidebarRail`（P-007 T02：每个 Project 先显示 `SESSION_LIMIT` = 5 个 Session，`firstSessions` 另加当前打开的那个；列表在 `.sidelist` 里独立滚动）、工作台状态圆点与路由内容切换；路由在设置时主区与侧栏渲染 `pageBehindSettings()`，`<Settings>` 作为浮窗叠在上面 |
| `route.ts` | 无依赖 Hash 路由（`Route`、`parseRoute`、`go`、`replaceRoute`）与内存返回栈（`back`、`pruneStack`、`useCanGoBack`）；设置浮窗（P-004）：`pageBehindSettings`（浮窗下面显示的页）、`openSettings`、`closeSettings`（弹掉栈顶的设置页、回到打开前那页） |
| `api.ts` | 后端 REST 封装 `api`、`ApiError`、`errorText` 及全量接口类型定义（P-003 D：删了 `ToolStep` 与后端输出但前端不读的字段，Agent 消息只有 `steps`） |
| `shell.ts` | macOS 原生桥 `shell`（封装 `window.webkit.messageHandlers.jobapply` 与 `window.__jobapplyShell`） |
| `theme.ts` | 主题切换 `initTheme`、`applyTheme`、`useTheme`（`system` / `light` / `dark`，持久化于 `jobapply:theme`） |
| `i18n.ts` | 界面语言（P-007 T01）：`t`、`texts`、`plural`、`locale`、`getLang` / `setLang` / `useLang`、`initLang`（`zh` / `en`，持久化于 `jobapply:language`，默认中文）；用法见下面「界面文案」 |
| `status.tsx` | 三领域状态映射（`LEAD`/`PREP`/`PHASE`/`OUTCOME`/`APPLICATION`/`FOLLOWUP`）及共用组件 `JobState`、`CheckChip`、`SubmitConfirm`、`OutcomeDialog`；`stageKey` 是动态阶段的固定标识，筛选、分组、存储用它，不用会随语言变的 `stageText` |
| `toast.tsx` | 全局轻提示 `toast` 与 `<Toasts />` |
| `BrowserBanner.tsx` | 订阅全局 `browser` 事件展示断连/卡死提示条与手动重连 |
| `DeleteConfirm.tsx` / `DiscardWorkspace.tsx` | 删除 Project/Session（移入 `storage/.trash/`）与关闭/删除工作台确认框 |
| `RenameTitle.tsx` / `ResizeHandle.tsx` | 标题/侧栏行内改名组件；`ResizeHandle` / `ResizablePanel` 左右拖拽伸缩（`KEEP_MAIN = 400`） |
| `styles.css` | 样式入口：只按层叠顺序 `@import` 下面 `styles/` 的 12 份文件（顺序即覆盖关系，不要调换） |
| `styles/` (12 文件) | 按域拆分的样式（P-003 E）：`base.css`（暖纸/森林绿设计变量 `:root`、`:root[data-theme="dark"]` 与系统深色适配、元素重置）、`layout.css`（应用外框与侧栏）、`components.css`（面板、列表、chip、按钮与表单控件、工具类）、`chat.css`（对话）、`job.css`（申请工作台标题行与右栏）、`widgets.css`（轻提示、改名、侧栏行按钮、提交前确认卡）、`dashboard.css`、`usage.css`（设置页「用量」）、`chrome.css`（侧栏说明、浏览器状态条、确认框、拖拽手柄、「更多」菜单）、`outcome.css`（投递失败 / 不投了、时间线）、`settings.css`（含 P-004 设置浮窗 `.settings-*`）、`portal.css`（查状态） |
| `chat/` (15 文件) | 对话核心：`eventStream.ts`（SSE 单通道复用）、`useLiveUpdates.ts`、`process.ts`（`toTurns` 轮次折叠；过程只读后端 `steps`，状态由后端给）、`MessageList.tsx`、`ProcessBlock.tsx`、`SubRuns.tsx`、`Composer.tsx`、`Markdown.tsx`、`CopyButton.tsx`、`ChatSkeleton.tsx`、`icons.tsx`、`draft.ts`、`useAttachments.ts`、`interjectMode.ts`（P-004 插话 / 排队选择，localStorage `jobapply.interjectMode`）、`contextUse.tsx`（P-004 上下文占用：`contextOf`、`ContextBar`、`ContextMeter`；T04 上下文面板 `useContextPanel` / `ContextPanel` 与全局阈值 `useCompactThreshold`） |
| `dashboard/` (16 文件) | Dashboard 看板：`Dashboard.tsx`（`Tab`/`TabBar`/`TabBody`）、`metrics.ts`、`CheckBar.tsx`、`Kpis.tsx`、`Approvals.tsx`、`RecentSessions.tsx`、`Funnel.tsx`、`Weekly.tsx`、`Upcoming.tsx`、`FollowUps.tsx`、`Reviews.tsx`、`Board.tsx`、`Failures.tsx`、`Timeline.tsx`、`LeadPool.tsx`、`AppsTable.tsx` |
| `pages/` (19 文件) | 页面视图：`Global.tsx`（Project/Dashboard 合并页）、`SessionPage.tsx`、`JobPage.tsx`（申请工作台与后续段的主组件，子组件在 `pages/job/`）、`Settings.tsx`（P-004 设置浮窗：遮罩 + 居中模态框，左侧分类 通用 / 模型 / Web Search / 资料 / 用量）、`WebSearchSettings.tsx`（P-004 T05「Web Search」：provider 下拉、auto 顺序说明、各家 key 密码框，只显示已填 / 未填 / 来自环境变量，可清除）、`GeneralSettings.tsx`（「通用」最上方是 P-007 语言选项；含 P-005 投递 Computer Use 开关和 P-004 运行中发送消息默认方式，localStorage `jobapply.interjectMode` = `steer` \| `queue`，缺省 `steer`，与 Composer 共用）、`StorageLocation.tsx`（含 `StorageGate`）、`ModelSettings.tsx`、`WorkerSettings.tsx`、`ToolCallSettings.tsx`、`CheckSettings.tsx`、`UsageSettings.tsx`（P-002「用量」：概览 KPI + 日历热力图 / 模型堆叠柱 + 明细；P-004 自定义悬浮提示 `useTip` / `Tip`，portal 到 body、靠边夹在窗口内）、`PersonalSettings.tsx`、`RagSettings.tsx`、`SkillSettings.tsx`（P-002 Skill 导入/启停/删除卡片，挂在「运行」子页）、`Assets.tsx`、`Sources.tsx`、`ImportReview.tsx`、`Profile.tsx` |
| `pages/job/` (7 文件) | 申请工作台子组件（P-003 E 从 `JobPage.tsx` 拆出，逻辑不变）：`Fold.tsx`（右栏折叠块 `Fold`，开合记在 localStorage）、`Followup.tsx`（后续段 `FillSegment`、`PortalCheckBar` 查状态条、`checkSource`）、`PanelBlocks.tsx`（右栏 `StatusNote`、`Rounds`、`ResumeRank`、`HandTab`、`Events`）、`Progress.tsx`（进度：计划步骤与字段行）、`ReplyForm.tsx`（回复表单 `Questions`、`Files`、`SlotPicker`、`replyKey`、`mergeAttachments`）、`Report.tsx`（填写报告分节视图）、`shared.ts`（`WAITING`、`shortTime`、`describe`） |

## 核心对外接口 / 入口
- **页面路由（`route.ts`）**：`#/global[/<project>]`、`#/session/<id>`、`#/job/<id>`、`#/settings/<general|models|search|profile|usage>`（P-004 起画成浮窗；`search` 为 T05 的 Web Search，不带分类落到 `models`；旧 `#/project/<id>` 兼容落入 `global`）。
- **数据与实时流**：REST 统一经 `api.ts` 调用 `/api/*`；SSE 经 `eventsUrl` + `subscribe` 连接 `/api/events`（全局、`?session=`、`?job=`），`useLiveUpdates` 将增量事件合并重读（250ms 去抖）并保留 30s 运行中保底轮询；`delta` 事件（P002-T03）不触发重读，拼进 `streaming` 流式段，由 `MessageList` 渲染成流式气泡 + `StreamingThinking` 思考折叠区。`statusChecks` 事件（P-003 C，只在全局流）带批量查状态的完整进度：`dashboard/CheckBar.tsx` 打开时读一次 `/api/status-checks`、之后只跟着它更新（重连 `caught_up` / `reset` 时再读），不轮询；条下面 `AttentionRow` 每份要处理的门户一行：「去 Chrome 里看」（`api.showStatusCheck`）、「重查」（`api.checkStatus`）。
- **原生外壳协议（`shell.ts`）**：调用 `pickFolder`、`restartBackend`、`reveal`、`startDrag`、`setTheme`，注册 `onBack` 响应 macOS 返回菜单与 `⌘[`。
- **本机操作（P-005）**：`SessionPage` 仅在 `SessionView.desktopAvailable` 为真时显示「调研 / 本机操作」，新对话默认调研。`api.sendMessage` 带 `desktop`，运行中和刷新后根据后端的 `desktop` 和 `desktopPaused` 显示状态。运行时点「停止并接管」调用原停止接口，交还控制后可输入新要求或点「继续操作」要求先观察窗口。暂停时保留的排队消息仍可取消，取消完才可改回调研。桌面任务不显示原样重试和重新生成。
- **投递浏览器（P-005）**。「设置 → 通用 → 投递时使用 Computer Use」通过 `GET/PUT /api/settings/computer-use` 读写后端的 `{enabled: boolean}`。默认关闭，使用 Playwright MCP。开启后自动断开 Playwright MCP，直连 Chrome，视觉模型接收脱敏截图。切换成功后 `HandTab` 收到全局 `browser` 事件的 `not_connected` 状态时清空旧列表。如需继续使用已有标签页，在投递工作台「把标签页交给 Agent」中重新选择。切换失败保留原值，409 提醒先结束或停止运行中的任务。Session 的「本机操作」独立。
- **操作回执（P-005）**。投递工作台的 `computer_use` 在过程摘要中单列 Chrome Computer Use 步数。`chat/process.ts` 显示本机和 Chrome 的观察、鼠标、文字输入及按键动作。已结束的轮次中缺少回执的视觉操作显示「结果未知」。`ProcessBlock` 标题显示回执首行，展开可看画面编号、坐标、按键和观察文字，隐藏输入正文和预期值参数。截图不经过前端。

## 关键不变量与注意事项
- **SPA 路由与内存返回栈**：`route.ts` 在内存维护上限 `MAX_STACK = 50` 的访问栈；切换 Dashboard 的 Project 使用 `replaceRoute` 仅替换栈顶；`App.tsx` 刷新侧栏后调 `pruneStack` 清除已删除对象，防止 `back()` 退回 404。
- **界面文案（P-007 T01）**：新文案必须中英文一起写，完工前用 `rg '\p{Han}' frontend/src` 查漏。
  - 渲染或事件里直接写 `t("新对话", "New chat")`；句子里夹标签时两边都写 JSX。英文数量用 `plural(n, "job")`，日期和数字格式用 `locale()`。
  - 模块顶层不能调用 `t()`，否则切换后不变。对照表用 `texts({ key: { zh, en } })`，读取时才取当前语言，不要展开它或在顶层先读出来；数组等存 `Text`（`{ zh, en }`），显示时 `t(text)`。
  - 切换靠 `App` 和 `StorageGate` 里的 `useLang()` 整体重新渲染；用了 `useMemo` / `memo` 且结果含文案的，要把 `useLang()` 的值加进依赖。已弹出的提示和报错保持原文。
  - 英文不能写成空字符串：`t()` 遇到空的英文会显示中文。英文不需要单位时，把整段写进去，如 ``t(`${v} 家`, String(v))``。
  - 英文更长、撑坏固定宽度的布局时，先缩短文案，再用 `:lang(en)` 单独调样式（见 `styles/outcome.css`），不动中文布局。
  - 显示文字不当标识用（分组名、筛选值、localStorage），另用固定的键。
  - 不能翻译的中文：后端分类值（`"简历"` / `"通用资料"`）、`Report.tsx` 匹配报告标题的字、`chat/` 里解析工具结果的正则、`JobPage.tsx` 的 `RESUME_SLOT`、`Profile.tsx` 的 `SUGGESTIONS`（会存进资料）、`PersonalSettings.tsx` 的 `SUGGESTIONS` / `ETHNIC_GROUPS`（会存下并填表）、`Progress.tsx` 的分组标识 `OTHER_SECTION`、作为用户消息发给 Agent 的文字（`SessionPage.tsx` 的 `RESUME_DESKTOP`、`FollowUps.tsx` 的草稿）。`ToolCallSettings.tsx` 的输入两种语言的写法都要能解析。后端返回的文字原样显示。
- **主题 Tokens 同步**：`styles/base.css` 通过 `:root[data-theme="dark"]` 与 `@media (prefers-color-scheme: dark)` 驱动全套颜色变量；`theme.ts` 变更模式时同时写 `data-theme` 并调 `shell.setTheme` 同步原生窗口外观。
- **SSE 作用域隔离**：`useLiveUpdates` 在 Session 页只认不带 `job` 的 `activity`，忽略它派生的申请线程进度；收到 `caught_up` 或 `reset`（后端重启）时清空临时 `activity` 并触发整页重读。
- **流式段无缝切换**：流式段收到这一页自己的 `activity` / `step` / `message` / `status` 或 `caught_up` / `reset` 时标记为已收完（settled），在随后那次重读返回、持久化消息进入视图的同一次渲染里移除；`restart` 增量丢弃未收完的段；`running` 变为 false 或换页时清空。Session 页只认不带 `job` 的增量。
- **写请求防护头**：`api.ts` 中非 `GET` 的 JSON 请求必须带 `Content-Type: application/json`（无请求体时发 `{}`），仅 `uploadFile` 使用 `FormData`。
- **插话 / 排队（P-004）**：`Composer` 运行中显示「插话 | 排队」切换，读写 localStorage `jobapply.interjectMode`（`"steer"` | `"queue"`，缺省 `"steer"`，设置「通用」页共用同一个键；同窗口靠手动派发的 `storage` 事件同步），`onSend(queue)`；页面把 `queue: true` 带给发消息接口，`MessageList` 的 `queued` / `onUnqueue` 显示「排队中」并可取消（`api.unqueueSession` / `unqueueReply` / `unqueueFollowup`）。
- **上下文占用（P-004）**：数据来自 `SessionView.context` 与 `ApplicationStatus.usage.context/window`（最近一次调模型的输入 token / 窗口，与后端自动压缩同一口径）；`contextOf` 没有数据时返回 null，界面不显示（不显示 0%）。Session 在输入框旁显示 `ContextMeter`，工作台「用量」折叠块里显示上下文卡片，比阈值低 15 个百分点起变橙、到阈值变红。两处都可点开上下文面板（T04，portal 到 body、`position: fixed`、z-index 48，高于设置浮窗 45；贴触发元素上方放不下放下方，左右夹在窗口内；Esc / 点外面关闭）：分色进度条 + 阈值线、「自动压缩阈值」下拉（50/65/80/90%，`api.saveCompactionSettings`，全局）、按类别明细（`parts` 的键 → 中文名与颜色在 `PARTS`）、自动压缩余量与剩余空间；旧数据没有明细时只列「已用」一行。阈值由 `useCompactThreshold` 在页面内共用一份，第一次用到时读 `GET /api/settings/compaction`。
- **上下文压缩分隔条（P-002）**：Session 消息里 `kind: "compaction"` 的消息由 `chat/process.ts` 的 `toTurns` 变成带 `compaction` 的独立 Turn，`MessageList` 渲染为可折叠的「已自动压缩早期上下文」分隔条（点开看摘要）；断点之上的原文照常显示、可往上翻。
- **三领域状态分离**：`status.tsx` 主标签永远显示申请生命周期（`phase` / `prepState` / `outcome`），`RunChip` 仅在运行中/等待/失败/中断时挂载；`SubmitConfirm` 仅在用户于 Chrome 手动提交后确认记为 `applied`。

## 验证命令
```bash
cd frontend && npm run build
```
