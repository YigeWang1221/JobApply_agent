# P-005 交接记录 · 本机 Computer Use

[开发计划](P-005-LocalComputerUse.md) · [任务树](../../dev-tree.md) · [调研依据](../reference/research-computer-use.md)

## 2026-12-14 审计结论与方案调整（路线 A）

对初版 P-005 未提交代码审计并结合 `macair` `s-2026-12-14-001` 实机报错核对后，确认底层协议与采集骨架（`CdpConnection`/`CdpSession`、`DesktopBridge.swift`、`DesktopCapture`/`DesktopInput` 坐标数学、`ToolOutcome` 内存图通路、Settings 开关）可保留复用，但上层存在严重过度防御与无关改动：

- Chrome 侧：`visual.js` 涂灰全部表单控件/SVG/图片、`ChromeSession.visual()` 见 `personal.env` 即丢帧、4 次 DOM 冻结检查、封杀 `<form>` 普通 `<button>` 与图标按钮、`crop`/点击坐标单位错位、禁 `Cmd+A/C/X/V`。
- macOS 侧：整窗涂灰挖洞、360 节点炸图、双次 `inspect()` 严格判等、禁 `Cmd+C/X/V`、`.mouseMoved` 与切窗误判接管（已在 `macair` 实机复现）、全文 `isClassC` 误杀、缺少开发态直跑入口。
- 噪音与重复：10 个 `SKILL.md` 被改弱、未测 Win/Linux 脚本退化、`browser_visual` 残留、`AnthropicChatModel: "OFF"`、`apply-computer-use.md` 整篇复制及 Session 状态机膨胀。

用户已确认采用**路线 A（以现有分支为 Base 做三步手术）**：已按「T01 清理噪音+打通 Chrome → T02 清理 macOS 过度防御+开发态直跑 → T03 架构瘦身插件化 → T04 打包与双场景验收 → T05 性能评估」更新 [P-005-LocalComputerUse.md](P-005-LocalComputerUse.md) 与 `dev-tree.md`，目标是以清晰流畅的 Computer Use 取代 Playwright MCP 作为主力驱动，Playwright MCP 保留为设置备选。以下为初版交接记录留档。

## 2026-12-15 T01 实施与验证记录（待真机 Chrome 验收）

- **已还原无关噪音与修显性缺陷**：
  - 还原 10 个被改弱的 `backend/src/main/resources/playbook/skills/**/*.md` 以及未测的 `appbuild/linux/build.sh`、`appbuild/windows/build.ps1`；
  - 清理 `browser_visual` 死代码（`Views.java`、`frontend/src/chat/process.ts`、`frontend/src/CONTEXT.md`、`ApplicationComputerUseTest.java`）；
  - 移除 `application.yml` 中的 `AnthropicChatModel: "OFF"`，收紧 `ModelFactory.IMAGE_ECHO` 正则；
  - 修复 `CdpConnection` 吞 CDP 错误信息、`BrowserSession.close()` 改用写锁与 `switchComputerUse()` 状态原子性、`ApplicationManualSmoke` 默认写入 `computer-use.yaml`（`enabled: true`）。
- **已重写 Chrome 视觉、输入与多模态链路**：
  - `visual.js` / `ChromeVision` / `ChromeSession`：输出清晰画面，仅精准遮蔽 `input[type=password]`、直接标签命中 C 级/密码词的表单控件，以及 JVM 内存比对 AX 树命中的 `personal.env` 值矩形（明文永不离开 JVM，不再整图作废）；统一点击与 `crop` 的图像像素坐标（常见视口 1:1 CSS 像素，局部 `crop` 保留 Retina 清晰度）；移除 4 次 DOM 冻结校验、`mousedown→mouseup` 中间拦截与 `(-10,-10)` 偏移释放；不再封杀 `<form>` 默认 `<button>`、无文字图标按钮、`iframe` 和 `input[type=file]`；新弹窗与导航在 `visual()` / `snapshot()` 前均等待文档就绪；`ChromeView` 保留正常 URL query（仅隐藏明确凭证参数值）。
  - `input.js` / `ChromeInput` / `BrowserToolPolicy` / `BrowserTools` / `BrowserFillTools`：放开 `Cmd/Ctrl/Meta + A/C/X/V/Z` 与 `Shift+Z`（macOS CDP 附带 Blink `commands`）及多行输入，保持回车与空格拦截；取消 `computer_use` 的必填 `element`/`fact` 限制；`forHistory()` 保留普通输入文本并仅用 `personal.env` 兜底脱敏。
  - `ChatGptResponsesChatModel` / `Conversation` / `AgentLoopEngine` / `JobPagePlugin`：ChatGPT Responses API 走原生 `function_call_output.output` 图片数组（无插话时不拆孤立 `role: "user"`）；工具观察与紧随用户消息安全合并；`openingFrame` 纳入 `plugins.context(view)` 统计并保持 `# 申请状态` 位于上下文尾部。
- **自动化验证**：
  - 前端：`cd frontend && npm run build` → 退出码 0。
  - 后端：`cd backend && JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home JOBAPPLY_APP_CONFIG=/tmp/jobapply-test-no-app.yaml mvn -B clean verify` → 528 个单元测试 + 1 个 `*IT` 场景测试全过（0 失败，0 错误，退出码 0；含新增 ChatGPT Responses `function_call_output` 原生 `input_image` 断言）。
- **真机 Chrome 验收**：未运行（按 `dev-limit.md` 需在用户监控下执行），故 `P005-T01` 保持 `open` 等待真机验证后关闭。

## 2026-12-15 T02 实施与验证记录（待真机文本编辑验收）

- **清晰全窗采集与精准遮蔽（Swift）**：
  - `DesktopCapture.swift` / `DesktopWindow.swift`：去掉整窗涂灰挖洞与 360 节点 / 20 层炸弹，改为 ScreenCaptureKit 清晰全窗采集（macOS 14.2+ 开启 `includeChildWindows = true` 保留下拉菜单/弹窗/Open-Save 面板），仅对 `AXSecureTextField` 矩形画遮罩；保留浏览器、密码管理器及 `.env*`/密钥文件窗口拒绝；去掉双次 `inspect()` 严格判等误杀；`CGWindowListCopyWindowInfo` 按 `kCGWindowLayer == 0` 过滤；放开 `AXTextField` / `AXComboBox` 读值；统一 `crop` 与点击的图像像素坐标；所有异步等待改为 50ms 可取消轮询。
- **自然输入与准确接管（Swift + Java）**：
  - `DesktopInput.swift`：放开 `Cmd+C/X/V/S/F/W/O`、`Opt/Cmd+Backspace/Delete`、`Opt/Cmd/Shift+Arrow*` 以及非提交上下文的 `Return`/`Space`；去掉 `move`/`scroll` 提交词检查与 300 节点 fail-closed 炸弹；事件监听移除 `.mouseMoved`，仅响应真实键鼠点击/按键；切回 JobApply 自身窗口不再误判为接管。
  - `DesktopTools.java` / `DesktopToolsTest.java`：去掉整窗正文 `FieldClassGuard.isClassC` 误杀（保留显式凭证、`FieldClassGuard.withoutClassC` C 级真值/证件号与 `PersonalEnv`/`EnvFile` 真值拦截）；放宽 `inspection` 必填耦合；`forHistory()` 保留普通输入文本并仅对真值做兜底脱敏；新增 `-Djobapply.desktop.socket` 属性回退。
- **修复 IPC 阻塞与开发态独立 Swift 桥**：
  - `DesktopBridge.swift`：脱离 `ShellError` 依赖，保留 `DesktopBridge(backend: Process)` 的 `LOCAL_PEERPID` 校验，新增开发态 `LOCAL_PEERCRED` 同用户校验与指定 socket 路径支持；`accept` 与并发 `readQueue` 解耦，半包连接不再阻塞 `cancel`（实测 `0.1ms` 返回）；循环 `send` 写完响应防大图截断。
  - 新增 `appbuild/macos/desktop-bridge-dev.swift` 与 `appbuild/macos/dev-bridge.sh`（产物在 `/tmp/jobapply-desktop-bridge-dev`，不污染仓库、不重置 TCC 权限，2 秒级编译启动，打印 `JOBAPPLY_DESKTOP_SOCKET=...`）。
  - `DesktopConnection.java`：补 30 秒单次请求总超时，超时先尽力发 `cancel` 再返回错误。
- **自动化验证**：
  - 开发态与完整外壳 Swift 编译：`./appbuild/macos/dev-bridge.sh --build-only` 与 `swiftc -O ... appbuild/macos/JobApply/*.swift` → 退出码 0（0 错误 0 警告）。
  - 后端全量验证：`cd backend && JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home JOBAPPLY_APP_CONFIG=/tmp/jobapply-test-no-app.yaml mvn -B clean verify` → 532 个单元测试 + 1 个 `*IT` 场景测试全过（0 失败，0 错误，退出码 0）。
- **真机「文本编辑」验收**：未运行（按 `dev-limit.md` 需在用户监控下执行），故 `P005-T02` 暂保持 `open`。

## 2026-12-15 T03 实施与验证记录（架构瘦身与插件化收口）

- **Apply 提示词合一与驱动插件动态注入**：
  - 合并 `apply.md` 为唯一、驱动无关的投递提示主干，删除冗余的 `apply-computer-use.md`；
  - 删除 `Modes.application(AgentServices)`，`AgentLauncher.mode` 与 `BaseAgent.apply` 统一加载 `apply.md`；
  - `JobPagePlugin.context(ContextView)` 按 `BrowserFillTools.computerUse()` 向系统提示动态注入简短清晰的 Computer Use 或 Playwright MCP 驱动指引。
- **BrowserEngine 公共层提取**：
  - 新增 `AbstractBrowserEngine`，集中沉淀连接状态机（`state`/`retryLeft`/`listener`/`moveTo`/`retryOnNextUse`）、秘密脱敏（`masked`/`maskedText`/`maskedError`）、`cannotFill` 预检模板与用户开页/切页站点匹配算法；
  - `ChromeSession`（-57 行）与 `PlaywrightSession`（-101 行）改为继承基类，共消除 226 行重复逻辑且保持原有并发锁语义。
- **Desktop Session 插件化与去静态锁**：
  - 删除 `BaseAgent.DESKTOP` 全局静态锁，下沉为 `AgentLauncher` 上的实例级 `ReentrantLock desktopLock`；
  - 新增 `DesktopTools.create(RunContext)` 懒装配工厂，`ToolRegistry` 不再要求外部预注入；
  - 新增 `DesktopPlugin` 并删除割裂的 `modes/desktop.md`：开启本机操作时复用统一的 `session` Mode（完整保留简历、候选池、调研、记忆等能力），仅叠加 `desktop` 工具集与 `DesktopPlugin` 指引及附件加载，同时保留 `SessionRunner` 的停止/接管排队保护。
- **精准底线测试与模块文档同步**：
  - 补充 `ApplicationComputerUseTest`、`BrowserToolsTest`、`CdpConnectionTest`、`DesktopSessionTest` 的底线与插件化断言；同步更新 `agents`/`harness`/`tools` 的 `CONTEXT.md`。
- **自动化验证**：
  - 后端：`cd backend && JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home JOBAPPLY_APP_CONFIG=/tmp/jobapply-test-no-app.yaml mvn -B clean verify` → 540 个单元测试 + 1 个 `*IT` 场景测试全过（0 失败，0 错误，退出码 0）。
  - 前端：`cd frontend && npm run build` → 退出码 0。
  - Swift 开发态桥：`./appbuild/macos/dev-bridge.sh --build-only` → 退出码 0。
- **待用户确认项**：默认驱动开关暂维持现状（未擅自改为默认开启 Computer Use），待真机验收通过后由用户决定是否切换默认主力驱动。

## 当前实施范围（初版留档）

原生窗口用 macOS 外壳执行，投递默认使用 Playwright MCP，在「设置 → 通用 → 投递时使用 Computer Use」开启后直接绑定 Chrome 目标页。工具结果中的脱敏画面只在内存进入下一次模型请求。开启时投递循环不注册或调用 Playwright MCP，关闭时不提供 `computer_use` 或浏览器截图。开关保存在当前数据目录的 `settings/computer-use.yaml`。投递运行中或浏览器正在执行调用时，切换返回 409。切换后保留 Chrome 页面，如需沿用当前页，在工作台「把标签页交给 Agent」中重新选择。

## 同一份 App 的实机验收

使用支持图片与工具调用的主模型。macOS 14 及以上支持原生窗口截图，macOS 13 仅提供 AX，无法完成看图验收。由用户在「系统设置 → 隐私与安全性」中为 JobApply 开启「辅助功能」和「屏幕录制」，若系统提示则重开 App。

1. 在 Session 选「本机操作」，请它在文本编辑中新建未保存文稿，写三条面试准备事项并调整顺序。移动窗口后继续，核对至少一次基于新图的坐标操作、双击选词、拖选、滚动和按键。输入中点「停止并接管」，自己改一句后点「继续操作」，确认保留修改、没有重复输入或按键残留。
2. 先在关闭时验证原有 Playwright 路径，再开启 Computer Use 并确认保存、重新连接以及模型可用工具里有 `computer_use`，没有 `browser_click`、`browser_press_key` 或 Playwright MCP 会话。原生 select 和日期框仍有直连辅助，自绘面板让模型看图逐步操作。在投递工作台选择简历并使用日常 Chrome。让另一个标签页保持在前台，在真实招聘控件上核对一次 `computer_use` 观察、按坐标操作和重新读回。登录或验证码由用户完成。检查字段、来源、待核对项以及最终的 `prep.awaiting_review`，页面留给用户亲自提交。
3. 两项分别记下实际效果、接管次数和未通过项。只用脱敏文字，保留调用类型和核对结论，不附画面或私人内容。只走了结构化控件操作时，仍需补验看图与坐标动作。

## 验证

- Java 25 的 `mvn -B clean verify` 首轮有一项默认目录断言失败，本机已选的数据目录覆盖了测试期望的默认值。把同一份 `backend/src` 和 `pom.xml` 放入临时工作目录，指定临时 `JOBAPPLY_APP_CONFIG` 后重跑，528 项单元测试及 1 项场景测试通过，无失败、无跳过。调整假标签页序号后，单独复跑 `ApplicationComputerUseTest` 5 项通过。
- 用模拟模型检查两种投递首轮请求、工具和图片，用回环 WebSocket 检查目标页路由、裁剪图坐标换算、按下和释放、新帧及旧帧拒绝。默认分支使用原有的假 MCP 服务。没有连接真实 Chrome 或真实模型。
- `npm run build`、`./appbuild/build.sh macos`、App 签名和 DMG 校验通过。使用安装包自带的 Java 和后端，在临时数据目录核对开关默认关闭、保存、重启后仍开启和切回，过程中无浏览器连接。已更新本机应用程序目录中的 JobApply，未启动桌面窗口。
- 未运行真实模型、原生应用接管、Chrome 真实投递、Windows 和 Linux 打包。两项实机验收及性能记录保留待验。

## 可交给另一台 Mac 上 ChatGPT 的验收提示

> 请用你的 Computer Use 操作 JobApply 的界面，检查 JobApply 自己能否看图操作。禁止用 Playwright、浏览器扩展、MCP、脚本或直接操作申请表代替 JobApply。没有真实申请资料时先做原生应用测试，投递项标为未测。权限、登录、验证码和最终提交都交给我。
>
> 在 JobApply 的 Session 选「本机操作」，请它在文本编辑中新建未保存文稿，写三条虚构的面试准备事项，再把第二条移到第一条。中途让我停止并修改一句，恢复后看它是否保留修改。不要覆盖或保存文件。
>
> 先在「设置 → 通用」确认投递开关关闭时原工具可用，再开启 Computer Use，重启确认保存。只用我指定的岗位、简历和当前 Chrome 中已登录的申请页。在工作台把该标签页交给 Agent，让另一个标签页保持前台。请 JobApply 先观察，按图操作一个可撤销的自绘控件，再读回结果，始终停在最终提交前。遇到提交或不确定的操作就停下。
>
> 汇报实际看到的动作名、前后画面编号、字段是否核对、接管结果及卡点，不复制输入正文、账号、原图或简历。区分你操作 JobApply 的步骤和 JobApply 自己的工具回执。只有结构化工具或只有截图，均不能判定看图操作通过。无法确认的进程或工具信息写「未核实」。

**T05 待实机跑通后记录**。每个场景分别记录模型与档位、冷启动或已连接、模型轮次和等待、工具耗时、主动运行总时长、人工等待与纠正次数。按对话过程和用量记录核对轮次，工具结果已有 `startedAt` 和 `ms`。单独记下人工接管区间，避免计入主动运行。缺少独立计时的数据标为未测，不把总时长减去工具耗时直接算作模型耗时。尚无可比实机样本，不报告提速或预设优化方向。
