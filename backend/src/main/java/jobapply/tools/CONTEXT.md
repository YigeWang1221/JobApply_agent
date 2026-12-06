# `jobapply.tools` 模块上下文

## 模块职责
Agent 工具网关与外部运行环境接入层：统一封装 `Tool` 定义/执行与 `RunContext` 运行态，提供浏览器操作（直连用户正在使用的 Chrome Playwright MCP）、调研/投递/后续/复盘工具集及本地目录与网页读取能力。

## 文件地图

| 文件 | 职责与核心类型 |
| --- | --- |
| `package-info.java` | 包职责声明：工具网关、各工具集、用户 Chrome 会话与硬守卫/脱敏位置 |
| `Tool.java` / `ToolInput.java` | 工具接口（`of`、`hidden`）与入参 JSON 解析（`BadArguments`） |
| `ToolOutcome.java` / `Ending.java` | 统一工具返回（含页面快照/动作观察/填表事件）与运行结束信号（`AskUser`/`Finish`/`Disconnected`/`Waiting`） |
| `RunContext.java` / `AgentServices.java` | 单次运行上下文（`slot` 按类型共享状态、`tabOwner`）与全局服务容器 |
| `Workbench.java` / `FillEvent.java` | 申请 Mode 运行态（含 `Draft`、占位符集合与双语资料；`modelCalled` 由 `UsagePlugin` 回调计数）及填表事件密封类型 |
| `SessionNote.java` / `Subagents.java` | 向 Session 写系统通知接口与子 Mode 委派契约（`delegate`） |
| `BrowserSession.java` / `OwnerBrowser.java` | 用户 Chrome 多使用者会话隔离（按 `owner` 加锁、标签页认领/转交/焦点模拟） |
| `PlaywrightMcpClient.java` | Playwright MCP 进程管理、工具调用与超时/只读检查封装；`control` 跑选下拉 / 设日期脚本，返回 `Control(text, verified)`（状态码 + 简短事实 + 读回结果），失败时抛 `ToolFailed`（状态码 + 选项原文，处理办法在 components skill） |
| `BrowserLaunch.java` / `BrowserState.java` / `BrowserException.java` | MCP 启动参数、连接状态机（`connected`/`disconnected`/`stalled`）与异常体系 |
| `BrowserTools.java` | 浏览器工具定义注册、参数翻译（`translate`）及操作分类 |
| `BrowserFillTools.java` | 申请 Mode 浏览器写操作网关（硬提交守卫、`{KEY}` 延迟替换、不可填预检） |
| `BrowserReadTools.java` | 调研/只读 Mode 浏览器工具（`navigate`/`snapshot`/`find`/`tabs` 等） |
| `PageScripts.java` / `PageSnapshot.java` / `SnapshotIndex.java` | 固定页面脚本的加载与传参（脚本本身在 `resources/browser/*.js`）、快照模型与 `ref` 树索引 |
| `resources/browser/page-dom.js` | 共用页面函数 `DOM`：弹出层 / 选项 / 输入框状态、日期面板（`date*` op）、滚轮列（`dateColumns`）；月份解析只此一份 `monthOf` |
| `resources/browser/select.js` / `date.js` / `inspect.js` / `diagnose.js` | 选下拉、设日期、填写前只读检查、超时后检查；都返回结构化 JSON（`status` / `verified` / `options` / `panel`），Java 只拼一句话 |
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
- **硬提交守卫**：`BrowserFillTools` 在执行点击前经 `SubmitGuard.click` 拦截提交类按钮（`SELECT_OPTION`/`SET_DATE` 目标为 `button`/`generic` 时同样校验）；文本框回车/`submit: true`/空格提交由 `BrowserToolPolicy` 拒绝。
- **C 级 `{KEY}` 延迟替换与回遮**：`Workbench` 与对话/日志/报告中仅保留 `{KEY}` 占位符；真实值仅在 `BrowserFillTools.send` 发往 `browser.act` 的瞬间从 `PersonalEnv` 替换（`withRealValues`），且 `BrowserSession` 返回快照/报错/查找结果时经 `SnapshotRedactor` 将真实值重新遮回占位符；`ReflectTools.record` 同样在输出前脱敏。
- **控件脚本只回结构化结果（P-003）**：`resources/browser/*.js` 返回 JSON，`PlaywrightMcpClient` 只回状态码 + 选项原文 + 简短事实；业务指引（缺日问用户、级联无匹配问用户、面板确定怎么点等）写在 `playbook/skills/components/*`，不写进 Java。读回结果 `OwnerBrowser.readBack` → `BrowserSession.takeReadBack` → `FillEvent.Filled.readBack` → `ApplicationStatePlugin` 记「已核对」。不往通用脚本里叠长尾特判，长尾打法写进 skill。
- **秘密文件与不可填预检**：`SecretFileRules` 在本地扫描与 GitHub 列表阶段按文件名/目录名跳过 `.env*`、`*.pem`、`*.key`、`credentials`/`secret` 及构建产物目录，绝不打开内容；`BrowserFillTools` 在键入前先通过 `cannotFill` 跳过只读框/自定义下拉以避免动作超时。
- **用户当前 Chrome 前提**：`BrowserSession` 与 `OwnerBrowser` 直接附着用户正在运行的 Chrome；`tabOwner` 仅按 URL 与自身会话追踪自己打开的页，绝不关闭用户自有或转交的标签页。

- **Skill 脚本执行（P-002）**：`SkillScriptRunner` 只执行 `skill 目录/scripts/` 里的普通文件（规范化路径与 `toRealPath` 都要在 `scripts/` 内，符号链接指出去拒绝），工作目录为 skill 目录、stdin 关闭；子进程环境 `environment().clear()` 后只放 `PATH`（系统目录 + App 自带 node）、`HOME`、`USER`、`LANG`、`TMPDIR`、`PYTHONIOENCODING`、`SKILL_DIR`，不继承 JVM 环境变量；解释器（`python3`/`bash`/`node`）在构造的 `PATH` 里找；默认 60 秒、最长 300 秒，超时或 `RunControl.stop`（`BaseAgent` 放进 `RunContext`）为真时连同子孙进程强制结束；合并输出截断到 12,000 字符。只隔离环境变量，脚本仍以用户身份运行、能读磁盘文件（未加 OS 沙箱，按 P-002 计划范围）。

- **搜索与读取（P-004 T05）**：`web_search` 的提供方由设置决定（模型的 `provider` 参数只在设置为 `auto` 时生效）；`web_fetch` 顺序为后端直读 → `WebSearch.read`（第三方读取服务）→ Chrome 调研标签页。第三方读取前网址同样先过 `WebFetch.checkUrl`。key 只从 `WebSearchSettingsFile.key` 取，放请求头 / 查询参数，401/403 报错时不带对方回包（有的服务会回显打码 key）。

## 验证命令
```bash
cd backend && JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
