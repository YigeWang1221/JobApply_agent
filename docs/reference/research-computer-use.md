# JobApply 的 Computer Use 调研

2026-12-14 · P-005 选型参考 · Playwright MCP 调用链对照提交 `b6fe779`

施工参考见[ChatGPT、Claude 和 Claude Code 本机安装包与官方源码对照](research-agent-design.md#p-005-computer-use)，其中列出了可核对的窗口操作、输入中断、标签页分发和截图回传路径。

## 结论

[P-005](../dev-plans/P-005-LocalComputerUse.md) 在同一安装包里提供两种互斥的 Chrome 驱动。**设置中的 Computer Use 默认关闭**，沿用 Playwright MCP、原提示和结构化工具，投递时不提供 `computer_use` 或网页截图。用户手动开启后，所有 Chrome 连接改由 Java 25 通过 WebSocket 直连用户日常使用的 Chrome，使用 Chrome DevTools Protocol（CDP）。此时不启动、注册或调用 Playwright MCP。只有投递工作台从首次观察岗位页开始给模型画面，用 `computer_use` 看图、操作、再观察。调研和查状态在两种模式下都保持只读。

设置会持久保存。投递正在运行或浏览器正在执行调用时，切换请求返回 HTTP 409。空闲切换时断开旧连接，保留用户的 Chrome 和标签页。下一次操作前重新连接并绑定目标，先观察当前状态，不重放此前的输入。连接失败时明确提示，不自动切换驱动。Session 的「本机操作」独立于 Chrome 开关，由 `desktop` 工具通过 Swift 操作用户指定的 macOS 原生窗口。

例如，开启 Computer Use 后，简历上传生成两段教育经历，两个输入框都叫「结束日期」。模型先对照画面上的学校、卡片位置和日期框，点开相应的自绘日期面板，再根据新画面选中日期。系统读回该段日期，核对相邻卡片没有被改动。无障碍树（AX）辅助定位、遮蔽和核验。动作发出、页面改变和字段核对通过要分开记录。

下文第 1、2 节比较外部产品，第 3 节起说明本项目的实现选择与验收依据。实机结果见 [P-005 交接](../dev-plans/P-005-handoff.md)。

## 1. 新 ChatGPT 快在哪里

### 1.1 先读对速度数字

与描述最相符的是 OpenAI 在 2026-12-14 发布的 **Skydive**，首发于 macOS 的 ChatGPT 桌面应用。[发布说明与评测](https://openai.com/index/meet-skydive/)和[使用说明](https://learn.chatgpt.com/docs/features/skydive)给出了以下区别。

| 指标 | 对照与结果 | 可得出的结论 |
| --- | --- | --- |
| 屏幕出现新信息，到模型根据新信息点击 | 都用 GPT-6.1 Terra。相对旧 ChatGPT Computer Use 的 Fast 档，Skydive Default 快 17 倍，Fastest 快 26 倍 | 对连续视觉交互很重要。单次反应时间不代表整份申请耗时 |
| OSWorld 2.1 桌面任务 | 同一模型，准确率相近，单项约 11 分钟降到 2 分钟，超过 5 倍 | 在厂商的桌面任务集上，整项工作也明显加快。没有同时测 Claude Code、agy 或 JobApply |
| 用户看到的光标移动 | 可以另调光标速度，用户能中途接管 | 演示里的鼠标速度不能当成模型推理或页面加载速度 |

**尚无依据给各家排速度名次。** 上述对照来自 OpenAI 自测。没有找到把 Skydive、Claude Code 和 agy 放在相同招聘站、相同登录状态和相同验收标准下的公开测试。

### 1.2 已公开的工程机制

| 环节 | Skydive 披露的做法 | 对 JobApply 的意义 |
| --- | --- | --- |
| 观察 | 连续发送可见桌面视频，动作尚未结束时也能看到变化 | 可借鉴「动作进行中就开始观察」。例如在上传开始前订阅表单变化，在解析结束后把新字段交给模型 |
| 推理与控制 | 重做实时图像和音频输入的推理链路，以及模型和本机之间的控制软件。语音以音频 token 直接输入 | 模型相同也能有很大差异。仅更换模型名或点击库不能复现整套链路 |
| 人机协作 | 运行中可以改口、接管和停止 | JobApply 可沿用插话、排队、停止和登录交接。长动作需要清楚显示哪些已经生效 |
| 动作检查 | 快速初筛，可疑项再进入更深入的判断，检查在动作生效前完成 | 现有提交拦截、字段校验必须继续在执行前生效，不能等操作后用截图判断是否越线 |

来源见 [OpenAI 技术说明](https://openai.com/index/meet-skydive/)、[Terra 系统卡第 10 节](https://deploymentsafety.openai.com/gpt-6-1-terra/skydive)和 [Mac 使用说明](https://help.openai.com/en/articles/20001745-using-skydive-on-your-mac)。OpenAI 未在上述资料中给出视频帧率、编码、帧差算法、是否并用 DOM、是否使用 Playwright 或每项优化的独立贡献。网站响应和渲染时间仍然存在。

### 1.3 公开接口能做到什么

- **结构化浏览器工具。** [OpenAI 的 BrowserToolset 驱动规范](https://developers.openai.com/api/docs/guides/tools-computer-use-sdk-drivers)支持标签页、页面文本、元素引用、表单、截图和局部放大。可按根节点与深度读取局部树，坐标动作另行开启。应用负责浏览器会话和目标有效性。JobApply 取用其中的目标绑定和局部观察思路。
- **原生 Computer Use。** [Responses API](https://developers.openai.com/api/docs/guides/tools-computer-use) 让模型返回一个 `computer_call`，里面是有序的 `actions[]`。应用执行允许的动作，捕获结果并用相同 `call_id` 返回 `computer_call_output` 和截图。第一轮可能只请求截图。模型生成完动作、浏览器执行成功、字段核对成功要分别判断。
- **代码执行。** [OpenAI 开源示例](https://github.com/openai/openai-cua-sample-app)把 Playwright 或 PyAutoGUI 放在持久运行环境里。模型可以在一次调用里操作多项并检查结果。JobApply 可以借鉴固定的批处理能力。把任意 JS 或控制脚本交给模型执行会绕开现有操作边界。
- **实时桌面。** [GPT-6.1 Terra 的公开模型页](https://developers.openai.com/api/docs/models/gpt-6.1-terra)列出图片输入，不支持音频和视频输入。截至调研日，未找到提供 Skydive 同等连续视频控制的公开接口。把多张图片塞进普通请求仍需按轮等待。
- **其他 OpenAI 产品。** [ChatGPT agent](https://openai.com/index/introducing-chatgpt-agent/)在虚拟电脑上组合文本浏览、视觉浏览、API 和终端。[桌面 Computer Use](https://learn.chatgpt.com/docs/computer-use)有自己的一套应用权限和平台差异。两者均不能证明 Skydive 内部使用相同实现，也不能直接接管 JobApply 的本地标签页。

## 2. Claude Code、agy 和其他 Agent 怎么做

### 2.1 Claude Code 把浏览器与桌面分开

| 入口 | 已证实的实现 | 借鉴价值 |
| --- | --- | --- |
| [Claude Code CLI 的 computer-use](https://code.claude.com/docs/en/computer-use) | 内置 MCP 服务。交互式 CLI 的桌面路径要求 macOS 14+，同机一次一个会话持有控制锁。这个入口对浏览器仅查看，网页任务优先用专用 Chrome 通道 | 桌面权限和网页填写能力要分开看 |
| [Claude Code 与 Chrome](https://code.claude.com/docs/en/chrome) | `claude --chrome` 或 `/chrome` 连接扩展，复用已登录浏览器，按会话管理标签组，登录和验证码交人处理 | 和 JobApply 现在的标签归属、共享登录、人工接力非常接近 |
| [Claude Code Desktop](https://code.claude.com/docs/en/desktop#choose-between-the-browser-and-the-chrome-extension) | 内嵌 Browser 使用独立资料目录，需要日常登录态时可用 Chrome 扩展 | 建内嵌浏览器会改变用户登录和同步方式，不适合作为本项目默认路径 |
| [Claude API Browser Use](https://platform.claude.com/docs/en/agents-and-tools/tool-use/browser-use-tool) | 客户端执行，支持无障碍树、ref、表单、截图和标签页。一轮多动作按序执行，首错停止，余项逐个返回未执行，可在批尾附观察结果 | 这份公开协议直接说明如何减少往返，同时保留每个动作的结果。不能据此认定 Claude Code 内部逐项使用同一协议 |

Claude Code 的发布记录还有几个很具体的改动。它[移动 Chrome 指令以复用提示缓存](https://github.com/anthropics/claude-code/releases/tag/v2.1.302)，[断线重连后先检查页面再决定是否重复动作](https://github.com/anthropics/claude-code/releases/tag/v2.1.319)，并有 [`browser_batch` 批量工具](https://github.com/anthropics/claude-code/releases/tag/v2.1.326)。[2.1.332](https://github.com/anthropics/claude-code/releases/tag/v2.1.332) 减少启用前的上下文占用，[2.1.340](https://github.com/anthropics/claude-code/releases/tag/v2.1.340) 让 macOS 15+ 支持后台操作。后台操作不代表能同时控制多个桌面会话。

Anthropic 在[工具选型指南](https://platform.claude.com/docs/en/agents-and-tools/tool-use/tool-combinations)里明确推荐网页表单优先使用 Browser Use。通用桌面操作通常每批都需要新截图，可能更慢。

### 2.2 agy 是 Google Antigravity CLI

[Google 的 `/browser` 文档](https://antigravity.google/docs/commands/browser/)和[不同入口对照](https://antigravity.google/docs/browser/)把两条路径写得很清楚。

| 入口 | 浏览器如何运行 | 值得借鉴的点 |
| --- | --- | --- |
| **agy CLI**、对应版本 IDE | 主 Agent 委托独立上下文的浏览器子 Agent。CLI 通过 `npx` 启动 Chrome DevTools MCP，连接同机开启远程调试的 Chrome 144+ | 静态内容可以直接读取。复杂交互的页面树与截图可以留在子任务里，主会话只收结论 |
| **Antigravity App 内置浏览器** | 已启用该功能的个人账号使用侧栏浏览器，具备独立持久化登录资料、专属标签并发、停止接管、登录后续接 | 文档说明浏览器子任务默认使用 Gemini Flash，降低高档模型用量。这里的独立资料目录与本项目要求不同，不能直接照搬 |

agy 的 Chrome 通道能读无障碍树、截图、整表填写、上传文件和处理对话框。Google 还支持[单个元素截图](https://antigravity.google/docs/screenshots/)。能为用户录制操作过程，并不证明模型以连续视频做推理。开源 [Chrome DevTools MCP v1.16.0](https://github.com/ChromeDevTools/chrome-devtools-mcp/releases/tag/chrome-devtools-mcp-v1.16.0)已有局部无障碍快照和[按 pageId 指定页面](https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/chrome-devtools-mcp-v1.16.0/skills/chrome-devtools/SKILL.md)的能力。Google 没有在上述资料中承诺 agy 每次运行都使用该版本或该组合。

### 2.3 另外两种路线

- [Gemini Computer Use](https://aistudio.google.com/docs/computer-use)由模型看图返回动作，应用把归一化坐标换成当前视口坐标，再用 Playwright 等工具执行并回传截图与网址。换模型时要处理坐标基准和确认协议的差异。
- [Browser Use 1.0 的工程复盘](https://browser-use.com/posts/browser-use-1-0)将许多离散操作改为持久 Python 会话，允许一轮完成多个操作。该项目早在 2025 年已转向直接 CDP，2026 年的整版收益不能归给这次驱动切换。对 JobApply，值得取用的是减少串行等待和保留工作状态，原样开放任意代码不符合当前边界。

### 2.4 有可比数据吗

[Browser Use 的对照实验](https://github.com/browser-use/browser-harness#compared-with-other-browser-tools)在 2026-10-14 用相同 Codex CLI 0.144.6、GPT-6 Luna、相同推理档和判分器，关闭联网搜索，分别连接同类全新云 Chrome。运行 BU Bench V2.1 前 100 题，以下摘取三组。[原始数据](https://browser-use.com/benchmarks/coding-agent-browser-tools.json)

| 工具 | 每题中位输入 Token | 每题中位耗时 | 平均分 / 100 | 满分率 |
| --- | ---: | ---: | ---: | ---: |
| Playwright MCP 0.0.83（与旧版对照提交相同） | 440 万 | 8.3 分钟 | 60.0 | 11% |
| Chrome DevTools MCP 1.10.1 | 670 万 | 8.7 分钟 | 61.0 | 11% |
| Browser Harness CLI + Skill | 210 万 | 9.0 分钟 | 60.4 | 11% |

输入最少的一组用时并没有最短。作者报告相对 Browser Harness 的配对评分差异置信区间均包含零，耗时没有给置信区间。这是工具厂商的单次对照，没有原生视觉桌面组，也没有本机求职表单。它能提醒我们分别衡量时间、成本和质量，不能证明哪个驱动在 JobApply 一定更快。

## 3. JobApply 如何把画面变成动作

### 3.1 观察与模型循环

[AgentLoopEngine](../../backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java) 继续负责模型调用、工具分发和停止。执行器把动作回执与新观察交回同一条对话。[Conversation](../../backend/src/main/java/jobapply/harness/context/Conversation.java) 在下一次模型请求中附上经处理的图像，标明观察来源。开启 Computer Use 后，工作台从第一次观察申请页开始提供图像，模型可以用 `computer_use` 的 `observe` 重新查看，用 `move`、`click`、`double_click`、`drag`、`scroll`、`type` 或 `key` 操作。视觉动作和结构化写入后都要重新观察。普通调研和状态查询维持只读。

| 目标 | 观察与输入 | 接管与并发 |
| --- | --- | --- |
| Chrome 开关关闭（默认） | Playwright MCP 沿用原有文字快照和控件编号，投递走结构化工具 | 按岗位区分页面，共享日常 Chrome 的登录状态 |
| Chrome 开关开启 | [CdpConnection](../../backend/src/main/java/jobapply/tools/CdpConnection.java) 通过 `ws://127.0.0.1:9222/devtools/browser` 直连日常 Chrome。按 `targetId` 附加到页面，截图、AX 和输入指令共用该页的 [CdpSession](../../backend/src/main/java/jobapply/tools/CdpSession.java) 和 `sessionId` | 共享用户自己的 profile 和登录。不同岗位各自持有目标页，另一标签页在前台时也能向原页发送输入。同网址和标签页重排不改变归属 |
| Session `desktop` 的 macOS 原生窗口 | [DesktopTools](../../backend/src/main/java/jobapply/tools/DesktopTools.java) 经私有 Unix 域套接字调用 [Swift 外壳](../../appbuild/macos/JobApply/DesktopBridge.swift)。按应用和实际窗口取 AX、截图与输入目标 | 共享一套桌面鼠标键盘，一次仅一个任务操作。窗口移动、附属对话框出现或用户切换目标后重新定位 |

开启 Computer Use 后，投递页由 [ChromeVision](../../backend/src/main/java/jobapply/tools/ChromeVision.java) 用 `Page.captureScreenshot` 取得目标页视口。模型用最新画面编号 `frame` 发出一次动作。点击或拖动的坐标从图片左上角按像素计算，执行器按裁剪原点与缩放比例还原到页面视口的 CSS 像素。原生窗口则按屏幕逻辑点执行。目标变化或画面过期时先重新观察。

停止时中断后续动作、释放已按下的输入，保留部分完成或结果未知的事实。用户接管后读回当前内容，再决定下一步，避免重复输入或上传。

[开发边界](../../dev-limit.md) 同时约束图像和文本。处理画面时保护密钥与 C 级明文，无法可靠排除时要说明原因，只用安全局部、已脱敏的结构信息或请用户处理。图片仅在内存里传递，原图和 Base64 都不进入持久化对话、日志、事件或报告。[运行事件](../../backend/src/main/java/jobapply/workflow/RuntimeEvents.java)和[界面视图](../../backend/src/main/java/jobapply/api/Views.java)只展示安全摘要。

### 3.2 Chrome 如何核对投递结果

[ChromeComputer](../../backend/src/main/java/jobapply/tools/ChromeComputer.java) 面向同一个目标页执行观察和输入。[ChromeView](../../backend/src/main/java/jobapply/tools/ChromeView.java) 从 AX 读取角色、名称和层级，用关联的 DOM 节点生成控件编号 `ref`。[SnapshotIndex](../../backend/src/main/java/jobapply/tools/SnapshotIndex.java) 提供字段和祖先区域信息。视觉定位可以处理没有独立 `ref` 的自绘图标或日历。页面重绘后，旧坐标和旧编号都需要重新核对。

- **提交与隐私。** 坐标、按键、结构化操作和确认框都要在操作前执行提交检查，见 [SubmitGuard](../../backend/src/main/java/jobapply/harness/policies/SubmitGuard.java)。不得替用户完成最终提交。模型没有任意脚本执行权。C 级字段只经受控的结构化填写传 `{KEY}`，在送入目标页前才替换，通用输入不解析秘密。
- **表单辅助。** 模型可根据当前画面选择 [BrowserFillTools](../../backend/src/main/java/jobapply/tools/BrowserFillTools.java) 提供的批填、日期、下拉或编号上传。上传后观察解析结果，核对被网站改写的内容。文件路径由系统按岗位和编号解析。
- **报告与交接。** [ApplicationStatePlugin](../../backend/src/main/java/jobapply/harness/plugins/ApplicationStatePlugin.java) 根据 `FillEvent`、来源与字段读回结果区分已填、已核对和待确认。点过或输过不能直接记作已核对。通过 `ask_user` 处理需要人工介入的步骤，`finish` 后保留页面与填写报告，停在 `prep.awaiting_review`。

### 3.3 与外部协议的关系

本项目用现有 Java 工具调用和图像回传实现逐轮决策。OpenAI 原生 `computer_call` 的动作批次及其[确认协议](https://developers.openai.com/api/docs/guides/tools-computer-use-integration#handle-user-confirmation-and-consent)属于另一种模型接口。工作台能显示动作事件，也不能据此认定模型在看连续视频。验收时要追踪模型收到哪一张图、据此操作哪个目标，以及操作后实际观察到什么。

## 4. 默认驱动的历史对照

以下是 `b6fe779` 使用本机 [MCP 0.0.83](https://github.com/microsoft/playwright-mcp/blob/v0.0.83/README.md) 的代码追踪结果，历史并发实验见[并发浏览器调研](research-concurrent-browser.md)。P-005 的两种驱动都保留后台并发与共享登录。这里的请求数和等待时间只用于理解当时的实现，当前两种模式的性能都需要实测。

- **截图落盘。** 按 [MCP 0.0.83 依赖版本](https://raw.githubusercontent.com/microsoft/playwright-mcp/v0.0.83/package.json) 对应的 `playwright-core` 提交 `e8149b8257d32dcf8f72573ecc43e72439da7080`，[`screenshot.ts`](https://github.com/microsoft/playwright/blob/e8149b8257d32dcf8f72573ecc43e72439da7080/packages/playwright-core/src/tools/backend/screenshot.ts#L64-L78) 登记文件结果，[`response.ts`](https://github.com/microsoft/playwright/blob/e8149b8257d32dcf8f72573ecc43e72439da7080/packages/playwright-core/src/tools/backend/response.ts#L109-L129) 写入文件。收到图片后再在 Java 中遮蔽，已无法阻止原图先写盘。因此要从采集环节开始在内存中处理图像。
- **重复观察和错误信息。** 旧版等待工具的说明称不带快照，实际执行后又读取了一次。部分日期和下拉错误中的 `needDay` 或 `options` 在脱敏后重新构造异常时丢失。两者都可能导致模型重复探索，旧版未测量实际影响。
- **等待。** 该版本的 [click 实现](https://github.com/microsoft/playwright/blob/e8149b8257d32dcf8f72573ecc43e72439da7080/packages/playwright-core/src/tools/backend/snapshot.ts#L60-L88) 调用 [waitForCompletion](https://github.com/microsoft/playwright/blob/e8149b8257d32dcf8f72573ecc43e72439da7080/packages/playwright-core/src/tools/backend/utils.ts#L18-L52)，默认先等 500 ms，随后还可能等待导航或网络请求。[常规直接输入](https://github.com/microsoft/playwright/blob/e8149b8257d32dcf8f72573ecc43e72439da7080/packages/playwright-core/src/tools/backend/keyboard.ts#L88-L109) 和批填没有统一套用这一等待。新路径的等待行为须单独测量。
- **请求数。** 旧版在已连接、无重试的典型路径下，逐个填写 10 个独立文本框约发 40 次本机 `tools/call`，一次批填约发 4 次。[Playwright 批填](https://github.com/microsoft/playwright/blob/e8149b8257d32dcf8f72573ecc43e72439da7080/packages/playwright-core/src/tools/backend/form.ts) 内部仍逐项操作。这些数字既不能换算为模型轮次，也不能用来估计 CDP 调用数或实际提速。后续的 [MCP 0.0.87](https://github.com/microsoft/playwright-mcp/releases/tag/v0.0.87) 增加修订号与变化摘要，仍返回全页。比较输入大小时应以真正送入模型的内容为准。

## 5. 验收与测量

### 5.1 同一个安装包上的两项实机验证

先核对同一安装包里的 Chrome 开关。默认关闭时，原有 Playwright MCP 投递可用，工具列表里没有 `computer_use`。空闲时开启并保存，确认旧连接释放，重启后仍保留选择，重新绑定后 JobApply 没有启动或调用 Playwright。投递运行中和浏览器执行调用时分别尝试切换，确认两次请求都返回 HTTP 409 且设置不变。连接失败时应显示原因并保留已选驱动。两种模式下都要检查调研和查状态的只读范围。

用户在场监控，用能看图、能调用工具的模型操作真实应用。下面两项视觉验收都应有首次图像、模型基于该图的坐标操作、后续新观察和实际结果。只看到工具名或结构化填写成功，无法证明视觉操作生效。

| 场景 | 核对重点 |
| --- | --- |
| 原生应用 | 在「文本编辑」新建未保存的文稿，写入并调整条目。移动窗口后能重新定位。用户在输入中途停止、修改并继续，结果无重复文字或按键残留 |
| 真实投递（开启 Computer Use） | 在用户已登录的日常 Chrome 中让另一标签页保持前台。模型在岗位页按图点击和输入，处理重复经历、自绘控件或上传解析，再读回相关字段。核对另一页未被操作、填写报告与页面相符，最终提交留给用户 |

### 5.2 功能跑通后再看性能

对一个 Job 分开计模型等待、浏览器工具用时、其他处理和人工等待。工具总时长已包含底层请求和网页等待，不能二次相加。不同 Job 并行时另看每小时完成多少份可审阅申请。

#### 根据测量结果选优化

| 看到的现象 | 再考虑的优化 | 注意事项 |
| --- | --- | --- |
| 大量模型轮次只写一个字段 | 提高现有批填的使用率，批尾合并观察。导航、联动、上传解析、失败和用户介入处重新观察 | [Anthropic 的批处理经验](https://claude.com/resources/articles/best-practices-for-computer-and-browser-use-with-claude)只建议合并相互独立的输入。不要并发点击同一页 |
| 工具时间主要花在等页面 | 按日期面板出现、选项可用、解析完成等可观测条件等待。可在本地边执行边观察变化，只把有用结果送回模型 | 不能全局关掉等待，否则可能读到解析前的旧值。方案也不要求把网站流程写死 |
| 全页太长、旧图多 | 优先交互控件、局部子树和必要的截图。保持稳定的提示与工具定义前缀，测缓存命中和重取次数 | 保持目标归属与裁剪坐标准确，记录是否增加了重新观察次数 |
| 大量时间在模型往返 | 比较轻量浏览器上下文、模型推理档、长连接或增量续接。独立验证每一项 | [Responses WebSocket](https://developers.openai.com/api/docs/guides/websocket-mode)是降低轮间开销的选项。现有上下文会裁旧页面、替换状态、做压缩，不能无条件追加旧历史。长连接本身也不会提供视频推理 |
| 单份速度可接受，多份互相影响 | 检查目标页绑定、各页等待、站点并发和后台节流 | 比较总吞吐、串页、抢焦点和移交成功率。不能用一份申请的速度代替并发体验 |

**比较方法。** 以通过两项功能验收的 Computer Use 为基线，分别试批处理、等待或传输改动。每次只变一个因素，固定模型和推理档、任务起点、资料与填写要求，区分冷启动和已连接状态。记录到达提交前的比例、字段需人工纠正数、用户补充次数、主动运行中位耗时及长尾、模型轮次、调用数、输入和输出 Token。少量样本直接列每次结果。真实岗位不为跑分重复上传或重复写入，可用已有案例和用户监督下的不同实际申请补充证据，注明不同站点不能严格配对。

从 [AgentLoopEngine 的工具计时](../../backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java)和 [UsagePlugin 的用量记录](../../backend/src/main/java/jobapply/harness/plugins/UsagePlugin.java)开始核对。采样只记录耗时、次数与状态，避免收集个人字段、原图或完整页面。

本调研覆盖厂商公开资料、固定版本依赖源码和项目调用链。调研时没有读取个人工作区数据或运行日志，未运行真实浏览器操作、模型调用、性能基准、应用构建或测试。本文不作为实机验收记录。
