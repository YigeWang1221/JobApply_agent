# 设计：界面结构与模型设置

界面设计自 2026-10-22 起持续修订。P-005 涵盖 Session 的本机操作与岗位工作台的 Chrome 投递。

数据模型见 [memory.md](memory.md)。Dashboard 的组件与口径见 [tracking.md](tracking.md)。示意页（虚构数据）：https://claude.ai/artifact/4K6eE85i51GvrLUGz8cARD

## 界面结构（用户给出，2026-10-22）

左侧始终是 Project / Session 侧栏，主区域按「当前选中了什么」切换内容：

| 选中 | 主区域显示 |
| --- | --- |
| 什么都没选（首页）、选「Dashboard」或选一个 Project | **合并的 Project / Dashboard 视图（C030 IA 对齐）**：将原先空洞的 `ProjectPage` 与单 Project 全局 Dashboard 合二为一。顶部下拉框选定一个 Project（侧栏点选 Project 同步切入，不跨 Project 混看），同页直接展示「新建 Session」、最近 Session 交接摘要，以及该 Project 的 Dashboard / 候选池 / 申请总表；没指定时默认最近有活动的 Project |
| 一个 Session | **SessionPage 对话视图**（类似 Claude）：和 AI 聊下一家投什么、看调研结果、把岗位加进候选池（C022 起，面试情况改在工作台里更新）。由 `web-research` / `resume-match` 等 Subagent 执行的子任务在对话流内展示为**可折叠的 Subagent 状态卡**（运行中可展开看进度，完成后收起为精简摘要）。右侧面板显示这个 Session 涉及的 Job 和它们的状态 |
| 一个 Job（从侧栏、看板、候选池或表格点进去） | **JobPage 统一工作台**：同一条 `JobThread` 单对话流承载投递与后续全生命周期，内含 `SegmentBoundary` 模式分隔线，以及右侧申请状态、填写报告、轮次与复盘面板 |
| 设置 | **设置浮窗（P-004）** 覆盖在当前页上。左侧分类为「通用 / 模型 / Web Search / 资料 / 用量」，右侧显示内容。按 Esc、点遮罩或 × 可回到原页面。`#/settings/<general\|models\|search\|profile\|usage>` 支持深链与刷新，直接打开时背景为 Dashboard。「通用」设置插话或排队的默认方式，并提供「投递时使用 Computer Use」开关。「模型」含供应商、用途分配、运行、敏感信息（C 级 `{KEY}`）、经验检索与数据位置。「Web Search」管理搜索提供方和密钥，仅显示密钥配置状态。「用量」热力图与概览卡片悬浮显示明细和统计口径。 |

### 新建 Session

点「新建 Session」后进入空白对话：只有一行固定提示和输入框，不调模型，你发第一条消息时 Agent 才开始（C005-fix 开场，用户确认，2026-10-24）。需要项目状态时 Agent 自己用 `list_jobs` 看。

对话的排版（Session 和工作台一样，C006-fix-final-reply，用户确认，2026-11-04）：Agent 写的每一段文字都常显；只有相邻的思考和工具调用合成一个可折叠的过程块（运行中最后一块展开）。一次运行停下时末尾有一句现在的状态（模型写的，或者系统按停止 / 断开 / 出错写的结束说明），和右栏的状态重复也照样写。申请线程的回报、「投递失败 / 不投了」的通知是按到达时间排的一张通知卡（可点进工作台），不并进上一轮，也不显示成「需要你回复」。

运行中，Session 和工作台的输入框可切换「插话 / 排队」。插话在下一次模型调用前送达。排队消息在本轮结束后发送，发出前可取消。输入框保留「打断并发送」。

在支持本机操作的 macOS App 里，Session 默认选择「调研」。选「本机操作」后发消息带 `desktop: true`，授权本次运行操作指定的原生窗口。Session 视图用 `desktopAvailable`、`desktop`、`desktopPaused` 区分是否可用、当前或上次模式，以及停止中或已接管。点「停止并接管」，等「已交还控制」出现后可直接编辑文稿。点「继续操作」或「发送并继续」时先重新观察窗口，期间保留排队消息。工具过程只显示文字回执。

上下文占用（P-004）：Session 输入框旁的小圆环、工作台「用量」里的上下文卡片显示最近一次调模型的上下文 / 模型窗口；点开是上下文面板（仿 Claude Code）：分色进度条与压缩线、自动压缩阈值下拉（全局，默认 80%）、按类别估算的 token 明细与自动压缩余量 / 剩余空间。

项目状态在 Project 主页 / Dashboard 上看，不在对话里重复：候选池待投数（KPI）、停在提交前等你审阅的申请（「接下来 7 天」里的「待你」）、到了查看日子的已投递申请（「待追踪」）。

在对话里你可以：
- 让它继续调研，新结果进入候选池；
- 选几个岗位开始投递（候选转为申请）；
- 在 macOS App 中选择「本机操作」，说明要操作的原生应用和目标。

需要更新面试情况时，进入该岗位工作台的后续段。

Session 标签（research / apply / review）根据实际发生的事情自动生成。

### 候选池（同一家公司的多个岗位）

- 分组永远在一个 Project 内：按公司 → 地点（公司内有 ≥2 个地点时才分地点）；不跨 Project 合并，因为不同 Project 的投递时间和个人背景不同。公司名、地点写法不完全一样时由辅助模型归并成同一组，归并结果缓存，不重复调用；没有模型或调用失败时按原文分组并提示。每个岗位行仍显示原文公司名（用户确认，2026-10-31，C023-C）。每家公司一行，显示公司名、额度规则（未核实就写未核实）、已投和在投的数量，下面展开这家公司的各个岗位。
- 每个岗位显示：岗位名、城市、类型、匹配分、资格结论（meets / equivalent_pending / hard_gap）、发现于哪个 Session、状态（新发现 / 想投 / 不投 / 已转申请）。
- 岗位不需要和 Project 名字所指的方向一致：Project 代表资料版本和偏好，不代表岗位类别。
- 生成 `tracker/leads.md` 和 `tracker/leads.csv`：md 在 Obsidian 里直接看，csv 可以用 Excel 打开。

### JobPage 统一工作台与 Mode 分隔（C022 / C030）

一个岗位的工作台在结构与交互上都是**一条统一的对话线程（`JobThread`）**：投递段（`apply` Mode：排简历、填表到提交前）确认已投递后在同一线程内写入 `SegmentBoundary` 分隔线并切换为 `followup` Mode（用来继续聊 OA、面试、复盘与官网查状态），投递段历史在界面上可折叠、且通过 `SegmentBoundaryPlugin` 与后续上下文隔离，输入框一直可用。页面顶部显示当前阶段与 `PrepState`。后续段只在投递过之后出现（C024）：准备中就结束的申请没有后续段。设置页显示本地嵌入模型的状态和下载进度。

「设置 → 通用 → **投递时使用 Computer Use**」默认关闭，按原方式使用 Playwright MCP 与结构快照。手动开启后，所有 Chrome 任务改为直连用户浏览器，只有工作台投递段可以接收页面图像和按图操作。调研、后续及查状态保持只读。Session 的「本机操作」独立开启。

投递运行中或浏览器正在执行调用时无法切换，界面显示原因并保留原设置。空闲时切换会保存设置、断开旧连接并清除原标签页绑定。若要继续处理已有申请页，在工作台点「把标签页交给 Agent」重新指定。连接失败时说明原因，不自动换驱动。

使用 [Chrome Computer Use](workflow.md#chrome-computer-use) 时，投递工作台从首屏开始把画面交给模型。工具过程显示动作和文字回执，用户在 Chrome 原页查看并接手。两种模式都保留字段状态和填写报告，最终提交由用户本人完成。

### 投递失败 / 不投了（用户确认，2026-10-31，C024）

- 工作台头部「更多」里两项「投递失败…」「不投了…」（还没结束时都有），点开一个小框：输入框「原因（手动写）」+ 确定 / 取消，原因不写不能确定。停在提交前的确认卡片里「不投了」也弹这个框。
- 结束了的工作台：头部标题下一行「已结束 · 投递失败」+ 原因原话 + 时间；用户记的这两种后面有「撤销」，点了回到记之前的状态。
- Dashboard：KPI 多一格「没投成 / 不投了」；新面板「没投成 / 不投了」把两种放在一起，每行是类型 chip、公司 · 岗位、原因、日期、「工作台」「撤销」。申请总表已结束的行在阶段后面跟原因，看板卡片悬停看原因。
- C024-fix（用户确认，2026-10-31）：这个面板改名「Failures」，放在看板正下方，同时装候选池里跳过的岗位（候选池列表不再列它们，只留「Failures n」入口）；看板「已结束」列、时间线、每周节奏都不含它们。时间线每份申请一条圆角长条，点开看详情。卡片和表格上不挂「投递段已结束」（`done`），见 tracking.md「三个领域的状态」。
- 用户也可以在工作台对话里说「这个投不了 / 不投了，因为……」，由 Agent 记（同一条路）。Session 里只留一条系统通知，不在 Session 里操作。

### 查状态与核准列表（用户确认，2026-11-05，C026）

- Dashboard 上面一条筛选条（每个 Project 各存一份）：动态阶段 chip、只看到期、门户结果（已查到 / 要手动登录 / 没找到 / 没查过 / 待核准）。筛选作用于看板、申请总表、待追踪、核准列表、时间线；KPI、漏斗、每周节奏不受影响。
- 筛选条上的按钮「查状态（n）」只查筛选出来的、能查的申请，默认跳过要手动登录的；旁边显示这个 Project 的进度，「停止」只停这个 Project 的。还有「每 [N] 天查看一次」框：改的是下拉框选中的 Project 的值；全局默认值在设置页「运行」。
- 进度跟着事件流里的 `statusChecks` 事件更新，不轮询（P-003 C）。要登录 / 没找到状态页 / 没查成的申请在查状态条下面各一行入口：「去 Chrome 里看」把用户自己的 Chrome 切到那页（整批查完后开好的那页；关掉了就再开一页，不另起浏览器），登录好了点「重查」只查这一份；查到了或者申请结束了这一行才消失。
- 「核准列表」：Agent 查到的状态建议，勾选后批量核准或驳回。工作台后续段里也有单个的「查状态」和核准卡。
- 状态 chip：查状态中 / 待核准 / 要手动登录 / 没找到状态页 / 该查看了。阶段文字用动态阶段，后面跟「官网：原文」。
- 设置「运行」子页签：「查看间隔」（全局天数）。

## 模型设置

### 目标

- 支持**自定义模型**：在设置页里自己选接口格式，填 Base URL、API key、模型名。
- 接口格式支持两种：**OpenAI 兼容格式**（Chat Completions），以及 **Anthropic 格式**（Messages）。
- 为主流厂商预留**预设**：选择预设后自动填好 Base URL 和接口格式，只需要填 key 和模型名。

### 预设（可增删；Base URL 施工时按各厂商当时的官方文档再核对）

| 预设 | 接口格式 | 说明 |
| --- | --- | --- |
| OpenAI | OpenAI | |
| Anthropic | Anthropic | |
| Google Gemini | OpenAI 兼容 | 使用其 OpenAI 兼容端点 |
| DeepSeek | OpenAI 兼容 | |
| 通义千问（DashScope） | OpenAI 兼容 | |
| Moonshot / Kimi | OpenAI 兼容 | |
| 智谱 GLM | OpenAI 兼容 | |
| OpenRouter | OpenAI 兼容 | 一个 key 接很多模型 |
| OpenCode Go | OpenAI 兼容 | OpenCode 的订阅；只有走 Chat Completions 的模型能用（用户确认，2026-11-05，C025）。发往 `opencode.ai` 的请求自动带 `x-opencode-session`（每个对话一个 id，用户写了同名自定义头时用用户的；C025-fix） |
| Ollama / LM Studio（本地） | OpenAI 兼容 | 不需要 key，数据不出本机 |
| 自定义 | 两种格式任选 | 公司内网网关、自建代理等 |

### 用途分配

不同的任务可以用不同的模型（参考 Hermes 的「辅助模型」做法）：

| 用途 | 说明 | 要求 |
| --- | --- | --- |
| 主模型 | 对话、规划、Chrome 投递、macOS 本机操作 | 支持工具调用，使用 Computer Use 时还需支持图像输入 |
| 辅助模型 | 长页面摘要、快照压缩、Session 交接摘要、候选池公司名 / 地点归并 | 便宜、快 |
| 交叉核验（可选） | 用第二个模型复核匹配评分 | 最好和主模型不是同一家 |
| 本地 embedding（后置） | 以后做相似题检索 | 只允许本地模型 |

DeepSeek 模型（OpenAI 格式、模型名含 `deepseek`）在用途分配里多一个「思考」下拉：默认 / 关 / 低 / 高 / 最高，按用途存在 `assignments.<用途>.thinking`，请求带 DeepSeek 的 `thinking` + `reasoning_effort`；默认不发参数（用户确认，2026-11-05，C027）。Gemini 模型（OpenAI 格式、模型名含 `gemini`）同样有这个下拉，发 `reasoning_effort`：3.x 和 2.5 Pro 是 默认 / 低 / 中 / 高，2.5 Flash 多一个「关」（用户确认，2026-11-05，C027-fix）。

### 实现（Spring AI 2.0.1）

- 依赖：`spring-ai-openai`、`spring-ai-anthropic`，可选 `spring-ai-ollama`（Maven Central 2.0.1 均已确认存在）。
- **不使用 Spring Boot 的自动配置**来固定模型：后端根据 `settings/models.yaml` 在运行时创建 `OpenAiChatModel` 或 `AnthropicChatModel`（设置 baseUrl、key、模型名、超时）；修改设置后热替换，不需要重启。
- 设置页提供「测试连接」按钮：发一条最小请求，显示延迟、模型名、是否支持工具调用。不支持工具调用的模型，不能被分配为主模型。
- 记录每次调用的 token 用量，按用途、按 Project 汇总（Dashboard 可以加一张成本卡，后置）。

### 密钥存放（用户已确认，2026-10-22：本地 `.env`）

- API key 保存在本地 `storage/settings/.env`（设置页保存写入，页面只显示末四位）；`settings/models.yaml` 里只写占位符 `${变量名}`（`base_url` 也可使用占位符），程序运行时从 `.env` 或进程环境变量解析填进请求。
- 提供方可以带**自定义请求头**（设置页「高级」里的键 / 值表，C025）：值支持 `${变量名}`，勾选「密钥」的值同样写进 `.env`，`models.yaml` 里只留占位符 `${<提供方>_HEADER_<名字>}`。
- 秘密文件读写与防外泄底线见 `dev-limit.md`。

`settings/models.yaml` 示例：

```yaml
providers:
  - id: anthropic-main
    preset: anthropic
    format: anthropic
    base_url: https://api.anthropic.com
    api_key: ${ANTHROPIC_MAIN_API_KEY}      # 占位符；值在 storage/settings/.env
    models: [<模型名>]
  - id: local
    preset: ollama
    format: openai
    base_url: http://localhost:11434/v1
    api_key: null                           # 本地模型不需要 key
    models: [<本地模型名>]
assignments:
  main: { provider: anthropic-main, model: <模型名> }
  auxiliary: { provider: local, model: <本地模型名> }
  cross_check: null
```

## 首次使用引导（遗漏检查第 7 项，已确认）

0. **选数据位置**（用户确认，2026-10-27，C017）：还没选过时先选 storage 文件夹（默认 `~/Library/Application Support/JobApply/storage`，也可以选已有的）；显示是空文件夹还是已有数据。设置页「数据位置」可以查看、在 Finder 中显示、更改（重启后端生效，旧文件夹原样保留）。
1. **建 base**：上传主简历和资料 → 提取 → 逐组核实（流程同 memory「新建 Project」）。
2. **分配主模型**时选择支持工具调用的模型。若要启用 Chrome Computer Use 或 macOS 本机操作，主模型还需支持图像输入。选择预设或自定义，配置密钥并测试连接。
3. 在日常使用的 Chrome 打开 `chrome://inspect/#remote-debugging`，**开启远程调试**并按 Chrome 提示允许连接。需要看图投递时，在「设置 → 通用」开启「投递时使用 Computer Use」。
4. **按需配置搜索**。在「设置 → Web Search」选择自动、指定提供方或关闭搜索。默认 `auto` 可以使用无需密钥的来源。
5. **提示**：建议开启 Time Machine 备份 `storage/`。

## 隐私说明（遗漏检查第 5 项，已确认）

模型分配处说明 A / B 级信息（简历、联系方式等）会发给用户选择的模型供应商。启用 Chrome Computer Use 时，投递段会发送经过本机遮蔽的目标页画面。Session 选择「本机操作」时会发送经过遮蔽的原生窗口画面。画面不保存到对话、日志或报告。C 级真实值留在本机，模型只使用已登记的 `{KEY}`，由本机表单工具写入对应控件时替换。可以给「填表」单独指定本地模型。

## 待用户决定

已确认（2026-10-22）：
1. 前端框架：React + Vite，打包成本地网页，由 Spring Boot 提供静态文件。
2. 密钥存放：本地 `.env`（`storage/settings/.env`）。
3. 预设列表：按上表，不增删。

待用户决定：无。
