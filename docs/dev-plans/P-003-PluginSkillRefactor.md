# P-003 · 借 Mode / Plugin / Skill 架构清理补丁式代码

- 对应设计：[architecture.md](../system-design/architecture.md)、[agent_runtime.md](../system-design/agent_runtime.md)、[memory.md](../system-design/memory.md)、[ui.md](../system-design/ui.md)
- 来源：[P-002-RuntimeUxPhase2.md](P-002-RuntimeUxPhase2.md)「后续大块治理待办」第 1–5 项 + 本轮调研
- 涉及模块：[harness](../../backend/src/main/java/jobapply/harness/CONTEXT.md)、[workflow](../../backend/src/main/java/jobapply/workflow/CONTEXT.md)、[tools](../../backend/src/main/java/jobapply/tools/CONTEXT.md)、[persistence](../../backend/src/main/java/jobapply/persistence/CONTEXT.md)、[api](../../backend/src/main/java/jobapply/api/CONTEXT.md)、[frontend](../../frontend/src/CONTEXT.md)
- 状态：已施工合并进 `P003`，待用户真实试用（见 [P-003-handoff.md](P-003-handoff.md)）

---

## Goal

项目已从三个 agent 改成「一个 agent + Mode（`resources/modes/*.md`）+ Plugin 钩子（`harness/plugins`）+ Skill（`SkillCatalog` / `SkillLibrary`、`storage/playbook/skills`）」。P-003 借这个架构清理散落的 if/else 补丁：能抽 Plugin 的抽 Plugin，业务指引移进 Mode / Skill，存储与前端去双轨、拆大文件，降低维护成本。用户要求写成**一个** Plan。

## 已定决策（用户确认）

- **Skill 按页面特征写，不按平台/站点写**：一个公司不会来回反复投递，按站点积累经验没有复用价值；Skill 抓控件/流程特征（看到什么样的页面就触发哪个 skill）。现有 8 个站点 playbook 不再扩充。
- **旧记录兼容走一次性迁移**：写迁移把存量数据改成新格式，迁完删兜底分支。
- **投递段与后续段是两个 workspace**：只是界面展示在一起，不合并存储，最多小幅整理；`architecture.md` 中不存在的 `jobs/<id>/thread.jsonl` 描述改成与代码一致。
- **TrackerWriter 删除 score / eligibility / next_action / blocker 四列**（用户不手工编辑 `job.md`）。

## 明确不做

- 不动 `SubmitGuard` / `SubmitWords` / `BrowserToolPolicy` / 点击拦截；不动 C 级 `{KEY}` 占位符链路（不改成 Mode 可关的插件）。
- 不动 `resources/browser/*.cjs` 补丁与浏览器底座（原待办第 6 项，仍按需）。
- 不动 memory 导入审阅管线、`AgentLoopEngine` 主循环、`ToolRegistry`。
- 不新写测试脚本或测试页；验收靠题卡与真实投递。

---

## Scope

### A. Agent 装配与插件收口
- 统一 `AgentLauncher`：替换 `JobThreadService` 1060/1130/1204 三处 `newAgent(new AgentServices(...11 参数))`、`SessionRunner` 410-414 手写构造、`OpenCodeSession` 4 处包装。
- `SubagentExecutor:37` `NEEDS_JOB` 改为 Mode frontmatter `needs-job: true`；删无调用方的 `Modes.forJob`（`Modes.java:63`）。
- `JobThreadService` 344-361 三段开场白、1132 portal-check 任务文本移进 Mode 正文；`BrowserFillTools:88` `deferred()` 靠 `contains("匹配简历")` 判断改为 run 上的结构化标志（如 `resumeFirst`）。
- `CompactionPlugin` 两份摘要提示词（54/66）移进 Mode，插件只管断点；`BaseAgent` 173-186 装配分叉随之简化。
- ending 合一：`LimitNotePlugin`、`ConversationEndingPlugin`、`ApplicationStatePlugin:318` 及两份 `STOPPED` 常量合成一个 ending 插件；`ApplicationStatePlugin` 130-139 重复读用量并入 `UsagePlugin`；`BaseAgent.run` 81-85 每次 `PlaybookSeeder.seed()` 改为启动时一次。
- 注释与 `ResumeMatch.java:288` 用户可见文案中「申请 Agent / 对话 Agent」旧称顺手改。

### B. 控件工具瘦身 + 按特征的 Skill
- `PageScripts.java`（900 行文本块 JS）拆成 `resources/browser/*.js`，三份月份解析（478/632/705）合一；脚本返回结构化 JSON；删 `PlaywrightMcpClient.readBackMatched`（418-426 中文子串反推），`verified` 结构化交给 `ApplicationStatePlugin:199`。
- `PlaywrightMcpClient` 434-560 约 125 行中文业务提示移进对应 components skill，Java 只回状态码 + 选项原文；不再往通用 JS 叠长尾特判（如 836-845 盲点箭头）。保留常见控件快捷工具的提速。
- `ResearchTools:86` `web_fetch` 描述里的 greenhouse / lever / ashby API 地址移进 research/broad-search skill。
- 按真实运行数据（38 岗位、1290 次工具调用、169 次报错）补/改特征 skill：自绘下拉与 combobox（点不动/选不中，报错最多）、转盘/滚轮日期（am-picker 三列）、只读级联、可重复条目与折叠区、上传简历后站点自动解析覆盖已填值的逐项回读、多步向导/多 tab 分块保存与保存前确认框、登录与验证码交接、公司投递额度与志愿数规则、聚合站链接→官方链接及仅 query 不同的去重、SPA 内容加载等待；把 `storage/review/lessons.md` 里的用户填写偏好沉淀成 skill。`observed_count` 回写机制如需改动列为可选。

### C. 运行态与调度收敛 + 批量查状态闭环（依赖 A）
- `JobThreadService` 7 个并发容器（158-181：discarded / stopRequested / inbox / live / releaseWhenDone / queued / running）收成单份运行态对象；修两个已确认 bug：`discard()`（671-678）未清 `running`、`workFollowup`（1055 起）入口漏检 `discarded`；三份收尾清理（984-987 / 1029-1031 / 1091-1093）合一。`SessionRunner`、`StatusCheckBatch` 走同一 launcher。
- `RuntimeEvents` 增 `statusChecks` SSE 事件；`CheckBar.tsx` 去掉 2s 轮询与 1.5s/6s 定时器；需登录/查不了的岗位保留 Tab 入口，点开登录后可重查。`SubRuns.tsx` 3s 轮询借 step 事件按 `parentRunId` 转发去掉（可选）。

### D. 存储去双轨与 `Job.extra` 强类型
- `Views` 只出 `steps`，删 `tools` 双轨（Views 197-209 / 475-535、前端 `process.ts` 118-133 回退、`api.ts` `ToolStep`）。
- `Turn` 加 `kind` 字段替代 Views 543-556 中文前缀解码（发给模型的前缀文字保留）。
- 一次性迁移：C019 前 plan→`state.steps`（`JobThreadStore` 94-96）、NOTE 前缀→`kind`、无状态结果补状态；迁完删 Views 281-284 / 570-572、`AgentRun` 262-268、`JobThreadStore` 94-96 兜底。确认存量 events 无 `LOGIN_OVERRIDE` 后删 `JobLedger.recordLoginOverride`（773-788）与 enum 值。
- `Job.extra()` 核心键强类型化：CheckSchedule、Closure、PortalState、LeadNotes、ResumeChoice、rounds / next_event；手工键原样保留。
- `TrackerWriter` 删四列；tracker / session 标签生成改为出锁后去抖异步（`JobLedger.afterChange` 1019-1029 全局锁内全库重读三遍）；`JobLedger` 按方法簇拆分。
- `FillReportWriter` 另存结构化 JSON，Markdown 只做渲染。
- 前端类型删除后端输出但前端从不读的字段（后端字段视情况）。
- `architecture.md` 改成与实际两个 workspace 存储一致。

### E. 前端拆分
- `JobPage.tsx` 13 个子组件搬到 `pages/job/`，不改逻辑。
- `styles.css` 按域拆分；删 grep 确认的死类（`.cards` / `.projgrp` / `.projbody` / `.ptag` / `label.inline` / `.bcard .ro` / `.bcard .co`）；清侧栏 4 处 `!important`（保留 `body.resizing`）；合并重复选择器。

## 施工顺序

A 先；B、D、E 可并行（文件基本不重叠）；C 在 A 之后。

---

## Acceptance

1. **A**：所有入口经 `AgentLauncher` 装配；业务开场白/任务文本/摘要提示词只在 Mode 里；ending 只有一个插件；旧称不再出现在用户可见文案。
2. **B**：`PageScripts` 无内嵌 JS、月份解析只剩一份、`readBackMatched` 已删；新增/改写的特征 skill 能被 `SkillCatalog` 列出；`storage/eval/cases` K01–K26 题卡复跑不劣于改前。
3. **C**：运行态只有一份对象；discard / workFollowup 两个 bug 不再复现；批量查状态无轮询，需登录岗位可点开登录后重查。
4. **D**：迁移跑完后兜底分支已删且存量岗位在界面正常显示；`job.md` 无四列；`architecture.md` 与代码一致。
5. **E**：页面外观与交互不变；死类与侧栏 `!important` 已清。
6. **总门禁**：`backend/` 下 `JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean verify` 退出码 0；`frontend/` 下 `npm run build` 退出码 0；用户在本机 Chrome 真实投递从打开页面走到提交前跑通。
