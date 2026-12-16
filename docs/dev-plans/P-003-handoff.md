# P-003 交接记录 · 借 Mode / Plugin / Skill 架构清理补丁式代码

- 对应计划：[P-003-PluginSkillRefactor.md](P-003-PluginSkillRefactor.md)
- 施工方式（2026-11-29）：A–E 五组并行（各自 worktree），依次合并进 `P003` 分支（HEAD `1b78a39`）；未 push。合并 D 与 C 时手动解冲突：`JobThreadService` 开场白段用 D 的 `ResumeChoice` + A 的 Mode 模板；`SessionRunner.report` 用 `Turn.report` + C 的 `RunTable`；`StatusCheckBatch` 用 D 的 `PortalState.Check` + C 的 attention 逻辑；几份 CONTEXT.md 合并两边描述。

## 基线验证（合并后的 `P003`）

- `backend/`：`JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean verify` 退出码 0，单元测试 513 个全过，`MemoryLedgerScenarioIT` 1/1。
- `frontend/`：`npm run build` 退出码 0（仅原有 chunk > 500 kB 警告）。
- 未运行：真实投递、界面目测、K01–K26 题卡复跑。

## 各组落地

### A · Agent 装配与插件收口（T01/T02）
- `jobapply.agents.AgentLauncher`（apply / followup / session / subagent / mode）统一装配，删 `OpenCodeSession` 4 处包装；OpenCode 会话 id 统一 `jobapply-<mode>-<运行id>`（子运行 `jobapply-<mode>-sub-xxx`）。
- Mode frontmatter `needs-job: true`（resume-match / portal-check / interview-prep / reflect）替代 `NEEDS_JOB`，删 `Modes.forJob`；`templates:` 承接开场白、压缩提示词与查状态任务（apply.md：opening-chosen / opening-skipped / opening-resume-first / compaction；session.md：compaction；portal-check.md：task），用户 storage 里的旧 Mode 缺段时回退内置同名段。
- 新 `EndingPlugin` 自动接上，删 `LimitNotePlugin` / `ConversationEndingPlugin`（旧 Mode 里写着这两个名字时装配跳过）；`ApplicationStatePlugin` 用量改由 `UsagePlugin` Listener 回调；`AgentRun` 加 `resumeFirst`，`BrowserFillTools.deferred` 不再 contains("匹配简历")；`PlaybookSeeder` 启动时补一次。

### B · 控件脚本瘦身与按特征的 Skill（T03/T04）
- `PageScripts` 无内嵌 JS，`resources/browser/` 新增 page-dom.js、select.js、date.js、inspect.js、diagnose.js，月份解析只剩一份。
- 删 `readBackMatched`：`PlaywrightMcpClient.control()` 返回 `Control(text, verified)`，链路 `OwnerBrowser.readBack → BrowserSession.takeReadBack → FillEvent.Filled.readBack → ApplicationStatePlugin.recordFields`。
- Java 只回状态码 + 简短事实 + 选项原文并指向 skill；删日历箭头 180 次循环，改为每步翻一次、上限 40 步；保留滚轮列、头部原生年/月 select、可键入过滤、虚拟列表查找等提速；`web_fetch` 描述去掉 ATS API 地址。
- 预置 skill 11 → 16：改写 readonly-select、date-picker、cascader-city、repeatable-entries、resume-parse、verify-official、broad-search、apply-form（加「页面特征 → skill」索引）；新增 components/multi-step-save、login-handoff、apply-quota、page-loading 与 apply-preferences。
- 收尾：`modes/apply.md` 里与 skill 重复的日期/下拉/级联操作细节压成指向 skill 的一句，保留「客观归属自己补全、主观意愿问用户」「need_day 不编日」等业务原则。
- scratchpad 里用无头 Chromium 实跑过新脚本（自绘下拉、箭头翻日历、need_day、原生年月 select、三列滚轮 needs_confirm、inspect/diagnose）。

### C · 运行态收敛与批量查状态闭环（T05/T06）
- 新增 `workflow/RunTable`，`JobThreadService` / `SessionRunner` / `StatusCheckBatch` 各一张；按站限流只剩 `RunTable.dispatch`，三份收尾合成 `retire`；删 `domain/Inbox.java`。
- 修：discard 未清 running（丢弃即移出，名额立刻放给排队的）；`workFollowup` 入口漏检丢弃（丢弃标志跟着那一次运行）。
- 全局 SSE `statusChecks` 事件 `{kind: started/checked/stopped/opened/finished, jobId, result: found/needs_login/not_found/failed/stopped, checks}`；`StatusChecks` 加 `attention` 列表（仅内存，重启清空）；新接口 `POST /api/status-checks/{jobId}/show` → `BrowserSession.showForUser` 在用户自己的 Chrome 里切到/打开那页；`CheckBar` 无轮询，条下逐行「去 Chrome 里看」「重查」。
- `SubRuns` 3s 轮询未改：`?job=` 流的 step 事件会触发工作台重读，需另做过滤。

### D · 存储去双轨与 Job.extra 强类型（T07/T08）
- `persistence/StorageMigration` 在选好数据位置后启动时跑，幂等，改前备份到 `storage/.migrations/p003-<时间>/`。在 storage 拷贝上试跑：首次改 37 个文件（13 run、7 transcript、生成 17 个 fill-report.json），二次 0 个。
- 删 `JobThreadStore` plan 兜底、`AgentRun.ToolResult.statusOf`、Views 前缀解码与按文字找已提交、前端 `process.ts` statusOf/tools 回退；`Turn` 带 kind（`Turn.report` / `Turn.status`）；存量 events 无 `LOGIN_OVERRIDE`，已删 `recordLoginOverride` 与枚举。
- domain `JobExtra` 子对象 CheckSchedule / Closure / PortalState / LeadNotes / ResumeChoice / Rounds，job.md 键名不变；`JobLedger` 拆出 LedgerCore / CheckCycles / PortalLedger / ResumeLedger / RoundLedger；新 `DerivedFiles` 锁外去抖 300ms 异步写台账与 session 标签；`TrackerWriter` 删四列；`FillReportWriter` 另存 fill-report.json。
- API 去掉 `JobView.portalStage`、`RoundView.resultSource`、`SubRunView.depth`、`ChatMessage.tools`；architecture.md / memory.md / agent_runtime.md 去掉不存在的 thread.jsonl。

### E · 前端拆分（T09）
- `JobPage` 1147 → 约 420 行，子组件在 `pages/job/` 7 个文件；`styles.css` 变入口按序 `@import` styles/ 下 12 个文件，构建 CSS 排序后 md5 一致；删 7 个死类；侧栏 4 处 `!important` 改为提高特异性，保留 `body.resizing`。页面未目测。

## 行为变化

- 申请 Mode 到工具上限时的系统说明从 user 轮改为 note 轮，界面不再显示成用户气泡。
- 投递段 AgentServices 带 fetch 和 changed 事件；后续段 / 查状态工具上限用配置值；Anthropic 下工作台 token 计入缓存命中。
- 批量查状态不再轮询 `/api/status-checks`，改由 `statusChecks` SSE 推送；查状态线程从虚拟线程改为 RunTable 守护线程池。
- 台账比 job.md 晚约 300ms；CheckSchedule 写回可能新增 `next_check_pinned: false` 一行。
- **真实 storage 首次启动会被迁移**（有备份在 `storage/.migrations/`）。

## 用户真实试用时要看的点

1. 控件：自绘下拉 / combobox 在 no_popup / not_found 后能否按 skill 分步；目标在好几年前且无双箭头的日期框；滚轮 picker「确定」；级联 need_more_levels；「已核对」是否记对；read_skill 能否读到新 skill。
2. 调度：并发 1 时丢弃在跑的，排队的马上开始；后续段运行中丢弃后再回复，旧运行不再写；Session 运行中删除 / 插话 / 回报表现不变。
3. 查状态：批量查状态无轮询请求，需登录行出现入口，登录后重查只查这一份。
4. 存储：首次启动迁移后存量岗位、工作台、tracker 显示正常。
5. 界面：侧栏 Session 行展开 / 改名 / 删除按钮宽度、工作台头部高度、右栏顶部留白。

## 已知遗留

- persistence / api / domain 少量内部注释、`SubmitWords`、`BrowserTools` 里还有「申请 Agent / 对话 Agent」旧称（用户可见文案 `JobPage.tsx:170, 253` 与 `memory-update/SKILL.md` 已于 2026-12-14 清理并升级 `memory-update` 为 `version: 2`）。
- 丢弃后旧线程不计入 `awaitIdle` / `activeJobs`。
- `SubRuns` 仍是 3s 轮询；`StatusChecks.attention` 重启清空。
- K01–K26 题卡复跑未运行（`storage/eval/cases/` 题卡均待填真实 `url`）。

## 2026-12-14 macair 实机日志核验记录

通过只读检查 `macair` 运行数据目录（未读 `.env*` 与隐私内容），核实 P-003 上线后真实运行表现：

- **T02（已勾）**：`2026-12-05-001` 结束落盘 `role=note, kind=status`、`transcript.jsonl` 含 `kind=report/status`、`usage/2026-12.jsonl` 录得 306 条跨 6 种 Mode 用量、16 个 skill 正常写入；并已清理 `JobPage.tsx` 与 `memory-update/SKILL.md` 剩余旧称，验证 `npm run build` 与 `PlaybookSeederTest`（4/4）通过。
- **T03（已勾）**：`2026-12-05-001` 与 `2026-12-05-002` 真实投递中 `browser_select_option` 返回短状态码 `no_popup ... 见 skill readonly-select`，模型随后调用 `read_skill("readonly-select")` 完成填写并回读核对（`2026-12-05-001` 达 50 字段 `verified` / 5 `filled` 并 `finish`）。
- **T04（已勾，用户豁免 K01–K26）**：16 个特征 skill 已落盘，真实投递已调用新 skill `apply-preferences` 与 `readonly-select`；用户于 2026-12-14 确认豁免 `storage/eval/cases` K01–K26 题卡复跑。
- **T06（留 open）**：代码已合入，但 `macair` 上全部 27 次 `portal-check` 子运行均在 `2026-11-25`（P-003 之前），P-003 之后尚无真实批量查状态记录。
- **T07（已勾）**：`.migrations/p003-20261202-175011` 成功备份 34 文件并完成迁移；42 份 run 无旧 `plan`、118 份 `events.jsonl` 无 `LOGIN_OVERRIDE`、15 份 transcript 无缺 `status` 结果，`Turn.kind` 正常生效。
- **T08（已勾）**：3 份 `tracker/*.md` 均不含旧四列；全部 35 份 `fill-report.md` 均有对应 `fill-report.json`（含 `2026-12-05-001/002` 新生成）；`job.md` 含 `next_check_pinned: false` 等强类型键。
- **T09（已勾）**：`JobPage` 与 `styles.css` 拆分后已在 `macair` 上完成 `2026-12-05` 真实投递与 `2026-12-14` 日常界面使用，`npm run build` 退出码 0。
- **T10（留 open）**：`2026-12-05-001`（`resume-match` → `apply` 50 字段核对 → `finish` → `reflect` → 用户提交 `phase=applied`）与 `2026-12-05-002` 已在真实 Chrome 跑通；待 T04（K01–K26 确认）与 T06（实机批量查状态）关闭后收口。

## 下一步（等用户指令）

1. 在 `macair` 实测一次批量查状态（验证 `statusChecks` SSE 无轮询与需登录入口）以关闭 T06，并确认 T04 的 K01–K26 题卡是否需要补跑或直接按真实投递验收，即可关闭 T10 并归档 P-003。
