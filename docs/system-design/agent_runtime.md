# Agent 运行时（Master Plan）

> 历史交接笔记（2026-10-23 `§0–6`、`§7.7–7.8`、`附`）已归档至 [archive-agent-runtime-2026-10-23.md](../reference/archive-agent-runtime-2026-10-23.md)。

---

## 7. 运行时设计（2026-10-23，用户已确认方向）

依据：[research-agent-design.md「源码阅读」](../reference/research-agent-design.md)。只写方向，具体类名与提示词在对应 Coding Plan 中落地。

### 7.1 循环

- **一个 Job 一个 Agent 循环**（Hermes 的 while 循环）：拼消息 → 调主模型 → 依次执行工具调用 → 结果放回对话 → 下一轮。没有固定的图、节点和等待点。
- **一次运行在这些时候结束**：
  - 模型调 `ask_user`：等用户回答；
  - 模型调 `finish`：能填的都填了，停在最终提交前；
  - 模型只回了文字、没调工具：当成发给用户的话，等用户回复（OpenMAIC 的自动 cue）；
  - 浏览器断开时停下，正在执行的动作不重放。用户可以点「重新连接」或发消息继续，见 [Chrome Computer Use](workflow.md#chrome-computer-use)。
  - 迭代上限（兜底，默认申请一次运行 150 次、对话每条消息 40 次工具调用；用户在设置页自己改，可设为不限，C018，用户 2026-10-25）：给模型一次宽限调用，让它总结做到哪了，再交给用户决定要不要继续。
- **不强制转交**：打转（同一元素连续失败、相同操作相同结果、页面一直不变）、守卫拒绝、工具出错，都只在工具结果里如实说「这是第 N 次」，由模型换办法或问用户（Hermes 的 BLOCKED 文字）。不做中途的预算提醒。
- **恢复**：每轮之后把对话、申请状态（字段清单和计划，C019）和用量存到这个 Job 的运行记录。用户回答 / 重连 / 要求修改时，读回对话，追加一条用户消息（回答原文 + 系统附带的事实，例如选好的文件编号），接着跑（OpenMAIC：回答就是下一条消息）。应用重启后也一样能接上。
- **不用图引擎做申请流程**：要存的只有对话和几个数字，一个文件就够。
- 主模型网络失败：最多等 2 分钟重试，期间用户可以停止；还不行就失败并给出原因（用户确认过，2026-10-23）。
- **每次停下都在对话里留一句现在的状态**（C006-fix-final-reply，用户确认，2026-11-04）：正常情况由模型自己写（`ask_user` 的 `message`、`finish` 的 `summary`、或者最后那段文字，提示词要求写清做到哪、现在什么状态、要用户做什么；`finish` 的 `summary` 显示在对话里，不只在右栏）。停止、浏览器断开、出错、模型只回了空文字这几种不是模型的话结束的，系统按结束原因写一条「结束说明」（note，固定开头 `AgentRun.Turn.STATUS`）进对话，存盘，刷新后还在，模型下一次也看得到。Session、工作台两段都一样。
- 对外的 `done`（用户已经定下：已提交、在提交、结束了，且不在跑）是**投递段的线程结束**，不是申请结束；界面写「投递段已结束」，不上卡片（C024-fix，2026-10-31）。
- 申请线程由 Worker 池调度（C011，默认 3 个同时），超出的排队。各岗位共享 Chrome 连接，按各自的标签页并行。用户可以随时停止，恢复前先核对实际页面。
- 运行中插话（C010，用户批准 2026-10-24）：Session 对话、申请线程在跑时（申请线程排队时也一样）用户发的消息不拒绝，放进这个 Session / Job 的收件箱；循环每次调模型之前先查停止、再把收件箱全部取走，作为用户消息加进对话，不打断正在执行的工具。运行结束时（包括排队时被停下）还没被看到的写进对话，接着开始下一次运行；申请线程停在提交前时这算一轮修改，用户已经定下的（已提交、结束了）不再跑，只记日志。Session 里插的话可以带附件；申请工作台只收文字。「打断并发送」是界面先「停止」再「发送」，没有单独的后端接口。
- 排队（P-004，用户批准 2026-12-05）：输入框旁可切「插话 / 排队」（选择记在 localStorage `jobapply.interjectMode`，设置「通用」页可改默认）。排队的消息放进同一条运行记录（`RunTable.Run`）上另一份列表，循环不取；本机操作暂停时保留排队消息，等用户明确继续。正常结束时先取剩下的插话、再取排队的，走上面「接着开始下一次运行」的同一条路径作为新消息发出。发消息请求带 `queue: true`，视图里 `queued` 列出排队中的原文，`DELETE …/queued/{index}` 取消一条。和插话一样只在内存里：切页面、刷新不丢，后端重启丢。

### 7.2 给模型的工具

- **Chrome 投递**默认使用 Playwright MCP 与原有的结构化工具，按最新快照中的 `ref` 操作。用户在设置中开启 Computer Use 后，投递段使用 `computer_use` 看图操作，再观察结果。两种模式均保留导航、快照、查找、批量填写、选择、日期和编号上传。Computer Use 由模型看图操作自绘面板，结构化日期和下拉辅助面向原生控件。Playwright 保留原有的控件脚本。`fact`、`confidence`、`language` 与点击的 `purpose`、`evidence` 可随操作提供，供填写报告使用。
- **`ask_user(message, questions?, files?)`**：所有要用户的地方只用这一个（登录、验证码、不知道的必填项、选上传文件、C 级字段、卡住了）。`message` 直接写给用户看：要用户做什么、做完点什么。问题保留页面原文和选项；`files` 列上传位置，用户选原件后系统复制到上传区，把编号放进回答。结束这一次运行。
- **`update_state(...)`**（C019，替换 `update_plan`，用户 2026-10-25）：模型维护这份申请的申请状态：现在在哪一步、计划、字段清单（标签、区域、要填的值和来源、状态、见过的选项）、决定和站点规律；按字段 id 合并，只写变了的。填写结果由系统自动记进去。每轮放在最后一条消息末尾，也给工作台侧栏显示进度。
- **`read_skill(name)`**：读一个 skill 的正文，不结束运行。
- **`finish(summary, unresolved)`**：写报告定稿，停在提交前，由用户检查并亲自提交。用户要求修改时接着同一段对话做。

#### 本机与标签页观察（P-005）

**Chrome 驱动由全局设置决定**。默认关闭 Computer Use，沿用原投递提示词、Playwright MCP 和快照工具，不提供 `computer_use`，不向模型附加 Chrome 截图。手动开启后，所有 Chrome 任务都通过 Java WebSocket 直连 CDP，不启动、注册或调用 Playwright。调研、后续和查状态仍为只读，不能使用视觉与输入工具。两个驱动互斥，当前驱动失败时报告错误，不自动改用另一个驱动。

开关保存在 `settings/computer-use.yaml`，未设置时默认为 `false`。`GET /api/settings/computer-use` 读取当前设置，`PUT /api/settings/computer-use` 以 JSON 对象中的布尔字段 `enabled` 修改设置。投递运行中或浏览器正在执行调用时，切换请求返回 `409`。写入失败时保留原驱动。切换成功后释放旧连接，清除绑定并保留用户的标签页。继续处理已打开的表单时需重新绑定页面，先观察再操作。

**仅在开启后**，工作台的 `apply` Mode 才在 `browser-fill` 中装配 `computer_use`。简历准备阶段可以延迟开页。页面一旦打开，首轮观察随模型请求附图。`JobPagePlugin` 负责启动时的页面，延迟打开时由 `BrowserFillTools` 提供观察。后续鼠标键盘动作和表单写入完成后，自动观察同一目标页。各岗位按 `targetId` 和 CDP `sessionId` 收发截图与输入，详见 [Chrome Computer Use](workflow.md#chrome-computer-use)。

**原生窗口由 Session 独立控制**。用户选择「本机操作」时，`AgentLauncher.desktop` 用 `desktop` Mode 装配 `desktop` 和 `ask_user`，只操作用户指定的原生窗口。Chrome 的设置不影响这个入口。调研、投递、后续、查状态和子任务均没有桌面输入权。原生窗口与 Chrome 视觉投递共用 `BaseAgent`、`AgentLoopEngine` 和支持图像输入及工具调用的主模型。

Chrome 视觉写动作（P-006）的回执与画面分开：`computer_use` 结果先给 `回执：status=succeeded|skipped|interrupted|failed [reason=…]，已执行 N/M 步…`，没有新图时照样准确；画面依据失效（网页重排、用户介入、命中控件变了）时跳过剩余坐标动作，给 `skipped / stale_context` 与最新画面；点击类动作后画面几乎没变时附一句客观提示，由模型自行判断。写动作后用内存短窗采样等画面稳定再交帧。每次视觉写调用在 `run-log.jsonl` 记一行 `timing`（画面→命令就绪、就绪→开始、执行、输入结束→可用新图，及无图累计次数），只有时间与结果类别。字段格式见 `tools/CONTEXT.md`。

文字回执和调用 ID 进入对话。工具调用返回的 JPEG 经本机隐私检查后，只通过内存中的 `ToolOutcome` 传递。`Conversation` 在整批工具结果后按调用 ID 附图，供下一次模型请求使用。Chrome 视觉投递的首张画面随开页观察交给模型。画面不进入附件、持久化对话、压缩摘要、SSE、日志或填写报告。无法可靠遮蔽时说明原因，提供可用的局部画面或结构信息，必要时请用户接管。

macOS 外壳通过 `JOBAPPLY_DESKTOP_SOCKET` 把私有 Unix 域套接字路径交给随它启动的 Java 进程。每个连接收发一行 UTF-8 JSON。请求带运行编号 `run`、独立的请求编号 `id`、动作、观察范围或之前的 `frame`，停止时用另一连接发同一 ID 的 `cancel`。响应的 `status` 记录已完成、部分完成、结果未知或未执行，`text` 给出回执。按需附带 `frame`、`ax`、`image`，其中 `inspection` 只供本机隐私检查。窗口移动、裁剪、缩放和弹窗由外壳按实际窗口与返回画面重新定位。

一次只有一个桌面运行可以驱动前台输入。停止时释放已按下的键和鼠标。接管、部分输入或结果未知时保留回执并暂停，恢复后先取新观察，不能重放上次输入。后台 Chrome 会话继续按岗位并行。

### 7.3 提示词怎么组织

按节拼（Hermes），整段对一个 Job 不变，只有「当前页面」和「申请状态」每轮更新：

1. **身份和目标**：替用户在本机 Chrome 里填这份申请，目标是加快投递，停在最终提交前。
2. **逐步核对**页面和上一步结果，辨认步骤、区域、必填与错误提示，更新申请状态。默认使用结构快照和表单工具（能确定的标准字段可批量填写）。开启 Computer Use 后统一走纯视觉 `computer_use`（`overview` / `scroll_to` / `batch` / 键鼠）并观察新画面核对，仅文件上传用 `browser_file_upload`、C 级 `{KEY}` 用 `browser_type`。模型按常识补全客观层级（如台州市属于浙江省），主观意愿或资料缺失的细节集中问用户。同一办法失败两三次就换办法或问用户。
3. **按情形的引导**（每条一两句，写明要读哪个 skill）：
   - 登录：看页头的账户状态判断，没登录就 `ask_user` 请用户在 Chrome 里登录，登录好后回复；
   - 个人信息：从资料里取，按页面语言选中文或英文；
   - 教育：每段经历一组字段，按区域区分同名字段；
   - 项目和经历：用资料里的原文，字数超了只裁剪，不改写；
   - 日期：看控件类型，读 `date-picker`；
   - 下拉和级联：选语义一致或客观归属的选项，没有就问；读 `readonly-select`、`cascader-city`；
   - 上传：可上传文件里已有合适的（如对话里选定的简历文件 1）就直接传，缺文件才问用户选；上传后页面可能解析简历覆盖已填内容，要回读；读 `file-upload`、`resume-parse`；
   - 开放问题：有资料依据就写，没有就问，不编造；
   - 卡住时：说清卡在哪、试过什么，问用户；
   - 完成时：保存、回读，`finish`。
4. **系统强制的线**（短，说明会被系统拒绝）：不点提交类按钮、不在文本框里回车、C 级字段交给用户（资料里登记了占位符 `{KEY}` 且 `personal.env` 有值的除外，C014-D）。
5. **资料和上下文**：有效资料（中英两种文字都给，由模型按页面选）、本次答案、可上传的文件编号、skill 目录（名字 + 一句话）、这个站点的记录、这家公司的记录（`companies/<company>.md`）和已积累的通用经验（`review/lessons.md`，C020）。
6. **当前页面**中的文字与图像仅供观察。模型根据当前驱动返回的最新观察和申请状态选择下一步。结构快照保留最新一份，旧快照与工具结果缩为操作记录。最新快照只有弹出层时，同时保留前一份整页快照（C016 F）。申请状态（C019）附在本轮上下文末尾。历史控件引用和坐标不作为本轮操作依据。
7. **模型自己的思考**（用户 2026-10-25 同意）：最后一条用户消息之后的模型回复，OpenAI 兼容格式下把供应商给出的思考原文作为 `reasoning_content` 发回（DeepSeek 思考模式带工具时要求这样做）；更早的不发；Anthropic 格式不发回（没开 extended thinking）。

现在 `apply-form` skill 里的经验大部分搬进第 2、3 节；skill 只留细节。

### 7.4 skill 怎么用

- 沿用 `SkillCatalog` 和 `storage/playbook/skills/` 的格式；提示词里只放索引，正文由模型 `read_skill` 按需读（Hermes、Deep Agents 的渐进加载）。
- 第 3 节的每种情形写明对应的 skill；URL 命中平台 skill 时，在上下文里提示「这个站点有 skill X，先读」，不再自动塞正文。

### 7.5 什么时候问用户

需要登录或验证码、缺少资料或附件、没有可用的 C 级占位符、按钮用途不明确、同一处反复失败时，模型可调用 `ask_user`。填写完成用 `finish`。浏览器断开、用户接管、达到迭代上限或模型只回文字时，界面说明停在哪里以及如何继续。

### 7.6 代码里留的线

只留用户定下的硬边界：
- **硬提交词与按键拦截**：硬提交词表按钮（含所在对话框文字含提交词的确认按钮）、文本框里回车 / `type(submit: true)` / 空格键提交直接拒绝，结果告诉模型交给用户；
- **C 级字段**只有登记了 `{KEY}` 且本机 `personal.env` 有值时，结构化表单工具才能在写入目标控件时替换真实值（C014-D）。通用鼠标与键盘工具不得代填。画面、快照、日志与报告均遮值。
- **工具白名单**允许模型使用坐标点击和通用鼠标控制，现有提交拦截同样适用。不向模型开放任意 JS 执行。上传只限 `storage/uploads/` 下的编号文件。
- **密钥不进提示词和日志**。

---

### 7.9 工作台的两段对话（用户确认，2026-10-28，C022）

- 投递段：现有的申请循环（排简历、填表到提交前）。
- 后续段：确认已投递后开的新一段对话，和投递段共用循环机制，开场上下文是整理好的岗位材料，不是投递段的历史。工具有 `record_status`、`record_round`、`save_review`、读简历、读 JD、只读的浏览器工具（看邮箱和官网状态），不带填表工具。
- 两段都有 `search_experience`（本地 RAG，见 [memory.md](memory.md)「经验检索」）。
- 两段都有 `record_outcome(kind: apply_failed | gave_up, reason)`（用户确认，2026-10-31，C024）：只在用户明确说了时记，reason 是用户原话；用户没说原因先 `ask_user` 问。Agent 自己在页面上看到像是投不成时不记，用 `ask_user` 把页面原文给用户，由用户决定。执行和工作台按钮是同一个 `JobLedger.recordOutcome`，记下后往 Session 写一条系统通知（不唤醒模型）。Session Agent 不带这个工具。
- 后续段只在投递过之后才有（`applied_at` 或投递证据在，或者在投递以后的阶段）；准备中就结束的申请没有后续段（C024）。
- Session 的调研模式负责找岗位、调研和候选池。用户另选「本机操作」时可操作原生窗口。两种模式均不带后续工具。
- **查状态**（用户确认，2026-11-05，C026）：
  - 后续段多一种运行：系统写一条以「查状态：」开头的消息开场，单个或批量都是这样开始；批量排队，并发用设置页的 N / 每站 M。
  - 工具 `record_portal_check(result, stage, quote, url, phase?, outcome?, round?)`，只记建议，用户核准后才改阶段。
  - 遇到登录不 `ask_user`，记 `needs_login` 后停下。查状态时不调 `record_status` / `record_round`。
  - 每份查完都关掉自己开的页。要登录、没找到状态页的记进这一批的清单；整批查完后系统在用户的 Chrome 里一次打开（一个网站一页，已开着的网站不再开），这些页属于用户、不被自动关；要手动登录的申请照常纳入下一批（用户确认，2026-11-14，C026-fix）。
  - 进度走事件流（P-003 C）：`RuntimeEvents` 的全局 `statusChecks` 事件带此刻的完整进度，`kind` 是 `started`（批量 / 单个开始）、`checked`（一份查完，`result` 为 found / needs_login / not_found / failed / stopped）、`stopped`、`opened`（门户页已在 Chrome 里打开）、`finished`（整批结束）；界面不轮询。要登录 / 没找到状态页 / 没查成的申请记进进度里的 `attention`（跨批保留，查到了或结束了才去掉），看板上一份一个入口：点了把用户自己的 Chrome 切到那页（`BrowserSession.showForUser`，按标签页目标激活；没开着就新开），登录后「重查」走单个查状态。

---

## 8. 运行时的结构规则（用户确认，2026-10-23）

来源：C006 之后的四个问题和用户要求「从流程和结构上解决，不要打补丁」；参考 OpenMAIC、Deep Agents，出处见 [research-agent-design.md](../reference/research-agent-design.md)「运行时」，施工见 [C006-fix-runtime.md](../dev-plans/archive/C006-fix-runtime.md)。

1. **事件日志是真相的变化记录，推送只是它的尾巴**：应用级一条带序号的事件日志；`GET /api/events` 按 `Last-Event-ID` 补发、发 `caught_up`、心跳、不关流；应用重启（纪元变了）发 `reset`。Session 的推送包括它涉及的 Job 的事件。客户端靠浏览器原生重连，不因为一次出错就退回轮询。
   - **模型流式增量 `delta`（P002-T03）**：主循环经 `ModelCaller.stream` 调模型，正文 / 思考增量作为 `delta` 事件（`{session, job, kind: text|thinking|restart, text}`）只推给当前连着的订阅：不进事件日志、不占序号、不带 SSE id，重连不补发；`restart` 表示出错重试、之前的增量作废。整段收完后才落盘、执行工具，并照旧发 `step` / `message` / `activity` / `status`；前端收到这些（或 `caught_up` / `reset`）后在下一次重读时把流式气泡换成持久化消息。用户停止时流立即取消，本次以「已停止」结束。
2. **子 Agent 回报父 Session**：申请线程停在提交前、等用户、出错、结束时，往发起它的 Session 记一条（transcript 的 note + 事件）。父 Session 空闲时**不自动唤醒模型**，用户下一句话时对话 Agent 看得到。界面上回报（和 C024 的「投递失败 / 不投了」通知）是按到达时间排的一张通知卡，不并进上一轮的回复（C006-fix-final-reply，2026-11-04）。
3. **用户说的事实优先于 Agent 的流程状态**：已提交、岗位下线、撤回、不投了，在任何未结束的状态下都接受；正在跑的线程先停下，结束时不覆盖用户定下的状态。Agent 自己的进度状态仍按状态机走。
4. **重试**时按业务键去重，已生效的业务操作直接返回回执。重新生成保留上一次调用和结果原文。鼠标与键盘动作无法凭记录判断是否生效，结果未知时先观察，再补做缺少的部分。
5. **文件只有一张清单**：一个申请能用的文件（原件、附件）在同一张带编号的清单里；上传位置是模型的请求，服务端只校验文件存在，不替模型判断「必填填了没有」。
6. **读回对话时**，对缺少结果的调用向模型说明调用中断、结果未知，要求先观察并核对当前状态。

---

## 9. C030 演进目标（用户确认，2026-11-25）：单 Base Agent + Plugin/Skill/Mode + Depth=2/3 Subagent 树

在 Java 现有技术栈内实施升级版 Option A（不引入 opencode / pi 双进程），将分散的 Session / 投递 / 后续 / 调研运行器统一到一套可插拔的 Base Agent 底座之上。

### 9.1 核心内核：1 个 Engine + PluginChain + 外置 Modes

- **`AgentLoopEngine` + `ToolRegistry` + `PluginChain` + `EventBus`**：所有场景共用同一条模型-工具循环，不同能力通过 Plugin 挂载，不同工作模式通过外置 Mode 规格配置。
- **`PluginChain` Hooks**（对齐 opencode / pi 钩子生命周期）：
  - `prompt`（装配系统提示词与模式策略）
  - `tools`（按当前 Mode 暴露允许的工具集）
  - `context`（构建与裁剪发送给模型的消息视图）
  - `response`（处理模型输出与状态更新）
  - `compaction`（上下文压缩钩子）：P-002 落地为 `CompactionPlugin`（挂在 `context`，排在 Mode `plugins:` 最后）+ `overflow(error)` 钩子——估算达到窗口的自动压缩阈值时写摘要锚点、只发「锚点 + 最近原文」（阈值默认 80%；P-004 T04 起是全局设置 `settings/compaction.yaml`，在上下文面板里选 50% / 65% / 80% / 90%，`GET/PUT /api/settings/compaction`，`CompactionPlugin` 每次调模型前读，改了下一次调模型就生效）；服务商报上下文超长时 `AgentLoopEngine` 让插件强制压缩后重试一次。窗口取 `models.yaml` 的 `assignments.main.context_window`，没写时按模型名取默认值（`ModelPresets.contextWindow`）。断点存 `sessions/<id>/compactions.jsonl`，`transcript.jsonl` 原文不改。上下文明细（P-004 T04）：会压缩的 Mode 另由 `BaseAgent` 接一个只量不改的 `ContextMeterPlugin`（收尾插件之后、用量插件之前），按类别（系统提示词、工具定义、skill 目录、资料与记忆、申请状态、页面快照、压缩摘要、消息）字符估算最终要发的那份，再按服务商报的真实 promptTokens 等比校正，随上下文占用经 `LoopObserver.context(ContextUse)` 存进 `session.md` / `AgentRun.Usage.parts`
  - `toolBefore` / `toolAfter`（工具执行前后的策略拦截、占位符替换、日志与遮值）
  - `on`（监听生命周期与摩擦事件）
- **6 个 Capability Plugins**：
  1. `WebSearch`：搜索与页面正文抽取。**搜索提供方（P-004 T05，照 OpenCode websearch）**：设置浮窗「Web Search」选 `auto`（默认）/ `deepseek` / `exa` / `parallel` / `firecrawl` / `tavily` / `zhipu` / `brave` / `searxng` / `duckduckgo` / `off`（存 `settings/web-search.yaml`，key 存 `settings/.env`，`GET/PUT /api/settings/web-search`、`PUT/DELETE /api/settings/web-search/keys/{id}`）。auto 顺序：DeepSeek `/v1/tools/search`（单独填官方 key 才用）→ Parallel / Exa 公开 MCP（不要 key，每个会话粘住成功过的那家、失败才换）→ Firecrawl 公开 MCP → 填了 key 的 Tavily / 智谱 / Brave → DuckDuckGo → 本机 SearXNG。429 冷却 Retry-After（无则 60 秒）、402 / 432 / MCP `isError` 冷却 15 分钟、401 / 403 不回退直接报哪家 key 无效、设置点名的不回退、全失败把每家原因交给模型；冷却与粘住只在内存。`web_fetch` 后端直读内容不够时先走 DeepSeek `/v1/tools/fetch`（有 key）→ Parallel `web_fetch` → Firecrawl `firecrawl_scrape`，都不行才开 Chrome。提示词里找岗位、读详情走 `web_search` / `web_fetch`，浏览器只用于官网核验、需要登录的站和投递；
  2. `BrowserRead`：只读快照、页面查看、标签页读取；
  3. `BrowserFill` 负责填写、控件操作和编号上传。仅在用户开启 Computer Use 时提供 `computer_use`。坐标、键盘和结构化操作遵守同一提交边界与 C 级隐私要求。
  4. `ApplicationState`：申请字段清单与进度状态（`update_state`、`finish`）；
  5. `Tracking`：台账、轮次、复盘、门户查状态建议、手动结局记录；
  6. `Memory`：直接读写资料/站点/公司记忆与经验检索（`remember`、`search_experience`）。
- **外置 Mode 规格（`resources/modes/*.md`）**：以声明式 Markdown 定义各 Mode（如 `session`、`desktop`、`apply`、`followup` 及各 Subagent Mode）的系统角色、启用 Plugin、约束与工作流策略，不把提示词和工具装配写死在 Java 分支里。
- **P-003 装配与插件收口**：
  - **唯一入口 `AgentLauncher`**（`jobapply.agents`）：Job 线程（投递段、后续段、查状态）和 Session 都经它起运行；每次运行取当前主模型，进程内第一次运行前补预置 skill，给浏览器留一次重连；OpenCode 对话 id 由 `BaseAgent.run` 统一带上（`jobapply-<mode>-<运行 id>`）。
  - **Mode frontmatter 新增**：`needs-job: true`（交给它时必须有 Job，替代代码里的名单）；`templates:`（业务文字模板，`{名字}` 占位）——`apply` 的三段开场白 `opening-chosen` / `opening-skipped` / `opening-resume-first`、`portal-check` 的 `task`、`session` / `apply` 的压缩摘要提示词 `compaction`。用户 storage 里的旧 Mode 缺这些段时用内置同名 Mode 的。
  - **收尾合一 `EndingPlugin`**：每次运行自动接上（不写进 `plugins:`，旧名 `conversation-ending` / `limit-note` 认得但跳过）：到上限加 `limit-note`；结束时对话类 Mode 写回复、子运行不补、申请 Mode 由 `ApplicationStatePlugin` 写进申请状态。用量只由 `UsagePlugin` 读，申请工作台的计数经它回调。
  - **先排简历是结构化标志**：`AgentRun.resumeFirst`（开始时没选简历也没说不用排）决定投递段开始时先不开页，不再按开场白文字判断。
  - **运行态一份 `RunTable`（P-003 C，`jobapply.workflow`）**：`JobThreadService`、`SessionRunner`、`StatusCheckBatch` 各持有一张，每个运行对象（Job / Session / 查状态）一条记录：哪一类（`apply` / `followup` / `session` / `desktop` / `batch` / `single`）、排队或在跑、网站、停止、丢弃、插话、停下时关页 / 挪进回收站、跑的时候到的回报；表由持有它的服务的实例锁保护，循环每一步查的停止 / 丢弃和取插话在记录自己身上。按站限流（同时 N 个、同站 M 个，排在前面的网站满了后面别的网站先走）只有 `RunTable.dispatch` 一份，投递段和批量查状态共用、分开数。一次运行收尾只认自己那条记录（`finish` 按实例移出）：丢弃时记录马上移出（名额立刻放给排队的下一个），旧线程停下时什么都不写；后续段开始前也先看有没有被丢弃。

### 9.2 统一 Job Thread（单线程 Mode 切换）

- 一个岗位的投递段（`apply`）与后续段（`followup`）在界面上是**同一条 Job Thread**；存储是两个 workspace，不合并（P-003 用户确认）：投递段 `runs/<job-id>.json`，后续段 `jobs/<job-id>/followup/transcript.jsonl`。
- 确认已投递后，在同一线程内插入 `SegmentBoundary` 事件并切换为 `followup` Mode。
- **`SegmentBoundaryPlugin`**：在构造模型上下文时自动截断/隔离旧投递段的填表快照与过程噪声，只保留整理好的岗位材料、JD、轮次与边界摘要，既保持前端同一时间线连续可读，又避免旧快照污染后续对话。

### 9.3 Depth = 2/3 单向 Subagent 树与 4 类数据流 / 回传矩阵

Subagent 由 `SubagentExecutor` 调度，只允许父向子单向派生（最大深度 Depth = 2/3，子任务不反过来唤醒或阻塞主线程的无关上下文）：

- **数据流与回传分离原则**：必须区分两条通路——
  1. **共享台账 / 事件直推 UI**：Subagent 在执行过程中直接写入共享的 `JobLedger` / 事件总线，前端实时可见增量状态与折叠卡片；
  2. **向上级 Agent 回传的精简包**：任务结束时只向父 Agent 返回高度精简的结构化摘要（结论、新增条目数、关键 blocker），绝不把大量原始快照、过程日志或抓取全文塞回父对话上下文。
- **4 类核心 Subagent**：
  - **Case A（`web-research`）**：绑定 `projectId + rootSessionId`，负责检索与核实岗位，直接写入 `JobLedger` 并通过 `EventBus` 直推 UI，向父 Session 回传精简候选清单与命中说明。
  - **Case B（Depth-2 `reflect`）**：在投递/填表出现摩擦信号（多次重试、打转提示、人工接力、报错）时于投递后派生，只读 `run-log.jsonl` 与 `fill-report.md`，直接优化本地 Memory / Skills，向上级回传精简优化摘要。
  - **Case C（`portal-check`）**：只读官网门户查状态 Subagent，写出 `portal_check` 与待核准建议，遇到需要登录时记录状态并交由系统汇总处理，向上级 / UI 返回精简核验摘要。
  - **Case D（`resume-match` / `interview-prep`）**：只读个人资料、JD、公司复盘与题库，分别完成简历匹配建议或面试准备清单生成，返回精简结构化结果。
- **浏览器标签页与运行持久化约束**：
  - 需要浏览器的 Subagent 使用独立的 `"sub:" + subRunId` 作为 `TabOwner`，在 `finally` 块中执行 `CLOSE_ALL` 关闭自己打开的全部标签页，不干扰用户或其他并行任务；
  - 每次 Subagent 运行状态与精简结果独立落盘至 `subruns/<subId>.json`。
