**系统架构在线图解：** [portfolio.wangyige1221.website/job-apply-agent-details/overview](https://portfolio.wangyige1221.website/job-apply-agent-details/overview/)

# JobApply

**JobApply 是一个在本机运行的求职 Agent，负责岗位调研、简历匹配、申请填写和投递后的跟进。** 它复用用户日常 Chrome 的登录状态，填好申请并停在最终提交前。Chrome 默认使用 Playwright MCP。需要模型看图操作时，在「设置 → 通用」开启「投递时使用 Computer Use」。岗位、材料、对话与复盘保存在本地工作区。

用户准备求职资料、说明方向，在需要时补充信息，并亲自完成登录和最终提交。每个岗位都有独立工作台，从选简历到准备面试都围绕同一份岗位记录展开。

[求职工作流](#求职工作流) · [模型驱动的工具循环](#模型驱动的工具循环) · [资料与经验复用](#资料与经验复用) · [技术实现](#技术实现) · [设计借鉴](#设计借鉴) · [版本演进](#版本演进) · [本地运行](#本地运行)

## 求职工作流

JobApply 用 **Project** 组织求职方向与资料，用 **Session** 保存调研对话或发起 macOS 本机操作，用 **Job 工作台** 处理单个岗位的申请和后续。侧栏按这些关系提供入口，便于在调研对话和已打开的工作台之间切换。

### 调研对话整理候选岗位

调研 Agent 根据求职要求搜索职位、读取 JD、核实官网招聘信息，并将岗位加入候选池。它结合个人画像和求职偏好说明岗位要求与匹配情况，保留 JD 快照和调研备注，供工作台继续使用。

在 macOS App 中，Session 还可以切换到「本机操作」，让 Agent 在指定原生窗口里工作。比如在「文本编辑」新建一份面试准备清单，调整条目顺序并保留未保存的文稿。点击「停止并接管」后可以自行修改，点「继续操作」时 Agent 会先查看窗口里的最新内容。

### 岗位工作台完成简历匹配与填写

申请 Agent 在工作台中比较已有简历与当前 JD，给出匹配排名和修改建议。用户确认简历后，默认按 Playwright MCP 结构快照填写；开启 Computer Use 后走纯视觉路线——用 `computer_use` 的 `overview` 看全页概览、`scroll_to` 直跳区块、`batch` 一次执行一屏内的连续点击与输入，批尾自动稳定抓图核对（文件上传走 `browser_file_upload`，C 级 `{KEY}` 走 `browser_type`）。工作台按读回结果维护填写报告，多份申请各自独立运行。

JobApply 将简历选择放在工作台，是因为匹配结论属于具体岗位：同一个 Session 可以找到多个岗位，但每个岗位需要的经历重点和简历版本不同。工作台在材料准备阶段延迟打开招聘页面，直到需要浏览器操作时再建立标签页；选定的简历立即进入本次文件清单，下一次工具调用即可上传。

### 后续对话记录 OA、面试与复盘

JobApply 在用户告知已提交后，在原工作台开启独立的后续对话，沿用岗位与简历信息，记录 OA、面试轮次和复盘。后续 Agent 将题目与经验汇总到题库和公司记录，投递过程仍保留在工作台中供回看。

![JobApply 进度视图示意](docs/images/dashboard-demo.png)

*历史界面原型，使用虚构数据；[申请总表示意](docs/images/applications-demo.png)。*

## 模型驱动的工具循环

招聘网站的页面结构、控件和交接时机各不相同。JobApply 将下一步操作交给模型根据页面与工具结果决定，由 Java Harness 负责消息组装、工具执行、状态保存和任务调度。Spring AI 提供模型与工具协议，项目自己的 `AgentLoopEngine` 与 `BaseAgent` 控制每轮调用。

```mermaid
flowchart LR
    input["用户要求与运行时补充"] --> context["资料、Skills 索引、对话、当前状态"]
    context --> model["模型选择下一步"]
    model --> tools["执行工具调用"]
    tools --> result["返回回执与新观察"]
    result --> context
    model --> reply["回复用户"]
    tools --> handoff["ask_user / finish：保存并交回用户"]
```

`AgentLoopEngine` 每轮调用模型，依次执行工具调用，再把结果送入下一轮。`AgentLauncher` 统一装配调研、本机操作、申请、后续及子任务。外置 Mode（`session`、`apply`、`followup` 以及 `web-research`、`reflect`、`portal-check`、`resume-match`、`interview-prep`，其中本机操作以 `DesktopPlugin` 挂载进 `session`）用 frontmatter 声明工具集、插件和是否需要岗位，用模板提供开场白、压缩摘要提示词与查状态任务文本。`SubagentExecutor` 隔离深度受限的单向子任务。浏览器错误作为工具结果返回，供模型调整操作。

`PluginChain` 在上下文、响应和结束等钩子上挂接通用能力：`UsagePlugin` 记录每次调用的 Token 与缓存命中，`CompactionPlugin` 在上下文达到设定阈值（默认占窗口的 80%）或模型报超长时生成摘要锚点（原始对话完整保留），`EndingPlugin` 统一处理到达工具上限、用户停止与正常结束时的收尾说明。模型输出以流式方式推送，正文与思考在界面上逐字出现，整段收完后再落盘并执行工具。

模型通过 `ask_user` 请求缺失信息，通过 `finish` 结束本次填写并生成报告。Harness 保存对话和工具结果，在用户回复后接着运行。运行中发送消息时，选择「插话」会在下次调用模型前加入对话，选择「排队」会等本轮运行结束再发送。本机操作暂停时保留排队消息，等用户主动继续。

实现：[AgentLoopEngine](backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java)、[ModelCaller](backend/src/main/java/jobapply/harness/runtime/ModelCaller.java)、[AgentLauncher](backend/src/main/java/jobapply/agents/AgentLauncher.java)、[BaseAgent](backend/src/main/java/jobapply/agents/BaseAgent.java)、[PluginChain](backend/src/main/java/jobapply/harness/plugins/PluginChain.java)、[CompactionPlugin](backend/src/main/java/jobapply/harness/plugins/CompactionPlugin.java)、[EndingPlugin](backend/src/main/java/jobapply/harness/plugins/EndingPlugin.java)、[预置 Modes](backend/src/main/resources/modes)。

### 申请状态连接计划、填写结果与报告

长表单需要持续记录哪些字段已填、哪些已核对、哪些仍缺信息。JobApply 用一份 `ApplicationState` 保存当前阶段、计划、字段清单和决定，并在每次模型请求的末尾附上最新状态。

模型通过 `update_state` 整理字段与下一步计划；Harness 根据填写和读回结果更新字段状态。工作台侧栏与填写报告读取同一份状态，使模型看到的待办与用户看到的进度对应起来。已经完成的区域在上下文中压缩为概要，尚未完成的字段保留值、来源和待处理原因。

实现：[ApplicationState](backend/src/main/java/jobapply/domain/ApplicationState.java)、[StateView](backend/src/main/java/jobapply/harness/context/StateView.java)。

### 消息与页面反馈按轮组织

`Conversation` 将内部对话转换为 Spring AI 消息，按调用 ID 配对工具请求和结果。旧页面快照缩减为操作记录。窗口和页面图像只随下一次模型请求发送。调用中断时会补上结果未知的说明，恢复后先重新观察，避免重复输入。

JobApply 将稳定的职责和操作说明放入 system prompt，将资料、上传文件编号、Skills 索引与站点经验放入任务上下文。工具名称、参数 Schema 和说明通过 Spring AI 随请求发送。对于需要回传思考内容的 OpenAI 兼容协议，`Conversation` 保留最近一条用户消息之后的思考元数据，支持带工具调用的连续推理。

实现：[Conversation](backend/src/main/java/jobapply/harness/context/Conversation.java)、[FillContext](backend/src/main/java/jobapply/harness/context/FillContext.java)、[ModelFactory](backend/src/main/java/jobapply/config/ModelFactory.java)。

### Skills 按需提供控件操作方法

JobApply 在上下文中列出 Skill 名称和用途，由模型通过 `read_skill` 加载所需正文。Skills 保存申请表、级联选择、日期控件、重复经历和文件上传等操作方法；浏览器工具负责执行操作，返回可选项、读回值和未完成原因。

这层分工把控件经验从主提示词中拆出：主提示词说明任务与判断原则，Skill 说明具体操作方法。Skill 按页面特征组织（自绘下拉、滚轮日期、只读级联、可重复条目、多步向导、登录交接、投递额度、页面加载等待等），不按公司或招聘系统写攻略；控件脚本放在 `resources/browser/*.js`，控件辅助工具返回状态码、简短事实和选项原文，并指向对应 Skill。模型通过 `remember` 更新记忆或替换 Skill 段落，将一次申请积累的方法留给后续任务。

用户也可以在设置中导入外部标准 `SKILL.md`（目录或 zip，含 `references/`），并对每个 Skill 启用、停用或删除。Skill 自带的 `scripts/` 由 `run_skill_script` 执行：只运行已启用 Skill 目录内的脚本，子进程环境变量从空构造，不带任何密钥，并有超时与输出截断。

实现：[SkillCatalog](backend/src/main/java/jobapply/harness/context/SkillCatalog.java)、[SkillLibrary](backend/src/main/java/jobapply/harness/context/SkillLibrary.java)、[SkillScriptRunner](backend/src/main/java/jobapply/tools/SkillScriptRunner.java)、[预置 Skills](backend/src/main/resources/playbook/skills)、[MemoryWriter](backend/src/main/java/jobapply/memory/MemoryWriter.java)。

## 资料与经验复用

### 分层资料保留事实与出处

JobApply 将求职资料分为来源、证据、事实和画像四层。来源层保留原件与登记信息，证据层关联成果依据，事实层保存经历和项目内容，画像层概括技能与求职方向。概要与来源引用保留同一段经历的上下文，便于按需读取详细材料。

`ProfileResolver` 按“本次回答 → 当前 Project → 父 Project → 基础资料”的顺序解析事实。同一份基础经历可以服务不同求职方向，当前项目的覆盖值决定本次采用的表达。

JobApply 将站点操作经验、公司记忆和通用教训分别保存。申请上下文读取当前公司的记忆与通用教训，调研上下文读取通用教训，Skills 则提供可复用的操作方法。

实现：[ProfileResolver](backend/src/main/java/jobapply/memory/ProfileResolver.java)、[MemoryWriter](backend/src/main/java/jobapply/memory/MemoryWriter.java)。

### 本地 RAG 检索跨岗位经验

模型通过 `search_experience` 查找历史填写回答、面试题和复盘，并获得片段出处，供新申请和面试准备使用。JobApply 用本地 ONNX 模型生成向量，以 `SimpleVectorStore` 保存索引；Markdown 保留完整记录和归属关系，检索结果可以追溯原文。

实现：[ExperienceIndex](backend/src/main/java/jobapply/memory/ExperienceIndex.java)、[ExperienceSources](backend/src/main/java/jobapply/memory/ExperienceSources.java)。

## 技术实现

```mermaid
flowchart TB
    ui["React 工作区"] <-->|REST / SSE| api["Spring Boot"]
    api --> runners["调研、本机操作、申请、后续任务"]
    runners --> loop["统一 BaseAgent / AgentLoopEngine"]
    loop <--> model["Spring AI · 模型协议"]
    loop --> tools["资料、Skills、岗位与复盘工具"]
    loop --> browser{"投递时使用 Computer Use？"}
    browser -->|关闭 · 默认| mcp["Playwright MCP"]
    browser -->|开启| cdp["Java WebSocket 直连 CDP"]
    loop --> desktop["desktop · Swift 操作 macOS 原生窗口"]
    mcp <--> chrome["用户的 Chrome · 共享登录、独立标签页"]
    cdp <--> chrome
    tools <--> files[("本地资料与运行记录")]
    loop --> rag["经验检索 · ONNX + SimpleVectorStore"]
    rag <--> files
    runners --> files
```

### 共享 Chrome 登录，按任务调度申请

「设置 → 通用 → **投递时使用 Computer Use**」决定所有 Chrome 任务的连接方式。安装包同时包含两种驱动，一次只使用一种。多个岗位共享登录状态，可以并行填写。

| 开关 | Chrome 连接方式 | 投递工作台 |
| --- | --- | --- |
| 关闭（默认） | Playwright MCP | 使用结构快照、控件引用与表单工具，模型不接收浏览器截图 |
| 手动开启 | Java 通过 WebSocket 直连 Chrome CDP | 纯视觉主线：模型通过 `computer_use`（`overview` 全页概览、`scroll_to` 纵向直跳、`batch` 批动作与单步键鼠）操作并核对，仅保留 `browser_file_upload` 与限定 C 级 `{KEY}` 的 `browser_type`，不启动或调用 Playwright |

#### 实测效率对比：Playwright MCP vs Chrome Computer Use

基于本机脱敏投递日志（`runs/*.json`，`base64_hits = 0`）统计。在为 Chrome Computer Use 引入 **`overview` 全页概览 + `scroll_to` 直跳 + `batch` 批动作 + `512k` 上下文窗口**后，模型轮次与 Token 消耗相比初版单步视觉及传统 Playwright MCP 均明显下降：

| 方案与口径 | 模型轮数 | 工具调用 | Token 消耗 | 上下文 / 压缩 | 端到端耗时 |
| --- | ---: | ---: | ---: | --- | --- |
| Playwright MCP（历史完整填表 `n=23` 中位数） | 56 轮 | 63 次 | 2.56M | 默认窗口 | — |
| Playwright MCP（同 Moka 站单次） | 33 轮 | 40 次 | 1.24M | 默认窗口 | — |
| Computer Use 初版（Moka 从零填 10+ 卡片，单步 + 128k） | 394 轮 | 398 次 | 27.22M | 128k / 压缩 1 次 | ~25 分钟 |
| **Computer Use 优化版（Moka 差异核对 + 修补 + 保存回读，512k）** | **21 轮** | **25 次** | **0.77M** | **46k / 512k（0 次）** | **~5 分钟** |

- **效率变化**：相对 Playwright 历史中位数，轮数 **↓ 62.5%**、工具调用 **↓ 60.3%**、Token **↓ 69.8%**（对比同 Moka 站 Playwright 亦下降 ~37%）；相对 Computer Use 初版，`overview` + `scroll_to` + `batch` 消除大量盲滚与空转 `observe`，耗时从 **~25 分钟降至 ~5 分钟**，Token 从 **27.22M 降至 0.77M**。
- **轻量与隐私**：截图仅在内存中随当轮请求流转，不落盘 Base64；优化版单次运行日志仅 **114 KB**（初版 394 轮亦仅 914 KB），后端 JVM（`-Xmx384m`）常驻内存稳定在 ~600 MB。

> 口径说明：Playwright 基线取自本机 42 次历史运行中的 23 次完整填表（覆盖 Moka、得物、飞书、小红书、B 站、网易、牛客等）；Computer Use 初版为空白简历从零填写 10+ 张卡片，优化版为同页差异核对、定点修正与重载回读，后续将补充空白新站完全同口径对比。

**切换前先停止正在运行的投递，或等它结束。** 浏览器仍在执行调用时也无法切换。成功切换后，JobApply 保存设置、断开旧连接并清除标签页绑定，Chrome 中的页面保持打开。要接着填已有表单，在工作台点「把标签页交给 Agent」，重新选择那一页。连接失败时会显示原因，不会自动切换驱动。

两种模式下，调研、后续和查状态都只读，不使用视觉操作。开启后，投递工作台按 `targetId` 识别标签页，按 CDP `sessionId` 请求该页截图、发送输入。切换前台标签页不会改变输入目标。Session 的「本机操作」独立于这个开关，由 macOS 外壳控制前台鼠标和键盘，同一时刻仅允许一个本机任务操作。

申请、Session 和批量查状态各用一张 `RunTable` 管理运行态，统一处理总并发、同站点限流、排队与收尾。站点名额已满时可以推进其他站点的任务，丢弃运行中的岗位会立即让出名额。

批量查状态通过 SSE 推送每个岗位的进度；遇到需要登录或无法读取的官网，界面保留入口，用户可以在自己的 Chrome 中打开该页，登录后单独重查。

可查看[开关接口](backend/src/main/java/jobapply/api/ComputerUseSettingsController.java)、[任务调度](backend/src/main/java/jobapply/workflow/RunTable.java)、[岗位线程](backend/src/main/java/jobapply/workflow/JobThreadService.java)、[驱动切换](backend/src/main/java/jobapply/tools/BrowserSession.java)、[Playwright 会话](backend/src/main/java/jobapply/tools/PlaywrightSession.java)、[CDP 连接](backend/src/main/java/jobapply/tools/CdpConnection.java)、[原生窗口桥接](appbuild/macos/JobApply/DesktopBridge.swift)。

### 本地文件保存对话，事件流更新界面

JobApply 用 Markdown 与 YAML 保存资料和岗位记录，用 JSON / JSONL 保存运行状态、对话、压缩断点、用量与事件，用 CSV 导出台账（台账与标签在锁外去抖异步生成）。存储格式变化时，`StorageMigration` 在启动时做一次幂等迁移，改前先备份到 `storage/.migrations/`。后台任务独立于页面订阅运行，`RuntimeEvents` 通过 SSE 推送消息和工具进度，并按事件序号支持短暂断线后的补发；缓冲过期时，前端重新读取已保存的状态。

坐标、键盘与表单操作都受最终提交限制，见 [SubmitGuard](backend/src/main/java/jobapply/harness/policies/SubmitGuard.java) 和 [SubmitWords](backend/src/main/java/jobapply/harness/policies/SubmitWords.java)。[FieldClassGuard](backend/src/main/java/jobapply/harness/policies/FieldClassGuard.java) 和 [SnapshotRedactor](backend/src/main/java/jobapply/harness/policies/SnapshotRedactor.java) 保护 C 级敏感字段。模型只使用 `{KEY}` 占位符，本机表单工具写入对应控件时才从 `personal.env` 取值替换。

启用 Chrome 视觉投递或使用 Session 本机操作时，所选主模型会收到经过本机隐私检查的目标窗口或标签页画面。无法可靠遮蔽敏感区域时，系统只返回可用的局部画面或结构信息，必要时请用户接管。图像不存入对话、事件、日志或报告。搜索服务只接收搜索请求所需信息，经验嵌入计算在本机完成。

| 部分 | 技术 |
| --- | --- |
| 后端与模型接入 | Java 25、Spring Boot 4.1.1、Spring AI 2.0.1；OpenAI 兼容与 Anthropic 协议 |
| Chrome 操作 | 默认 Playwright MCP 0.0.83，开启 Computer Use 后由 Java 25 WebSocket 直连 Chrome CDP |
| 原生应用操作 | macOS App 通过 Swift 外壳操作指定窗口 |
| 前端 | React 19.3.1、TypeScript 7.0.2、Vite 8.3.4 |
| 文档解析 | Apache Tika 4.1.0 |
| 经验检索 | ONNX Runtime、multilingual-e5-small、SimpleVectorStore |
| 桌面打包 | macOS：Swift / WKWebView；Linux / Windows：jpackage 构建脚本 |

依赖定义：[backend/pom.xml](backend/pom.xml)、[frontend/package.json](frontend/package.json)。

系统架构的交互式图解见 [在线版](https://portfolio.wangyige1221.website/job-apply-agent-details/overview/)：总览、后端分层、Agent 运行时、端到端流程、状态与数据、问题与分歧共 6 页。

## 设计借鉴

**OpenMAIC：用户交接与事件续接。** JobApply 参考 OpenMAIC 课堂导演的 `cue_user` 机制，通过 `ask_user` 结束本次运行、请求补充信息，并在收到回复后续接对话。JobApply 还借鉴了 OpenMAIC 将运行与 SSE 读者分离、按序号补发事件的设计，采用本地文件保存状态、内存缓冲保存实时事件。

出处：[导演循环](https://github.com/THU-MAIC/OpenMAIC/blob/dff201b49857918885cc5ebadb4a8af254b6ae9d/lib/chat/pi/director-loop.ts)；落地：[AgentLoopEngine](backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java)、[RuntimeEvents](backend/src/main/java/jobapply/workflow/RuntimeEvents.java)。

**Deep Agents：共用循环与按需加载。** JobApply 参考 Deep Agents 通过 `create_agent` 组装不同 Agent 的方式，用统一的 `BaseAgent` 与 `AgentLoopEngine` 配合 `PluginChain` 和外置 `Mode` 驱动不同任务。JobApply 也借鉴了它的 Skills 按需加载、工具中断结果补齐和子任务回报机制。

出处：[Agent 组装](https://github.com/langchain-ai/deepagents/blob/3e7d5faa9d275beb3d54f11266aac3c60e3d50b9/libs/deepagents/deepagents/graph.py)、[工具结果补齐](https://github.com/langchain-ai/deepagents/blob/3e7d5faa9d275beb3d54f11266aac3c60e3d50b9/libs/deepagents/deepagents/middleware/patch_tool_calls.py)；落地：[AgentLoopEngine](backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java)、[Conversation](backend/src/main/java/jobapply/harness/context/Conversation.java)、[JobThreadService](backend/src/main/java/jobapply/workflow/JobThreadService.java)。

**Hermes：记忆更新与运行时插话。** JobApply 参考 Hermes 的分节提示词组织外置 `Mode`（如 `apply.md`），采用轻量循环驱动工具执行，并通过 `MemoryWriter` 实现 add / replace / remove 记忆更新和 Skill 段落替换。JobApply 还参考 Hermes 的 `_pending_steer` 与 OpenMAIC 的 `agent.steer`，通过收件箱在下一次模型调用前注入用户消息。

出处：[主循环与 steer](https://github.com/NousResearch/hermes-agent/blob/e5dad4ac57ad11d39fe18b1ac895c0e0ae5b6494/run_agent.py)、[Memory 工具](https://github.com/NousResearch/hermes-agent/blob/e5dad4ac57ad11d39fe18b1ac895c0e0ae5b6494/tools/memory_tool.py)；落地：[apply.md](backend/src/main/resources/modes/apply.md)、[RunControl](backend/src/main/java/jobapply/harness/runtime/RunControl.java)、[MemoryWriter](backend/src/main/java/jobapply/memory/MemoryWriter.java)。

**[SillyTavern（酒馆）](https://github.com/SillyTavern/SillyTavern)：分层资料的设计启发。** 项目作者从对酒馆的研究中获得“上层概要、下层资料、引用按需展开”的思路，将它用于 JobApply 的资料组织：画像提供概要，事实与证据保留细节，来源记录指向原件。这是资料组织方式的借鉴，具体落地见 [ProfileResolver](backend/src/main/java/jobapply/memory/ProfileResolver.java) 与 [SourceInventory](backend/src/main/java/jobapply/memory/SourceInventory.java)。

## 版本演进

**v1.0.0 基线**：C030 将多套循环收敛为单一 `AgentLoopEngine` + `BaseAgent` + `PluginChain` + `ToolRegistry`，支持 `storage/modes/` 外置 `Mode` 覆盖与热加载，并引入 `SubagentExecutor`；C031 完成 Claude / Notion 风格界面。详见 [agent_runtime.md](docs/system-design/agent_runtime.md) 与 [归档索引](docs/dev-plans/archive/INDEX.md)。

**P-002 运行时体验与扩展**（[计划](docs/dev-plans/P-002-RuntimeUxPhase2.md)）：

- 设置页新增「用量」面板，按全部 / 30 天 / 7 天展示 Token、缓存命中率、日历热力图与模型分布；
- 模型输出流式推送（OpenAI 兼容、Anthropic、ChatGPT Responses），停止时立即取消；
- Session 与申请工作台默认在上下文占用达到 80% 时自动压缩，对话区以可折叠分隔条标出断点；
- 外部 Skill 导入与启停管理，以及不带密钥的 `run_skill_script`。

**P-003 架构清理**（[计划](docs/dev-plans/P-003-PluginSkillRefactor.md)）：

- `AgentLauncher` 统一装配各入口，业务文本移入 Mode 模板，结束逻辑合并为 `EndingPlugin`；
- 控件脚本拆为 JS 资源并返回结构化回读结果，预置 Skill 按页面特征扩充到 16 个；
- `RunTable` 收敛运行态与调度，批量查状态改为 SSE 推送并支持需登录岗位重查；
- 存储去掉双轨字段，`Job.extra` 强类型化，`StorageMigration` 自动迁移存量数据；前端工作台与样式按域拆分。

**P-004 设置、用量与搜索**（[已验收，5/5](docs/dev-plans/archive/P-004-handoff.md)）

- 设置以浮窗打开，悬停在用量热力图和概览卡片上可查看明细。
- Session 和投递工作台显示上下文占用。点开面板可查看各类 Token 估算并调整全局自动压缩阈值。
- 运行中可以选择「插话」或「排队」，在「设置 → 通用」里修改默认方式。
- 「设置 → Web Search」支持自动选择、指定搜索提供方或关闭搜索。找岗时优先用 `web_search` 和 `web_fetch`，需要官网核验、登录、页面交互或读取失败时再用 Chrome。

**P-005 本机 Computer Use**（[计划](docs/dev-plans/P-005-LocalComputerUse.md) · [验证记录](docs/dev-plans/P-005-handoff.md)）

- Chrome 侧走纯视觉主线：通过 Java 25 WebSocket 直连日常 Chrome CDP，提供 `overview` 全页概览、`scroll_to` 纵向直跳、`batch` 批动作与动作后稳定抓图，移除冲突的 DOM 填表工具，保留编号上传与 C 级 `{KEY}` 通道；已通过真实投递实测（优化后 21 轮 / 0.77M tokens / ~5 分钟，日志 114 KB 且 `base64_hits = 0`）。
- macOS 侧以 `DesktopPlugin` 挂载进统一 `session` Mode，保留简历/搜索/记忆能力；已修复自身点击误判接管，待真机复测原生应用。
- 同安装包内与 Playwright MCP 互斥切换（运行期 409 保护）。

两条底线保持不变：最终提交始终由用户完成，C 级敏感字段在模型上下文中只以 `{KEY}` 占位符出现。任务状态见 [dev-tree.md](dev-tree.md)。

## 本地运行

源码运行需要 JDK 25、Maven、与项目 Vite 版本兼容的 Node.js、npm，以及开启远程调试的 Chrome。默认模式在开发环境按需用 `npx` 启动 Playwright MCP，桌面安装包自带运行依赖。

```bash
# 终端 1：在仓库根目录执行
# macOS Homebrew 用户：非交互 shell 下显式选择 JDK 25
export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home
cd backend
mvn -B -DskipTests package
java -jar target/jobapply-0.0.1-SNAPSHOT.jar
```

```bash
# 终端 2：在仓库根目录执行
cd frontend
npm ci
npm run dev
# 打开 http://127.0.0.1:5173
```

首次使用：

1. 在「设置 → 模型」添加提供方，分配主模型与辅助模型。主模型需要支持工具调用，Chrome 视觉投递和 macOS 本机操作还需要图像输入。在「设置 → 用量」查看用量和缓存命中率，在「设置 → 运行」管理外部 Skill。
2. 在资料页上传简历，整理并确认事实与画像；按需求建立 Project。
3. 在日常使用的 Chrome 打开 `chrome://inspect/#remote-debugging`，开启远程调试并按提示允许访问。若要按图投递，在「设置 → 通用」手动开启「投递时使用 Computer Use」。
4. 新建 Session 描述求职目标，选择岗位进入工作台，确认简历后开始填写。已有登录好的申请表时，可在工作台把该标签页交给 Agent。登录、验证码和最终提交均由用户完成。

JobApply 的后端默认监听 `127.0.0.1:8080`，通过前端开发服务器的 `/api` 代理接收请求。数据目录可在设置中选择；未指定时，以上启动方式使用仓库根目录下的 `storage/`。

桌面构建入口位于 [appbuild/](appbuild/README.md)，产物输出到 `releases/`。macOS 使用 WKWebView 承载工作区，Linux 与 Windows 的构建脚本使用 jpackage 打包运行环境，并通过默认浏览器打开工作区。

**操作 macOS 原生应用需要从 JobApply App 启动。** 在 Session 选择「本机操作」，按系统提示为 JobApply 开启辅助功能与屏幕录制权限。窗口截图需要 macOS 14 或更高版本。Chrome 投递在岗位工作台使用，独立于 Session 的「本机操作」。
