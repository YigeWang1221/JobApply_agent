# P-005 · 本机 Computer Use（取代 Playwright MCP 为主力 + macOS 原生应用）

2026-12-14 · 分支 `P005` · **以现有 `P005` 底层资产为 Base 做三步手术（路线 A）**。进度见[任务树](../../dev-tree.md)，审计与验证记录见[交接](P-005-handoff.md)。

依据包括[用户确认的开发边界](../../dev-limit.md)、[调研报告](../reference/research-computer-use.md)、[本机安装包与官方源码对照](../reference/research-agent-design.md#p-005-computer-use)、[运行时](../system-design/agent_runtime.md)、[工作流](../system-design/workflow.md)和[界面设计](../system-design/ui.md)。

## Goal

做出真正好用、流畅的 **Computer Use**，在日常 Chrome 投递中**取代 Playwright MCP 作为主力驱动**（Playwright MCP 仅保留为设置里的可选回退项），并支持操作 macOS 原生应用。

用户用自然语言交代任务，Agent 看到**真实清晰**的目标窗口画面，自己决定下一步（看图操作鼠标键盘或调用必要的结构化辅助），再根据新画面和读回结果继续；用户随时可以停止、接管、插话并继续。

**必须通过两项真机验收**：
1. **真实 Chrome 投递**：在用户日常使用的 Chrome 里，由 Computer Use 主驱动完成一份真实招聘申请（含自绘控件 / 日历 / 下拉 / 重复经历或简历上传解析），核对字段并停在 `prep.awaiting_review`。
2. **macOS 原生应用**：在真实窗口（如「文本编辑」）中完成新建未保存文稿、写作、调换顺序，中途停止接管修改后继续，无重复输入或按键残留。

## 设计原则（2026-12-14 审计纠偏）

严格对齐 `AGENTS.md`（先跑通、不过度防御、不为安全把系统改坏、插件化装配进统一 Agent Loop）：

1. **只守 `dev-limit.md` 底线，彻底拿掉“致盲式”过度防御**：
   - **画面清晰**：发给模型的图片只在内存中传递、不落盘/不进日志，且**保持清晰可读**。Chrome 仅遮蔽 `input[type=password]` 与自身 label/name 命中 C 级字段词表的输入框矩形（以及页面中真实渲染出的 `personal.env` 值所在区域），绝不涂灰全部控件/SVG/图片，绝不用 `\d{6}`、长 URL 或整页正文误杀，也绝不因 AX 脱敏就丢弃整张截图。macOS 原生窗口原样采集清晰画面（含子窗口/弹窗），仅遮蔽 `AXSecureTextField` 并在窗口指向 `.env*`/密钥文件时拒绝观察，去掉 360 节点上限。
   - **提交拦截精准不误杀**：仅在 `click` / `double_click` 发出前做一次目标元素/对话框的 `SubmitWords` 硬提交词检查；不做全页 DOM 冻结检查、不在 `mousedown` 与 `mouseup` 之间二次拦截、不对 `move`/`scroll` 跑提交检查；不把 `<form>` 内默认 `type="submit"` 的普通 `<button>`、无文字图标按钮（日历箭头/`×`/下拉三角）或 `iframe` 一刀切封杀。
   - **键盘与历史自然可用**：只拦可能触发提交的回车与空格，放开 `Cmd+A/C/X/V/Z`、方向/删除键与多行输入；不抹除模型刚输入的普通文本历史。
   - **坐标系统一**：截图缩放尺寸与 `crop`/点击坐标使用同一套坐标基准，模型无需猜测视口 CSS 像素。
2. **单线程执行不抢占，架构插件化不割裂**：
   - 投递工作台（`apply`）直接由单个 `AgentLoopEngine` 循环驱动绑定的 Chrome 标签页（不同岗位各持 `targetId` 按并发上限运行，互不抢页）。
   - macOS 原生桌面全局只有一套键鼠焦点，始终单线程独占执行；以插件/串行工具形式接入 Session，不把 Session 撕成丢掉简历与搜索能力的互斥孤岛。
   - 接管判定只响应显式停止或明确冲突，不把 1 像素 `.mouseMoved` 或切回 JobApply 发插话误判为接管。
3. **保留已有底层资产，拒绝重复造轮子**：
   - 复用当前分支已写好的 `CdpConnection` / `CdpSession`、`DesktopBridge.swift` / `DesktopConnection`、ScreenCaptureKit/CGEvent 骨架、`ToolOutcome` 内存图片通路与 Settings 开关；
   - 还原顺手改乱的无关文件（10 个 `SKILL.md`、未测的 Win/Linux 构建脚本、`browser_visual` 残留、`AnthropicChatModel: "OFF"`）；
   - 跑通真机后收口重复代码（合并两份 `apply*.md`、抽出 `PlaywrightSession`/`ChromeSession` 公共层、抽薄 `SessionRunner`）。

## Scope 与施工顺序（路线 A 三步手术）

### T01　清理无关噪音并打通 Chrome Computer Use（第一刀 + 第二刀·Chrome）

- **还原无关噪音与修显性缺陷**：恢复被改弱的 10 个 `playbook/skills/**/*.md`、未测且带退化的 `appbuild/linux/build.sh` 与 `appbuild/windows/build.ps1`；清理 `browser_visual` 死代码、移除 `AnthropicChatModel: "OFF"` 全局静默与过宽的 `IMAGE_ECHO` 正则；修复 `CdpConnection` 吞错误与 `ApplicationManualSmoke` 未启开关的 bug。
- **重做 Chrome 视觉与输入层**：
  - 精简重写 `visual.js` / `ChromeVision` / `ChromeSession.visual()`：输出清晰截图，仅精准遮蔽密码框、真正 C 级字段框及命中的 `personal.env` 值区域，不整图作废；
  - 去掉 4 次 DOM 冻结检查、`mousedown`→`mouseup` 中间拦截、`<form>` 普通 `<button>` 与图标按钮封杀、URL `code=`/`key=` 截断；统一 `crop` 与点击坐标单位，修好新弹窗先等加载再截屏与后台页截图卡死；
  - `BrowserToolPolicy` / `BrowserTools` 放开 `Cmd+A/C/X/V/Z` 与多行输入、去掉卡手的必填 `element`/`fact` 硬拒绝、保留历史里的普通输入文本；保留编号文件上传（`DOM.setFileInputFiles`）与 C 级 `{KEY}` 受控表单辅助；
  - 修正多模态请求封装：`ChatGptResponsesChatModel` 走 Responses API 原生 `function_call_output` 图片数组，修正 `openingFrame` 与 `# 申请状态` 顺序，保证三协议稳定可用。
- **真机跑通**：在用户日常 Chrome 的真实招聘页上，用真实多模态模型验证清晰看图、按坐标操作自绘控件与输入、读回核对并停在最终提交前。

### T02　清理 macOS 原生桌面过度防御与开发态直跑（第二刀·macOS）

- **精简改造 Swift 桥与 `DesktopTools`**：
  - `DesktopCapture.swift` / `DesktopWindow.swift`：去掉整窗涂灰与 360 节点/20 层深度炸弹，改为清晰截全窗（开启 `includeChildWindows = true` 保留弹窗/菜单），仅遮蔽 `AXSecureTextField` 及敏感文件窗口；去掉双次 `inspect()` 严格判等误杀，按 `kCGWindowLayer == 0` 过滤窗口，放开 `AXTextField`/`AXComboBox` 读值；
  - `DesktopInput.swift` / `DesktopTools.java`：放开 `Cmd+C/X/V/S/F/W/O`、`Opt+Backspace`、非提交上下文 `Return`/`Space`；去掉 `move`/`scroll` 的提交词检查与 300 节点 fail-closed 截断；去掉 `.mouseMoved` 与切回 JobApply 窗口的误判接管；去掉对整窗正文跑 `FieldClassGuard.isClassC` 与 `\d{6,}`/长串误杀；保留普通输入历史；
  - 修复 IPC 阻塞（`accept` 与读写分离、补请求总超时与可取消等待），增加**开发态可独立编译启动的轻量 Swift 桥接入口**，不再为改一行代码重打整包 DMG。
- **真机跑通**：在「文本编辑」新建未保存文稿、写入并调换顺序，中途停止接管修改后继续，确认无重复文字、无按键残留、插话不误中断。

### T03　架构瘦身、插件化收口与精准底线测试（第三刀）

- **去重与插件化**：
  - 合并 `apply.md` 与 `apply-computer-use.md` 为单份主干 + Plugin 按当前驱动动态注入简短指引；
  - 抽出 `PlaywrightSession` 与 `ChromeSession` 的公共层（连接状态机、重连、脱敏、`openForUser`/`showForUser` 等不再双份维护）；
  - 简化 `desktop` 与 `SessionRunner`/`BaseAgent` 的耦合，以串行插件/工具方式挂进 Session，不再割裂 Session 原有简历/搜索/记忆能力，也不在 `BaseAgent` 上挂静态全局锁；
  - 调整设置默认值策略：真机稳定后由用户确认将 Computer Use 设为默认主力驱动、Playwright MCP 保留为设置可切换备选。
- **精准测试**：只保留并补齐真正守底线的精简测试（坐标提交拦截、C 级遮蔽不漏明文、多模态 JSON 结构校验、驱动切换与连接释放），清理冗余/自嗨 mock 测试。

### T04　macOS 打包与双场景实机验收

在同一份 macOS 安装包中验证两种 Chrome 驱动（Computer Use 主力 / Playwright MCP 保留备选）切换与连接互斥；在用户监控下分别完成「macOS 原生应用」与「日常 Chrome 真实招聘申请（停在 `prep.awaiting_review`）」两项实机验收。

### T05　纯视觉 Computer Use 提速与收口

按首轮 394 轮实机基线与用户确认的**纯视觉路线**落地提速，消除 DOM 工具与视觉点击的双轨冲突：
- **工具收口**：开启 Computer Use 时不再向模型暴露 `browser_fill_form` / `browser_select_option` / `browser_set_date`，填表统一走 `computer_use`；仅保留 `browser_file_upload`（系统文件框编号上传）与限定用于 C 级 `{KEY}` 占位符的 `browser_type`，外加导航/等待/只读/标签页工具。
- **单轮 `actions[]` 批动作 + 批尾稳定等待**：`computer_use` 新增 `action="batch"`（按序执行 `click`/`double_click`/`drag`/`scroll`/`move`/`type`/`key`/`wait`，每步仍走提交与敏感检查，遇拦截或错误就地停止并汇报已执行步数）；写动作及批尾增加约 220ms 渲染稳定等待再抓图，消除浮层未渲染导致的重复 `observe`。
- **纯视觉 `overview` 全页概览 + `scroll_to` 纵向直跳**：新增 `action="overview"`（CDP `captureBeyondViewport` 全页脱敏缩略图 + 左侧 `scrollY` 像素标尺）与 `action="scroll_to"`（按 `scrollY` 或 `ratio` 一步跳转并抓高清视口图），替代逐屏盲滚；同时确认内存观察图仅随紧接一轮模型请求发送、不堆历史帧。

## Acceptance

- 后端（`JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home`）`mvn -B clean verify`、前端 `npm run build`、根目录 `./appbuild/build.sh macos` 退出码均为 0。
- 用户监控下真机通过两项验收：真实 Chrome 招聘页看图操作并停在 `prep.awaiting_review`（无串页、无代点最终提交、C 级明文不进图/日志），以及 macOS 原生应用写作/调序/停止接管续跑。
