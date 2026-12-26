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

## 2026-12-15 首轮实机验收反馈与 P0/P1 修复记录

- **首轮实机验收结果（脱敏汇总，macOS 27.0 / 主模型 `deepseek-v4.1-flash`）**：
  - **V1~V5 全部通过**：驱动开关与运行期 409 互斥正常；后台标签页无痕操作、不抢焦点不移鼠标；真实看图（`1270×682`）操作自绘控件准确；长表单填报停在提交前；日志 `base64_hits = 0` 且提交/敏感区守卫生效。
  - **V6 失败、V7 阻塞（P0）**：`DesktopInput.swift` 向 `.cghidEventTap` 注入 `.leftMouseDown` 会使 `.hidSystemState` 左键计数 +1，导致 `click` / `double_click` / `drag` 100% 误判为「用户已接管」。
  - **上下文窗口回退（P1）**：`ModelPresets.contextWindow()` 未匹配 `deepseek-v4` / `gpt-6`，回退到 `128,000` 导致中途过早压缩。
  - **无签名 TCC 假开启（P1）**：本地无签名 / 无 Apple Developer 证书时 ad-hoc 重打包改变 CDHash，系统设置界面仍显示已开启但 `AXIsProcessTrustedWithOptions` 返回 `false`。
  - **性能基线（留待 `P005-T05` 处理）**：场景 B 实测 394 轮 / 398 次工具调用（含 `observe` 92 次、视觉 `scroll` 65 次、单框 `browser_type` 78 次）/ 27.22M tokens / ~20–25 分钟，磁盘与进程内存占用健康。
- **本次已完成修复（P0 + P1）**：
  - **P0 假接管修复**（`appbuild/macos/JobApply/DesktopInput.swift`、`DesktopWindow.swift`）：新增 `DesktopInput.hasHumanInput(since:current:injectedLeftClicks:)`，按自身点击次数扣除 `.cghidEventTap` 注入的 `.leftMouseDown` 增量（允许 0..N 异步到账窗口、回绕安全），其余按键/右键/中键严格比对；`Receipt` 回传 `injectedLeftClicks`，`DesktopWindow.perform()` 在动作稳定后校验无人工接管并用最新系统计数刷新 `human` 与 `owner`。
  - **P1 上下文窗口补齐**（`ModelPresets.java`、`ModelSettingsService.java`、`ModelSettingsController.java`、`frontend/src/api.ts`、`ModelSettings.tsx`）：`deepseek-v4` 固定默认 `512_000`，`gpt-6` 默认 `400_000`；设置页「模型 → 用途分配」新增可选「上下文窗口（可选）」输入框（留空发 `0` 显式清空回退模型默认，填写时校验 `4096..10000000`，未传字段仍沿用 `keepWindow` 兼容旧调用方）。
  - **P1 无签名 TCC 体验**（`DesktopWindow.swift`、`appbuild/macos/build.sh`）：辅助功能权限提示补充「若系统设置里已显示开启，请先点 `-` 删除旧条目再 `+` 重加并重启」；`build.sh` 保持默认 `-` ad-hoc 签名开箱即用，同时支持通过 `JOBAPPLY_CODESIGN_IDENTITY` 可选指定本地证书。
  - **残留清理**：删除本文档初版 ChatGPT 验收经与旧测试记录；松绑 `JobPagePlugin`、`BrowserTools`、`DesktopPlugin` 过度保守话术；收掉 `DesktopTools` 对普通文本的 `CREDENTIAL`/`withoutClassC` 整窗误杀与通信失败强制 `Ending.Waiting`（只守 `.env`/`personal.env` 真值与 `{KEY}` 底线）；清理 `DesktopInput.swift` / `DesktopWindow.swift` 打字逐字焦点判等误杀、冗余接管校验、`ref` 4pt 严苛位移拒绝及啰嗦报错文案；删掉 `DesktopSessionTest` 与 `DesktopToolsTest` 中的冗余自嗨测试。
  - **T05 纯视觉提速与收口**：
    - `BrowserTools.java` / `JobPagePlugin.java`：开启 Computer Use 时移除 `browser_fill_form` / `browser_select_option` / `browser_set_date`，消除 DOM 工具与视觉点击冲突；仅留 `browser_file_upload` 与限定用于 C 级 `{KEY}` 的 `browser_type`。
    - `BrowserToolPolicy.java` / `ChromeVision.java` / `visual.js` / `BrowserSession.java` / `BrowserFillTools.java`：`computer_use` 新增 `action=batch`（1–20 步 `actions[]` 批动作，含 `wait`，每步底线检查、首错即停并报已完成步数）、写动作后 220ms 稳定等待、全页脱敏缩略图 `action=overview`（带左侧 CSS `scrollY` 标尺与当前视口高亮，含 `personal.env` 全页遮蔽）与 `action=scroll_to` 纵向直跳；核实 `AgentLoopEngine.images.clear()` 确保每轮只带最新一轮观察图。
- **自动化验证**：
  - Swift 开发态桥与完整外壳编译：`./appbuild/macos/dev-bridge.sh --build-only` 与 `swiftc -O -target arm64-apple-macos13.0 ... appbuild/macos/JobApply/*.swift` → 退出码 0；`DesktopInput.hasHumanInput` 15 项断言通过。
  - 前端：`cd frontend && npm run build` → 退出码 0。
  - 后端：`cd backend && JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home JOBAPPLY_APP_CONFIG=/tmp/jobapply-test-no-app.yaml mvn -B clean verify` → 542 个单元测试 + 1 个 `*IT` 场景测试全过（0 失败，0 错误，退出码 0）。
  - macOS 全量打包（`./appbuild/build.sh macos`）与 V6/V7 实机复测：未运行。

## 2026-12-15 T05 纯视觉优化实测对比（脱敏日志统计）

基于本机真实求职投递日志（`runs/*.json`，严格脱敏，`base64_hits = 0`），验证引入 **`overview` + `scroll_to` + `batch` + `512k` 上下文窗口**后的效率变化：

| 方案与测试口径 | 模型轮数 | 工具调用 | Token 消耗 | 上下文与压缩 | 端到端耗时 |
| --- | ---: | ---: | ---: | --- | --- |
| Playwright MCP（历史完整填表 `n=23` 中位数） | 56 轮 | 63 次 | 2.56M | 默认窗口 | — |
| Playwright MCP（同 Moka 站单次记录） | 33 轮 | 40 次 | 1.24M | 默认窗口 | — |
| Computer Use 初版（Moka 从零填 10+ 卡片，单步 + 128k） | 394 轮 | 398 次 | 27.22M | 128k，触发 1 次压缩 | ~25 分钟 |
| **Computer Use 优化版（Moka 差异核对 + 修补 + 保存回读，512k）** | **21 轮** | **25 次** | **0.77M** (`772,857`) | 46k / 512k（9%，0 次压缩） | **~5 分钟** |

- **对比 Playwright 历史中位数（`n=23`）**：模型轮数 `56 → 21`（↓ 62.5%）、工具调用 `63 → 25`（↓ 60.3%）、Token `2.56M → 0.77M`（↓ 69.8%）；对比同 Moka 站 Playwright 单次记录分别下降 36.4% / 37.5% / 37.8%。
- **对比 Computer Use 初版**：消除大量逐屏盲滚（初版 65 次 `scroll`）与空转看图（初版 92 次 `observe`），端到端耗时由 ~25 分钟降至 ~5 分钟，Token 由 27.22M 降至 0.77M。
- **资源与隐私**：截图仅内存流转不落盘 Base64；本次运行日志仅 `114 KB`（初版 394 轮 914 KB），后端 JVM（`-Xmx384m`）常驻内存稳定在 ~600 MB。
- **口径说明**：Playwright 基线统计自本机 42 次历史运行中的 23 次完整填表（覆盖 Moka、得物、飞书招聘、小红书、B 站、网易、牛客等）；Computer Use 初版为空白在线简历从零填 10+ 张卡片，优化版为同页差异核对、定点修正与重载回读验证，后续可在空白新站补充完全同口径对比。

## 2026-12-26 实机复测确认

用户确认 macOS 原生应用实机测试已通过，P-005 全部任务完成，与 `dev-tree.md` 一致。上文各节中的「待真机验收」「未运行」是当时的记录，以本节为准。
