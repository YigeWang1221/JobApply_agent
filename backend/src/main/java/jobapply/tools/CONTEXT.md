# `jobapply.tools` 模块上下文

## 模块职责
Agent 工具网关与外部运行环境接入层：统一封装 `Tool` 定义/执行与 `RunContext` 运行态，提供浏览器操作（使用用户正在使用的 Chrome，默认 Playwright MCP，可开启 Computer Use）、调研/投递/后续/复盘工具集及本地目录与网页读取能力。

## 文件地图

| 文件 | 职责与核心类型 |
| --- | --- |
| `package-info.java` | 包职责声明：工具网关、各工具集、用户 Chrome 会话与硬守卫/脱敏位置 |
| `Tool.java` / `ToolInput.java` | 工具接口（`of`、`hidden`）与入参 JSON 解析（`BadArguments`） |
| `ToolOutcome.java` / `Ending.java` | 统一工具返回（含页面快照/动作观察/填表事件）与运行结束信号（`AskUser`/`Finish`/`Disconnected`/`Waiting`） |
| `DesktopTools.java` / `DesktopConnection.java` | macOS 原生窗口观察、鼠标键盘、图文隐私复核和动作回执。与外壳通过私有 Unix 域套接字一问一答，停止时用相同请求 ID 取消 |
| `RunContext.java` / `AgentServices.java` | 单次运行上下文（`slot` 按类型共享状态、`tabOwner`）与全局服务容器 |
| `Workbench.java` / `FillEvent.java` | 申请 Mode 运行态（含 `Draft`、占位符集合与双语资料；`modelCalled` 由 `UsagePlugin` 回调计数）及填表事件密封类型 |
| `SessionNote.java` / `Subagents.java` | 向 Session 写系统通知接口与子 Mode 委派契约（`delegate`） |
| `BrowserSession.java` / `BrowserEngine.java` / `AbstractBrowserEngine.java` | 选择当前驱动，切换时断开连接并丢弃旧引用；`AbstractBrowserEngine` 沉淀连接状态机、秘密脱敏、`cannotFill` 模板与用户开页/切页匹配公共层 |
| `PlaywrightSession.java` / `PlaywrightLaunch.java` / `OwnerBrowser.java` | 默认模式的 MCP 连接、启动参数、每份任务的会话与标签页管理 |
| `ChromeSession.java` / `ChromeOwner.java` | Computer Use 模式按 Chrome 目标 ID 认领、转交和释放页面。帧编号只在当前任务的当前页生效 |
| `ChromeDriver.java` / `ChromePage.java` / `CdpConnection.java` / `CdpSession.java` | 浏览器和标签页接口，Java WebSocket 直接连接用户 Chrome，按会话分发应答、弹框与文件选择事件 |
| `ChromeComputer.java` / `ChromeView.java` / `ChromeInput.java` / `ChromeVision.java` | 同页导航、无障碍树、表单辅助、截图遮蔽、坐标与键鼠输入；`ChromeVision` 产出与画面分开的动作回执（P-006） |
| `FrameDiff.java` / `FrameWindow.java` / `VisionTuning.java` | 内存帧轻量像素比较（P-006 T02/T03）：半 CSS 分辨率灰度图、8×8 CSS 块差（全屏网格对齐，可排除活动区）与 256 位 dHash；`FrameWindow` 是每页最近 N 张采样的滑动窗口，标出活动区并给稳态判定提供抖动水平；`VisionTuning` 是可调阈值（`settings/computer-use.yaml`，每次动作读一次）。都只在内存 |
| `PlaywrightMcpClient.java` | Playwright MCP 进程管理、工具调用与超时/只读检查封装；`control` 跑选下拉 / 设日期脚本，返回 `Control(text, verified)`（状态码 + 简短事实 + 读回结果），失败时抛 `ToolFailed`（状态码 + 选项原文，处理办法在 components skill） |
| `BrowserLaunch.java` / `BrowserState.java` / `BrowserException.java` | Chrome 调试端点、连接状态机（`connected`/`disconnected`/`stalled`）与异常体系 |
| `BrowserTools.java` | 浏览器工具定义注册、参数翻译（`translate`）及操作分类 |
| `BrowserFillTools.java` | 申请 Mode 浏览器写操作网关（硬提交守卫、`{KEY}` 延迟替换、不可填预检） |
| `BrowserReadTools.java` | 调研/只读 Mode 浏览器工具（`navigate`/`snapshot`/`find`/`tabs` 等） |
| `PageScripts.java` / `PageSnapshot.java` / `SnapshotIndex.java` | 固定页面脚本的加载与传参（Playwright 路径）、快照模型与 `ref` 树索引 |
| `resources/browser/page-dom.js` | Playwright 控件脚本共用的页面函数 `DOM`：弹出层 / 选项 / 输入框状态、日期面板（`date*` op）、滚轮列（`dateColumns`）；月份解析只此一份 `monthOf` |
| `resources/browser/select.js` / `date.js` / `inspect.js` / `diagnose.js` | 选下拉、设日期、填写前只读检查、超时后检查；都返回结构化 JSON（`status` / `verified` / `options` / `panel`），Java 只拼一句话 |
| `resources/browser/visual.js` / `input.js` / `chrome-inspect.js` | 直连模式的固定页面函数，分别检查画面与命中、操作单个控件、识别字段和上传入口。模型不能提交脚本 |
| `ControlTools.java` | 控制与资料工具：`ask_user`、`update_state`、`read_skill`、`finish`、简历读写与 `remember` |
| `ResearchTools.java` | Session 调研工具：`web_search`、`web_fetch`、`list_jobs`、`add_lead`、`update_lead`、`start_application` 等 |
| `FollowupTools.java` | 投递后跟进工具：`record_status`、`record_round`、`save_review`、`record_portal_check` 等 |
| `WorkbenchTools.java` | 工作台共用工具：`mark_submitted`、`record_outcome` 与经验检索组合 |
| `ExperienceTools.java` / `DelegateTools.java` / `ReflectTools.java` | 经验检索 `search_experience`、子 Mode 委派 `delegate` 与投递复盘 `read_apply_record` |
| `WebFetch.java` / `GitHubPublicReader.java` | 后端直读网页（黑名单/缓存）与公开 GitHub 仓库只读读取 |
| `WebSearch.java` | 搜索与远程读取的编排（P-004 T05）：按设置的提供方（`auto` 顺序 / 点名 / `off`）试、429 与额度冷却、401/403 不回退（`Outcome.badKey`）、Parallel / Exa 按会话粘住、20 分钟结果缓存；`read(url)` 是 `web_fetch` 直读不够时的 DeepSeek / Parallel / Firecrawl 读取回退 |
| `SearchProviders.java` | 各家 HTTP 调用（包内）：DeepSeek `/v1/tools/search`·`/fetch`、Exa / Parallel / Firecrawl 公开 MCP（JSON-RPC `tools/call`，SSE 或 JSON）、Tavily、智谱、Brave、SearXNG、DuckDuckGo HTML；失败归类 `Failure(Kind)`，信息不含 key |
| `LocalDirectoryScanner.java` / `DirectoryBrowser.java` / `SecretFileRules.java` | 本地来源目录扫描、路径浏览与秘密文件/生成目录按名跳过规则 |
| `SkillScriptTools.java` / `SkillScriptRunner.java` | `run_skill_script`（工具集 `skill-scripts`，P-002）：执行已启用 skill 的 `scripts/` 里的文件；干净环境变量、超时/停止中止、输出截断 |
| `ResumeMatch.java` | 按岗位/项目匹配并读取当前选定简历文件（`readChosen`） |

## 核心对外接口 / 入口
- `Tool.of(ToolDefinition, Function<ToolInput, ToolOutcome>)`：构建工具并接入 `ToolRegistry`；`Tool.hidden` 用于兼容旧对话历史但不向模型暴露。
- `BrowserFillTools.create(RunContext)` / `BrowserReadTools.create(RunContext, ...)`：分别提供申请段全量浏览器工具与调研/只读段安全浏览工具。
- `ControlTools.create(RunContext)`、`ResearchTools.create(RunContext)`、`FollowupTools.create(RunContext)`、`WorkbenchTools.fill/followup(RunContext)`、`DelegateTools.create(RunContext)`、`ReflectTools.create(RunContext)`：各 Mode 工具集工厂入口。
- `BrowserSession.open/snapshot/act/find/tabs/select/handOver/leave`：按 `tabOwner`（Job id / Session id / `followup:<job>` / `sub:<subRunId>`）隔离用户 Chrome 标签页的并发操作；`openForUser` / `showForUser`（P-003 C）用保活会话给用户开页、把用户的 Chrome 切到某网站已开着的无主页，不记在任何使用者名下。

## 关键不变量与注意事项
- **投递模式互斥（P-005）**。默认投递使用原有 Playwright MCP。开启后不构造 Playwright 会话，不启动 MCP，不注册旧点击和按键工具。投递从工具装配到模型循环退出持有同一驱动，切换需要等待投递或浏览器调用结束。保存后旧页仍打开，需要重新绑定。连接失败不自动换驱动。
- **投递页纯视觉操作（P-005）**。开启 Computer Use 时收口掉 `browser_fill_form`/`browser_select_option`/`browser_set_date`，填表统一走 `computer_use`（仅保留 `browser_file_upload` 编号上传与限定用于 C 级 `{KEY}` 的 `browser_type`）。`computer_use` 支持 `actions[]` 批动作（`action=batch`，每步照常过提交/敏感检查，遇拒或报错即停并汇报已完成步数）、写动作后稳态采帧再抓图（P-006 改为短窗内存采样，见下条）、全页脱敏缩略概览（`action=overview`，左侧带 `scrollY` 标尺，不可直接点击）与 `action=scroll_to` 纵向直跳；仅精准遮蔽密码框、直接标签命中 C 级词控件及 JVM 内存比对的 `personal.env` 值矩形，临时图只在内存随紧接一轮模型请求发送。
- **视觉回执、防重排与视觉信号（P-006 T01–T03）**。`ChromeVision` 把单步动作当一步的批处理，每次写调用产出 `BrowserSession.Receipt`（状态、原因、N/M 步、回执文字、`noVisibleChange`、同源 `System.nanoTime()` 时间点），经 `ChromePage.takeReceipt` → `Observation.receipt` 交给 `BrowserFillTools`，**弹窗、文件选择框挡图或截图失败时回执照样返回**。第一步就被拒绝（`ToolNotAllowedException`，保持守卫记录）、停止或报错仍照旧抛出；其余情况都给回执，一步都没执行时结果状态为 `failed` 且不记填写事件。写动作后不再固定等 220ms：每 `settle_step_ms`（默认 30ms）取一张内存 JPEG 采样转灰度，两张基本不变（排除活动区后变化块 ≤ max(`steady_blocks`, 0.25%, 窗口抖动)）就交帧，最长 `settle_max_ms`（默认 1.2s）；采不到图时退回 220ms。坐标点击类步骤（click / double_click / drag）执行前比对目标 `reflow_radius`（默认 24px）邻域与依据画面的灰度块（排除活动区后 ≥`reflow_ratio`，默认 40%，即重排），`visual.js` 的 `check` 同时报告观察后的真人 `pointerdown` / `keydown` / `wheel`（系统自己发输入的那一小段由 `idle()` 收尾，不算）；重排、用户介入或命中控件已变时跳过剩余步骤并返回最新画面。坐标动作（不含 type/key）全部成功后，目标 `effect_radius`（默认 32px）邻域零变化且整个视口变化块 ≤ `effect_noise_blocks`（默认 3）时标记 `noVisibleChange`（点开新标签页时不标），两者都排除活动区。灰度图、采样与 dHash 只在 JVM 内存，不落盘不进日志。
  - **滑动窗口与可调参数（P-006 第一部分修补）**：每个 `ChromeVision` 持有一个 `FrameWindow`，保留最近 `window_frames`（默认 8）张灰度采样：交付画面、点击前的邻域采样、稳态采帧的最后一张（中间采样含动作过渡，不放）。系统发输入前调 `input()`，跨过输入的那一对不计；其余相邻两张里同一块至少 `active_changes`（默认 2）次变化即为活动区。视口尺寸变了、相邻两张大半屏都变了（导航、换页、大滚动），或本次调用没有依据画面（frame 代次重置）时清空。阈值都在 `VisionTuning`，由 `ApplicationConfiguration` 接上 `ComputerUseSettingsFile.tuning()`（按文件修改时间缓存，缺省 / 非法键退回默认值）；视觉打转的 `same_hash_bits` 也从这里取。键名、默认值与调法见 `docs/dev-plans/P-006-handoff.md`「P-006 第一部分修补」。
  - **给插件识别的三个信号（T04 救援检索依赖，字段名稳定）**：
    1. **stale_context**：`ToolOutcome.action().visual()` 为 `VisualSignal(status="skipped", reason="stale_context", …)`（`staleContext()` 为真）；结果文字含 `回执：status=skipped reason=stale_context，已执行 N/M 步，第 K 步未执行（原因）…`。
    2. **无效操作**：`VisualSignal.noVisibleChange == true`；结果文字追加 `系统：操作后画面无明显变化，可能点偏或控件未响应。`（常量 `BrowserSession.NO_VISIBLE_CHANGE`）。
    3. **视觉打转**：`LoopReminderPlugin` 在结果文字末尾追加一行，以 `提醒：画面在来回打转（visual_loop）` 开头；过程日志记 `kind=loop_detected decision=visual_loop`（常量 `LoopDetector.VISUAL_LOOP`）。`apply.md` 中 `job-page` 排在 `loop-reminder` 之前，同一次 `toolAfter` 里前者看不到这行，可在下一轮读，或自己用 `VisualSignal.frameHash` 判断。
  - 其他回执状态：`succeeded`；`skipped` + `dialog_open` / `file_chooser_open`；`interrupted` + `stopped`；`failed` + `rejected` / `error`。
  - **四段耗时**：每次视觉写调用（含 `scroll_to`）在 `run-log.jsonl` 记一行 `kind=timing`，`outcome`=回执状态、`decision`=原因、`note`=`call=… target=… frame=… steps=N/M capture_to_ready_ms=… ready_to_start_ms=… execution_ms=… input_to_frame_ms=… new_frame=true|false no_frame_total=K reflow=… effect_blocks=… effect_patch=… active_blocks=… hash_diff=… settle_ms=… settle_samples=…`（毫秒；`reflow` 为点击前邻域变化比例最大值，`effect_*` 为排除活动区后整屏 / 目标邻域变化块数，`hash_diff` 为与上一张交付画面的 dHash 位差；缺失为 `-`，`stale_context` 那次也记）。「就绪」取 `Workbench.modelReadyAt`（模型回复收完时）。只有时间与类别，不含画面与填写内容。
- **桌面输入与图像（P-005）**。`desktop` 工具自装配接入统一 Session（保留简历/候选池/记忆等能力），绑定本次运行与最新 `frame`，支持 `-Djobapply.desktop.socket` 与 `JOBAPPLY_DESKTOP_SOCKET`。`forHistory` 保留普通输入文本并仅对本机密钥真值兜底脱敏。内存敏感核对仅拦截 `.env`/`personal.env` 真值与 `{KEY}` 占位符，不再因普通正文正则误杀整窗；仅在用户接管或主动停止时返回 `Ending.Waiting`，通信异常或部分失败交回模型自行判断。
- **硬提交守卫**：`BrowserFillTools` 在执行点击前经 `SubmitGuard.click` 拦截提交类按钮（`SELECT_OPTION`/`SET_DATE` 目标为 `button`/`generic` 时同样校验）；文本框回车/`submit: true`/空格提交由 `BrowserToolPolicy` 拒绝。
- **C 级 `{KEY}` 延迟替换与回遮**：`Workbench` 与对话/日志/报告中仅保留 `{KEY}` 占位符；真实值仅在 `BrowserFillTools.send` 发往 `browser.act` 的瞬间从 `PersonalEnv` 替换（`withRealValues`），且 `BrowserSession` 返回快照/报错/查找结果时经 `SnapshotRedactor` 将真实值重新遮回占位符；`ReflectTools.record` 同样在输出前脱敏。
- **控件脚本只回结构化结果（P-003）**：`resources/browser/*.js` 返回 JSON，`PlaywrightMcpClient` 只回状态码 + 选项原文 + 简短事实；业务指引（缺日问用户、级联无匹配问用户、面板确定怎么点等）写在 `playbook/skills/components/*`，不写进 Java。读回结果 `OwnerBrowser.readBack` → `BrowserSession.takeReadBack` → `FillEvent.Filled.readBack` → `ApplicationStatePlugin` 记「已核对」。不往通用脚本里叠长尾特判，长尾打法写进 skill。
- **秘密文件与不可填预检**：`SecretFileRules` 在本地扫描与 GitHub 列表阶段按文件名/目录名跳过 `.env*`、`*.pem`、`*.key`、`credentials`/`secret` 及构建产物目录，绝不打开内容；`BrowserFillTools` 在键入前先通过 `cannotFill` 跳过只读框/自定义下拉以避免动作超时。
- **用户当前 Chrome 前提**。Playwright 按任务持有 MCP 会话，直连模式使用 Chrome 的目标页 ID。两种模式都只连接用户当前的 Chrome，只清理任务自己打开的页。

- **Skill 脚本执行（P-002）**：`SkillScriptRunner` 只执行 `skill 目录/scripts/` 里的普通文件（规范化路径与 `toRealPath` 都要在 `scripts/` 内，符号链接指出去拒绝），工作目录为 skill 目录、stdin 关闭；子进程环境 `environment().clear()` 后只放 `PATH`（系统目录 + App 自带 node）、`HOME`、`USER`、`LANG`、`TMPDIR`、`PYTHONIOENCODING`、`SKILL_DIR`，不继承 JVM 环境变量；解释器（`python3`/`bash`/`node`）在构造的 `PATH` 里找；默认 60 秒、最长 300 秒，超时或 `RunControl.stop`（`BaseAgent` 放进 `RunContext`）为真时连同子孙进程强制结束；合并输出截断到 12,000 字符。只隔离环境变量，脚本仍以用户身份运行、能读磁盘文件（未加 OS 沙箱，按 P-002 计划范围）。

- **搜索与读取（P-004 T05）**：`web_search` 的提供方由设置决定（模型的 `provider` 参数只在设置为 `auto` 时生效）；`web_fetch` 顺序为后端直读 → `WebSearch.read`（第三方读取服务）→ Chrome 调研标签页。第三方读取前网址同样先过 `WebFetch.checkUrl`。key 只从 `WebSearchSettingsFile.key` 取，放请求头 / 查询参数，401/403 报错时不带对方回包（有的服务会回显打码 key）。

## 验证命令
```bash
cd backend && JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
