# P-004 交接记录

- 计划：[P-004-SettingsUsageInterject.md](P-004-SettingsUsageInterject.md)
- 分支：`P004`（基于 `origin/main` 2542c98）

## 验收结论

2026-12-14 用户确认 P004-T01 至 P004-T05 全部验证通过，P-004 已结项。验收涵盖设置浮窗和用量提示、Session 与投递工作台的上下文占用、插话与排队、上下文明细和压缩阈值，以及 Web Search 搜索与页面读取。

下文保留开发时的分项验证记录。T05 记录的最终后端验证和前端构建均通过。本次仅同步用户验收结果，未重新运行构建或测试。

## T01 设置浮窗 + 用量悬浮提示

**改动文件**
- 前端：`frontend/src/route.ts`、`App.tsx`、`pages/Settings.tsx`、新增 `pages/GeneralSettings.tsx`、`pages/UsageSettings.tsx`、`api.ts`（只改 `UsageDay` 类型，追加 3 个可选字段）、`styles/settings.css`、`styles/usage.css`（都是末尾追加独立块）、`frontend/src/CONTEXT.md`。
- 后端：`persistence/UsageStats.java`（`Day` 记录末尾追加 `input`、`cacheRead`、`cacheHitRate`，旧字段与统计口径不变）；`persistence/CONTEXT.md` 同步一句。
- 设计：`docs/system-design/ui.md`「设置」一行改为设置浮窗描述。

**交互说明**
- 设置仍是 `#/settings/<general|models|profile|usage>` 路由（`#/settings` 不带分类落到「模型」）。`route.ts` 记住「打开设置前最后一页」（`pageBehindSettings`，直接打开深链时为 Dashboard），`App` 在路由为设置时主区和侧栏照常渲染这一页，`<Settings>` 作为 `position: fixed` 浮窗叠在上面（z-index 45：轻提示 50、框内确认框 60 在它之上）。
- 浮窗：遮罩 + 居中模态框（`min(940px, 100%) × min(720px, 100%)`，内容区内部滚动），左侧竖排分类 通用 / 模型 / 资料 / 用量，右上角 ×。Esc、点遮罩（按下和松开都在遮罩上才算）、× 都调用 `closeSettings()`：弹掉返回栈顶连续的设置页，`location.replace` 回到打开前那页，不在浏览器历史 / 内存栈里多压一条。框里另有 `.dialogback` 确认框开着时 Esc 只给那个框。窄窗口（≤640px）分类改为顶部横排。macOS 融合标题栏下，在浮窗标题空白处按下可拖动窗口。
- 浮窗内换分类、侧栏入口在浮窗开着时（`openSettings`）都用 `replaceRoute`，不压栈；浮窗没开时侧栏入口 `go` 压一层。侧栏底部「资料与简历」在分类为资料时高亮，「模型设置」在通用 / 模型 / 用量时高亮；Session / 工作台列表的高亮跟背景页走。
- 「通用」：「运行中发送消息的默认方式」两张可选卡片 插话 / 排队。读写 localStorage `jobapply.interjectMode`（`"steer" | "queue"`，缺省 `"steer"`）；写入后在本窗口手动派发一个 `storage` 事件（key 同上），浮窗下面已挂载的输入框若监听 `storage` 可以即时跟着变。Composer 侧不归 T01。
- 用量悬浮提示：`UsageSettings.tsx` 内的 `useTip` / `Tip`，portal 到 `body`、`position: fixed`，默认贴在目标上方居中，上方放不下放下方，左右夹在窗口 8px 内；滚动或缩放窗口时收起。热力图格子显示「日期 + 星期、Token 总量（精确数）、消息数、缓存命中率、命中 / 输入」，峰值格子加一句 P95 说明，没数据显示「这天没有用量」。概览 7 张卡片悬浮显示口径说明（缓存命中率 = 命中输入 ÷ 全部输入，附命中 / 输入 / 写入缓存；高峰时段 = 调用次数最多的整点小时；Token 总量附输入 / 输出 / 合计等），卡片可 Tab 聚焦同样显示。原生 `title` 已去掉；「模型」视图的堆叠柱仍是原生 `<title>`（不在本任务范围）。
- 后端按日字段：旧报告没有按日缓存数据，所以在 `UsageStats.Day` 末尾追加；前端类型为可选，旧后端缺字段时提示里就不显示缓存命中率那两行。

**验证**
- `cd frontend && npm run build`：退出码 0（仅有既存的 chunk > 500 kB 警告）。
- 后端：`mvn -B test -Dtest=UsageStats*` 未能运行——编译在另一代理正在改的 `agents/BaseAgent.java:200`（`Workbench.contextUsed(long,int)` 尚不存在）处失败，与 T01 无关。改用 `javac` 带完整依赖 classpath 单独编译 `UsageStats.java`（连同其依赖）通过。`UsageStatsTest` 与 `mvn -B clean verify` 在 T01 阶段未运行，后续整体验证见 T02。
- 设置浮窗与用量悬浮提示已由用户验收。

**坑点**
- 浮窗内部的下拉 / 菜单若用 `position: fixed` 且 z-index < 45 会被遮住；现有菜单都是 `absolute`，没问题。新增浮层若画在 body 上要高于 45。
- `closeSettings` 依赖 `pageBehindSettings`：若背景页在设置开着时被删（例如在别处删了 Session），关闭后会回到已删页，再由现有的 404 / `pruneStack` 逻辑处理。

## T02 上下文占用

**口径**：最近一次模型调用的输入 token（`UsagePlugin.tokens(...).input()`，含缓存命中，与 `CompactionPlugin.response` 记的 `lastPrompt` 同一个数）/ 那次调用时主模型的上下文窗口（`BaseAgent.contextWindow`，即 `ModelRegistry.contextWindow(main)`）。只有 Mode 带 `compaction` 插件的运行（Session、投递段）才报；后续段、子运行不报。压缩发生在调模型前，所以显示的总是压缩后的那次。

**后端**
- `harness/runtime/LoopObserver`：新增默认方法 `context(long tokens, int window)` 和包装器 `withContext(ContextListener)`（其余回调照旧转发）。
- `agents/BaseAgent.plugins`：`UsagePlugin` 的 listener 合成——有 `Workbench` 时照旧 `modelCalled`；Mode 带 `compaction` 且输入 > 0 时调 `Workbench.contextUsed(in, window)` 与 `RunControl.observer().context(in, window)`。没改 `CompactionPlugin` 与 `AgentLoopEngine`。
- 投递段：`AgentRun.Usage` 增加 `context`、`window`（包装类型 `Long` / `Integer`，紧凑构造器把 null 归 0——Jackson 3 默认 `FAIL_ON_NULL_FOR_PRIMITIVES`，旧 `runs/*.json` 没有这两项，用 `long` 会读不出，`JobThreadStoreTest` 就是这样挂的）；`Workbench` 记最近一次并随 `saveProgress` 落盘。`GET /api/jobs/{id}/application`（及 `JobDetail.application`）的 `usage` 多出 `context`、`window`。
- Session：`SessionRunner.work` 用 `events.observer(...).withContext(...)` 每次调模型后写 `session.md` frontmatter 的 `context_tokens` / `context_window`（`SessionRepository.writeContext` / `context`）；`SessionView` 新增 `context: {tokens, window} | null`。重启后仍在。

**前端**
- `chat/contextUse.tsx`：`contextOf`（没有数据返回 null，不显示 0%）、`percentText`、`shortTokens`（45.2k / 128k）、`levelOf`（≥65% near 变橙、≥80% over 变红）、`ContextBar`（细进度条 + 80% 刻度）、`ContextMeter`（输入框旁小圆环 + 百分比，悬浮显示具体数与「到 80% 时自动压缩」）。
- `JobPage` 右栏「用量」：最上面一张「上下文」卡片（`45.2k / 128k · 35%` + 进度条 + 一句说明），折叠头 meta 前缀 `上下文 35% · `。
- `SessionPage`：`Composer` 新 prop `context`，显示在输入框行里（停止 / 发送按钮左边）。
- 样式追加在 `styles/job.css`（`.ctxcard`、`.ctxbar`）与 `styles/chat.css`（`.ctxmeter`）末尾的独立块。

**验证**：`backend` `mvn -B clean verify` 退出码 0（513 个测试）；`frontend` `npm run build` 退出码 0。两处上下文占用显示已由用户验收。

**坑点**：老 Session / 老申请在下一次调模型之前没有数据，界面不显示（按约定不显示 0%）。窗口取的是当次调用时的值，换了模型后要等下一次调用才更新。

## T03 插话 / 排队模式

**行为**：运行中（投递段排队等 Worker 时也算）发的消息，选「插话」照旧进收件箱（C010，下一次调模型前取走）；选「排队」进同一条运行记录上的另一份 `queue`，循环不取；本轮结束时 `drain()` 先取剩下的插话、再取排队的，走原来「跑完还剩插话就接着跑」的路径（Session `resumeWithInserted`、Job `continueWithInserted`）作为新消息开始下一次运行。「打断并发送」不变（前端先停止再发送，走插话）。

**后端（没改 `AgentLoopEngine`）**
- `RunTable.Run`：新增 `queue` 列表与 `enqueue` / `queued` / `unqueue(index)` / `drain`；循环仍只用 `take()` 取收件箱。
- `SessionRunner.send(id, text, attachments, queue)`、`queued(id)`、`unqueue(id, index)`；删除时 `drain()` 一起清掉。
- `JobThreadService.Reply` 增加 `boolean queue`（保留 4 参、5 参构造）；`insert` 按它 `enqueue` / `say`；`followupQueued(jobId)`、`unqueue(jobId, index)`（投递段、后续段同一条记录）。投递段排队仍只收文字（与插话同一条校验），交给模型时同样加「用户插话：」前缀。
- 接口：请求体加可选 `queue: true`——`POST /api/sessions/{id}/messages`、`POST /api/jobs/{id}/application/reply`、`POST /api/jobs/{id}/followup/messages`；视图加 `queued: string[]`——`SessionView`、`ApplicationStatus`、`FollowupView`；取消：`DELETE /api/sessions/{id}/queued/{index}`、`DELETE /api/jobs/{id}/application/queued/{index}`、`DELETE /api/jobs/{id}/followup/queued/{index}`（已经发出时什么都不做，返回最新视图）。

**前端**
- `chat/interjectMode.ts`：`localStorage` 键 `jobapply.interjectMode`，值 `"steer"` | `"queue"`，缺省 `"steer"`（与 T01 设置「通用」页共用）。
- `Composer`：运行中显示「插话 | 排队」小切换（写回同一个键）；监听 `storage` 事件（T01 在同窗口手动派发）并在每次开始运行时重读；`onSend(queue)`；发送按钮 title / aria 随模式变（「插话（Enter）：Agent 下一步会看到」/「排队（Enter）：这一轮做完后发出」）。
- `MessageList`：新 props `queued`、`onUnqueue`，在活动状态行下面显示虚线气泡「排队中，这一轮做完后发出 · 取消」。
- `SessionPage`、`JobPage`（投递段与后续段）接上 `queue` 参数、`queued` 显示与取消。申请工作台运行中仍只收文字。

**验证**：同 T02（`mvn -B clean verify` 退出码 0；`npm run build` 退出码 0）。运行中插话与排队行为已由用户验收。

**坑点**：排队在后端内存里（和插话收件箱一样），切页面 / 刷新不丢，后端重启会丢。按停止后剩下的排队消息照样会接着发（与 C010 剩余插话一致）；不想发就先点「取消」。取消按下标，运行刚好结束时取消会落空（消息已发出）。

## T04 上下文面板 + 可调自动压缩阈值

**第 0 步结论（截图里看不到上下文圆环和「插话 | 排队」）**
- 主因是**跑的是旧打包产物**：`releases/JobApply.app` 是 2026-12-02 17:36 打的（P-004 之前），`Contents/Resources/web/assets/` 里搜不到 `interject` / `ctxmeter`；当前 `frontend/dist` 里有。macOS App 的前端是打包时 `appbuild/macos/build.sh` 第 1 步 `npm run build` 后拷进 `Resources/web`、后端 jar 拷进 `Resources/jobapply.jar`，不会跟着源码自动更新。
- 代码里显示条件本身没写错：`Composer` 只要 `running` 就显示切换（不看输入框有没有字，空输入也能预先选）；圆环只要 `SessionView.context` 有数据就显示。
- 但顺带查出一个真实的滞后：Session 写完 `session.md` 的上下文不发事件，界面要等下一次 step / message 事件才重读；投递段的上下文要等这一轮工具做完存盘才更新。交给子任务这类长工具期间就会一直是旧的（或第一次调模型后还没显示）。已修：Session 每次写完发 `changed`；投递段每次调模型后马上 `saveProgress`（进度回调存盘并发 `changed`）。
- 旧版 App 的更新方法：先退出正在跑的旧 JobApply，再在仓库根目录 `./appbuild/build.sh macos`（产物 `releases/JobApply.app` / `.dmg`），打开新的 `releases/JobApply.app`。源码方式运行则按 README：`backend` 里 `mvn -B -DskipTests package && java -jar target/jobapply-0.0.1-SNAPSHOT.jar`，`frontend` 里 `npm run dev`。

**后端**
- `domain/ContextUse`（新）：`tokens`、`window`、`parts: List<Part(key, tokens)>`；键 `system` / `tools` / `skills` / `memory` / `state` / `page` / `summary` / `messages`。原 `SessionRepository.ContextUse` 删掉，改用它。
- `harness/plugins/ContextMeterPlugin`（新，只量不改）：`BaseAgent` 在带 `compaction` 的 Mode 里接在收尾插件之后、`UsagePlugin` 之前，所以量的是压缩、各插件改完后最终要发的那份 `ContextView`。`tools` 钩子记工具定义（名字 + 说明 + 参数 Schema）估算；`context` 钩子按类别估算：`system()`、上下文按一级标题切开后 `# skill 目录` 一节算 Skill 目录、其余算资料与记忆、`tail()` 算申请状态、`latest`（含 `base`）页面渲染算页面快照、首条以 `CompactionPlugin.ANCHOR` 开头的 note 算压缩摘要、其余对话算消息。估算同 `CompactionPlugin.tokens`（中日韩 1 字 1 token，其余 4 字符 1 token）。`use(tokens, window)` 按真实输入 token 等比放缩，四舍五入零头补在最大项，和等于真实值；估算为 0 的类别不列。没改 `AgentLoopEngine`。
- `LoopObserver.context(long,int)` → `context(ContextUse)`；`ContextListener.used(ContextUse)`。`Workbench.contextUsed(ContextUse)`；`AgentRun.Usage` 末尾加 `parts`（null → 空，保留 3 参、5 参构造，旧 `runs/*.json` 照常读）。`SessionRepository.writeContext(project, session, ContextUse)` 另写 frontmatter `context_parts`（键 → token），`context(...)` 读回。
- 自动压缩阈值：`persistence/CompactionSettingsFile`（新，`storage/settings/compaction.yaml`，`threshold` 0.3–0.95，缺省 0.8，`StorageLayout.compactionYaml()`）；`api/CompactionSettingsController`（新）`GET/PUT /api/settings/compaction` → `{threshold, defaultThreshold}`，越界 400。选全局而非按模型：与工具调用上限等现有全局设置同一种存法、改动最小。`CompactionPlugin` 加 8 参构造带 `DoubleSupplier threshold`（7 参构造照旧按 0.8，测试不用改），每次 `context` 前读一次，不在 (0, 1) 或读不出时按 0.8；`BaseAgent.compaction` 传 `CompactionSettingsFile::threshold`。`TRIGGER` 改为 public 作为默认值。

**接口变化**
- `SessionView.context`：`{tokens, window, parts: [{key, tokens}]}`（旧数据 `parts` 为空）。
- `ApplicationStatus.usage` / `JobDetail.application.usage`：多 `parts`。
- 新增 `GET/PUT /api/settings/compaction`。

**前端**
- `chat/contextUse.tsx`：`useCompactThreshold`（页面内共用一份阈值，第一次用到时读后端）；`levelOf` / `contextTitle` / `levelNote` 按阈值（比阈值低 15 个百分点起橙、到阈值红）；`ContextBar` 刻度画在阈值处；`ContextMeter` 改为按钮，点开面板；`useContextPanel(use)` 给任意触发元素用；`ContextPanel` portal 到 body，`position: fixed`，z-index 48（设置浮窗 45 之上、轻提示 50 之下），优先放在触发元素上方、放不下放下方，左右夹在窗口 8px 内，滚动 / 缩放时重新定位，Esc / 点外面关闭。内容：「上下文 · N% 已用」+「81.6k / 1M」、分色进度条（各类按占窗口比例分段，末尾斜纹为自动压缩余量，竖线为阈值）、「自动压缩阈值」下拉 50/65/80/90%（当前值不在列表里时补进去）+ 说明、明细列表（色块 / 名称 / token / 百分比）、灰色次要项「自动压缩余量」= 窗口 ×(1−阈值)、「剩余空间」= 窗口 − 余量 − 已用（不小于 0）。旧数据没有明细时只列一行「已用（暂无明细，下一次调模型后显示）」。
- `JobPage`：「用量」里的上下文卡片改为按钮，点开同一个面板（hook 放在提前返回之前）。`api.ts`：`ContextPart`、`CompactionSettings`、`compactionSettings` / `saveCompactionSettings`，`ContextUse.parts`、`usage.parts`。
- 样式：`styles/chat.css` 末尾 `button.ctxmeter`、`.ctxpanel*`；`styles/job.css` 末尾 `button.ctxcard`。

**验证**
- `backend` `mvn -B clean verify`：退出码 0（513 个测试，0 失败）。
- `frontend` `npm run build`：退出码 0（仅既存的 chunk > 500 kB 警告）。
- 上下文面板与自动压缩阈值已由用户验收。

**坑点**
- 明细是估算后按比例校正的：图片附件、工具调用的协议开销等没有单独一类，会按比例摊进各类。
- Skill 目录靠上下文里 `# skill 目录` 这个一级标题认；以后改了这个标题要同步 `ContextMeterPlugin.SKILL_SECTION`。
- 阈值是全局的，所有模型、Session、投递段共用；改了以后已在跑的运行下一次调模型就按新值判断。调低到当前占用以下时，下一次调模型前会立刻压缩一次。
- 投递段每次调模型后多存一次 `runs/*.json`（为了长工具期间也能显示最新占用）。


## T05 Web Search 设置与多提供方搜索 / 读取

**改动文件**
- 后端：`tools/WebSearch.java`（重写为编排：设置、auto 顺序、冷却、会话粘住、缓存、`read`）、新增 `tools/SearchProviders.java`（各家 HTTP / MCP 调用与失败归类）、`tools/ResearchTools.java`（`web_search` / `web_fetch` / `browser_navigate` 描述、搜索结果与 `web_fetch` 回退）、新增 `persistence/WebSearchSettingsFile.java`、新增 `api/WebSearchSettingsController.java`、`config/ApplicationConfiguration.java`、`config/SearchProperties.java`（删 `BRAVE_KEY` 常量）、`resources/application.yml`（注释）。
- 提示词：`resources/modes/session.md`、`resources/modes/web-research.md`（只改指引，browser 工具保留）、`resources/playbook/skills/research/broad-search/SKILL.md`（version 2 → 3，已有本机副本启动时会被覆盖更新）；`verify-official` 未改。
- 前端：新增 `pages/WebSearchSettings.tsx`；`pages/Settings.tsx`（左侧分类加「Web Search」）、`route.ts`（`SettingsTab` 加 `search`）、`api.ts`（`WebSearchSettings` 类型与 4 个接口）。
- 文档：本节、计划 Scope 第 5 条、`tools` / `config` / `api` / `persistence` / `frontend` CONTEXT.md、`agent_runtime.md`（Capability Plugins 的 `WebSearch` 一条）、`decision_log.md` 一条。

**实现**
- 设置：`storage/settings/web-search.yaml` 存 `provider`（缺省 `auto`）；key 和模型 key 一样只经 `EnvFile` 写 `storage/settings/.env`（变量名 `DEEPSEEK_SEARCH_API_KEY` / `EXA_API_KEY` / `PARALLEL_API_KEY` / `FIRECRAWL_API_KEY` / `TAVILY_API_KEY` / `ZHIPU_SEARCH_API_KEY` / `BRAVE_API_KEY`），读时先 `.env` 再进程环境变量（`BRAVE_API_KEY` 兼容保留）。`WebSearch` 每次搜索前读设置，改了马上生效。
- 接口：`GET/PUT /api/settings/web-search` → `{provider, providers, keys:[{id, keySet, stored, env}]}`；`PUT /api/settings/web-search/keys/{id}` `{key}`；`DELETE /api/settings/web-search/keys/{id}`。不回显 key。
- auto 顺序：DeepSeek（有 key）→ Parallel / Exa（会话键 = Session id，没有时用 tabOwner；成功的那家记为该会话首选，失败时试另一家，成功就换过去）→ Firecrawl → 有 key 的 Tavily / 智谱 / Brave → DuckDuckGo → SearXNG（配了地址）。冷却：429 按 Retry-After（无则 60 秒），402 / 432 / MCP `isError` 15 分钟；auto 时跳过冷却中的并写进「试过」。401 / 403（带了 key 时）立即停止，`Outcome.badKey` 告诉模型哪家 key 无效、请用户去设置改。设置点名某家（或模型在 auto 下点名）只试那一家。结果最多 8 条、每条摘要截到 600 字。
- `web_fetch`：后端直读 → 不够（< 500 字）或失败时 `WebSearch.read`：DeepSeek Fetch（有 key；其 403 / 404 只算这页读不了）→ Parallel `web_fetch` → Firecrawl `firecrawl_scrape`（各家 < 300 字算没读到）→ 都不行才开 Chrome，原因串在返回语里。`off` 时搜索直接返回「已关闭」，读取直接走 Chrome。
- MCP：直接 JSON-RPC `tools/call`（`Accept: application/json, text/event-stream`，`User-Agent: JobApply/1.0`），不先 `initialize`；整段 JSON 或 SSE `data:` 行里取带 id、不带 method 的那条。

**实测**（2026-12-05，一次性 main 调编译后的 `WebSearch`，脚本已删）
- 无 key：`exa`（约 0.4–0.6 秒）、`parallel`（约 0.8 秒）、`firecrawl`（0.2–4.5 秒）对「字节跳动 2026 校园招聘 后端开发」「腾讯 2026届 校园招聘 产品经理」都返回中文校招结果（jobs.bytedance.com、join.qq.com 岗位详情、牛客、BOSS 等）；`auto` 落到 `parallel`。
- `duckduckgo`：HTTP 202 被限流（按限流处理、冷却 60 秒）——这也是之前频繁改开浏览器的原因之一。
- 读取：字节校招岗位详情页（单页应用）`parallel` 读到 2,247 字、`firecrawl` 读到 4,566 字 Markdown，含完整职位描述与要求。
- 无效 key：DeepSeek / Tavily / 智谱用假 key 均返回 401，归为 key 无效、不回退（auto 下 DeepSeek 401 即停）；`read` 时 DeepSeek 401 记一句后继续用 Parallel 读到。确认了三家的端点与鉴权头可用；有效 key 的返回字段按官方文档实现，未用真实 key 实测。
- `mvn -B clean verify`：退出码 0（513 + 1 个测试，0 失败）。`npm run build`：退出码 0（仅既存的 chunk > 500 kB 警告）。
- 2026-12-14 用户已验收 Web Search 设置与 Session 找岗体验。

**坑点**
- DeepSeek 的 401 回包里会回显打码 key（`****xxxx`），所以 401 / 403 的失败信息只写 HTTP 状态，不带对方回包。
- Exa 填 key 时 key 放在 URL 查询参数 `exaApiKey`（官方 MCP 的做法）；异常信息里不拼 URL。
- 免费 MCP 额度用完时是 HTTP 200 + `isError`，按额度冷却 15 分钟；冷却和粘住只在内存，重启清空。
- Exa 的摘要有时只有标题重复（页面是单页应用），Parallel 的摘录常含 JD 全文；所以 auto 把 Parallel 排在 Exa 前。
- 智谱用 `search_engine: search_std`；Tavily 只在填 key 时用，不用无 key 模式。
- 模型的 `provider` 参数只在设置为 `auto` 时生效；设置点名后模型点名别家会被忽略。
