# 设计：投递追踪、招聘轮次、Dashboard 与面试复盘

状态：**已确认**（2026-10-22）；未施工。日期：2026-10-22。

主流程见 [workflow.md](workflow.md)。storage 结构见 [memory.md](memory.md)。

## 用户需求（2026-10-22）

- 台账的栏目要重新设计。不同公司的招聘流程不一样，投递之后可能有很多轮面试。
- 每个 Project 有一个大 Dashboard，可以是类似 Linear 的看板，也可以是别的图形。要能看出：投了多少、多少家公司走到了哪个阶段、多少还没有追踪。
- 系统不只管投递，还管后续：面试经过、考了什么、遇到什么问题、经验总结。
- 例：某个 Session 投了公司 X，进了一面。用户面试回来后在 Session 里和 AI 聊一面的情况，AI 把结果更新到台账和 Memory。日后复盘时，能按「X 一面复盘」「X 二面复盘」「X 三面挂了」找到记录，也能在「常考题」里找到这些题目。

## 核心思路：固定的「阶段」加上可变的「轮次」

公司之间的流程差异很大：有的公司只有一面加 HR 面，有的公司有笔试加五轮面试。所以拆成两层：

| 层 | 是什么 | 取值 | 用途 |
| --- | --- | --- | --- |
| **阶段 `phase`** | 所有公司都一样的大阶段 | 固定枚举（见下） | 台账分组、看板列、漏斗图。所有公司可以横向比较 |
| **轮次 `rounds`** | 这家公司实际发生的每一轮 | 可变列表，发生一轮就追加一轮 | 记录面试详情和复盘，展示进度 |

### 阶段（固定）

```text
prep        准备中（选岗、填写、待审核）
applied     已投递（有提交证据）
screening   简历筛选中
assessment  笔试 / OA / 测评
interview   面试中（不管第几轮）
offer       Offer 阶段（口头、书面、谈薪）
closed      已结束
```

`closed` 一定带结局 `outcome`：

| outcome | 含义 |
| --- | --- |
| `accepted` | 接受 Offer |
| `declined` | 拒绝 Offer |
| `rejected` | 被拒（记录挂在哪一轮） |
| `withdrawn` | 主动撤回 |
| `ghosted` | 长期无回应，由用户手动确认后关闭 |
| `not_submitted` | 准备了但最终没有投（旧记录；C024 起新的「不投了」记 `gave_up`） |
| `posting_closed` | 岗位下线了（任何阶段） |
| `apply_failed` | **投递失败**（C024）：想投、但投不成（站点拒收、重复投递、名额满、资格系统卡住、账号受限……） |
| `gave_up` | **不投了**（C024）：用户决定不投 / 不再继续 |

#### 投递失败 / 不投了（用户确认，2026-10-31，C024）

结局不再按 case 一个个加，只加两个**用户选**的结果，原因手动写：

- **谁决定**：只有用户。用户在工作台点「更多 → 投递失败… / 不投了…」，或者在工作台对话里明确对 Agent 说（Agent 调 `record_outcome`）。Agent 自己在页面上看到像是投不成时不记，用 `ask_user` 把页面原文给用户，由用户决定。
- **什么时候能记**：任何还没结束的阶段（候选 new / shortlisted、准备中的任何 `prep_state`、投递以后的任何阶段）。候选先转为申请再结束。
- **原因必填**：按钮框里不写不能确定；模型路径上用户没说原因时，Agent 先问再记。原因原话写进 `job.md` 的 `outcome_reason`，同时记 `closed_at`。所有结束（被拒、撤回、岗位下线……）有原因时也写 `outcome_reason`。
- **两种分开存**：`apply_failed` 和 `gave_up` 是两个结局，不映射到 `skipped` / `not_submitted` / `withdrawn`。`withdrawn` 仍是「在网站上撤回了申请」（后续段 `record_status`），`skipped` 仍是候选池的「不投」，`not_submitted` 只留给旧记录。
- **可以撤销**：这两种都能由用户撤销（工作台头部、Dashboard 面板），回到记之前的状态（`job.md` 的 `reopen_to` 记着，例如 `lead:shortlisted`、`prep:needs_input`、`interview`），记一条 `reopened` 事件；回到投递以后的阶段时重新排下一次查看。别的结局（`rejected`、`withdrawn`……）不撤销。
- **Session 留记录**：记下和撤销时，往这个 Job 的 Session（申请线程的，没有时发现它的）写一条系统通知，不唤醒模型。Session Agent 没有这个工具，用户在工作台里操作。
- **和其它状态的关系**：`prep_state=failed` 是 Agent 跑错、可重试，不变；`hard_gap` 只是资格结论；面试被拒仍是 `rejected`；岗位下线仍是自己的按钮。

`phase` 由轮次**自动推导**：最新一轮是笔试，阶段就是 `assessment`；是面试，就是 `interview`；出现 Offer 轮，就是 `offer`。轮次的结果是 failed，或者用户关闭申请时，阶段变为 `closed`。用户也可以手动改阶段，事件日志里会记一条。

`prep` 阶段内部在 C030 收敛为 5 个子状态 `PrepState`：`PREPARING`、`NEEDS_INPUT`、`AWAITING_REVIEW`、`PAUSED`、`FAILED`（旧版细粒度值如 `selected`、`needs_login`、`handoff_user`、`user_submitting`、`verification_pending`、`unconfirmed` 在持久化读取时通过 `fromStorage` 兼容映射），不出现在 Dashboard 的大分组里。

### 三个领域的状态（用户确认，2026-10-31，C024-fix；C030 统一）

| 领域 | 值 | 给用户看的字 | 在哪显示 |
| --- | --- | --- | --- |
| 运行状态（统一 Job Thread 含 `apply` / `followup` Mode、Session 与 Subagent） | 投递段 `queued / running / waiting_user / ready / failed / interrupted / done`；后续段、Session、Subagent `running / idle / interrupted` | 排队中 / 正在做 / 等你 / 填好了 / 出错了 / 中断了 / 投递段已结束（`done` 是投递段切换，不是申请结束）；空闲不显示 | 工作台、Session Subagent 折叠卡、侧栏的点；卡片和表格上只在 queued / running / waiting_user / failed / interrupted（与 prep 子状态重复的不挂）或后续段在跑 / 中断时挂一个小 chip |
| 申请生命周期（`phase` + `PrepState` + `outcome`） | 同上「阶段」与结局；`prep` 内部为 5 态 `PREPARING / NEEDS_INPUT / AWAITING_REVIEW / PAUSED / FAILED` | prep 用子状态；已投递「已投递」；正常结局「已结束 · 被拒」等；用户记的「投递失败」「不投了」直接写结局 | 卡片、表格、看板列、时间线、台账的主文字 |
| 候选（`lead_status`） | new / shortlisted / skipped / closed / converted | 新发现 / 想投 / 跳过 / 已下线 / 已转申请 | 候选池；跳过的在 Dashboard 的 Failures |

### 轮次（可变）

每一轮是一条记录：

| 字段 | 说明 |
| --- | --- |
| `seq` | 第几轮（1, 2, 3…），按实际发生顺序编号 |
| `name` | 公司的叫法，例如「一面」「技术二面」「Onsite Loop 1」「HR 面」 |
| `type` | 归类，便于统计：`screen-call` / `oa` / `written-test` / `assessment` / `technical` / `coding` / `system-design` / `behavioral` / `manager` / `hr` / `final` / `offer-call` / `other` |
| `scheduled_at` / `happened_at` | 约定时间 / 实际时间 |
| `format` | 线上 / 线下 / 电话；时长 |
| `interviewer_role` | 只记角色，例如「组内工程师」「部门主管」。**默认不记面试官姓名** |
| `result` | `pending` / `passed` / `failed` / `cancelled` / `unknown`（用户未同步，见下方「unknown 规则」） |
| `result_at`、`result_source` | 结果来源：`portal`（官网状态）/ `email` / `recruiter`（HR 告知）/ `user`（用户自述） |
| `review` | 指向该轮复盘文件 |
| `question_count` | 这一轮记了几道题 |

### unknown 规则（用户已确认，2026-10-22）

投递之后的状态**只来自用户在 Session 里的手动回复**（官网能查到时顺带核验）。系统不推断结果，不按阶段设不同的阈值。

- 一个事件该有下文、但用户 7 天内没有同步时，标记为 `unknown`，含义是「用户未同步」，不等于被拒或没有回应。具体情况：
  - 某一轮的 `scheduled_at` 已过 7 天，结果仍是 `pending`，这一轮的 `result` 记为 `unknown`；
  - 已投递后 7 天内没有任何更新，申请标记为 `unknown`。
- 阈值全局只有一个，默认 7 天，可以在 Project 偏好里修改。
- 用户回复后，`unknown` 就被真实结果替换；事件日志会保留「曾经是 unknown」的记录。
- `ghosted`（长期无回应）只能由用户手动关闭时选择，系统不会自动设置。
- Dashboard 的「待追踪」就是所有 `unknown` 的项。
- **C026 / C030（用户确认，2026-11-05；C030 演进）**：
  - 状态也可以来自只读 **`portal-check` 子 Agent** 在官网门户上查到的建议（`result_source=portal`），避免污染主对话上下文。建议先进 Dashboard 的「核准列表」，用户核准后才改阶段或轮次，驳回就丢掉。
  - 官网的阶段是动态的（例如 投递成功 → 筛选通过 → 笔试中 → 面试 → 意向书 → offer → 入职）。官网自己的叫法记成 `portal_stage`；几轮 OA / 面试用「轮次」记，名字就是 OA1、OA2、一面……
  - Dashboard 筛选条的阶段按这些动态阶段（最新一轮的名字，没有轮次时用阶段名）。
  - 「该查看了」= 最近查看（没查看过就从投递）+ N 天。N 由用户设：全局一个值，Project 可以单独设。
  - 台账 md 加「官网状态」列，csv 加 `portal_check`、`portal_stage`。

**公司流程模板**：`companies/<company>.md` 里可以记录「这家公司通常有哪几轮」，来源可以是官网说明、HR 告知，或者以往的经历。有模板时，看板上会显示预计的剩余轮次，用空心圆表示；没有模板时，只显示已经发生的轮次。模板只用来展示预期，**不代表**真实情况，真实轮次以实际发生的为准。

## 台账表格

分成两张表：一张一个申请一行，一张一轮一行。每一行都由后端从 Job 记录（`job.md`）生成。

### 表 0：候选池（`tracker/leads.md`，C002 起草时提出，用户确认，2026-10-22）

| 公司 | 岗位 | 城市 | 类型 | 状态 | 发现于 | 链接 | 不投原因 |
| --- | --- | --- | --- | --- | --- | --- | --- |

按公司分组，同一家公司的岗位排在一起；`converted` 的排到最后。「状态」是 `lead_status`，「发现于」是 Session。

### 表 1：申请总表（`tracker/applications.md`，每个 Project 一份，另有全局一份）

| 列 | 例子 | 说明 |
| --- | --- | --- |
| # | 12 | 本 Project 内编号 |
| 公司 | 公司 X | |
| 岗位 | Backend Engineer | 链接到 `job.md`（Session 与 Job 已解耦） |
| 类型 | 校招·全职 | 校招全职 / 实习 / 社招 |
| 城市 | 上海 | |
| 投递日 | 10-16 | 有证据的提交日期 |
| 阶段 | 面试中 | `phase` |
| 进度 | ●●◐○ 二面 · 待结果 | 实心圆 = 通过，半圆 = 进行中或待结果，空心圆 = 模板预计的轮次；后面写当前轮的名称和结果 |
| 下一件事 | 10-25 三面 | 最近的面试、笔试截止、需要用户处理的事 |
| 最近动态 | 10-20 | 最近一次轮次或状态变化的日期 |
| 最近核验 | 10-21 | `last_checked_at`，最近一次去官网或邮件查看状态的时间 |
| 同步 | ✓ / ⚠ unknown | 是否处于 unknown（用户未同步）；鼠标悬停显示距最近动态的天数 |

行按阶段分组排序：`prep` → `interview` → `assessment` → `screening` → `applied` → `offer` → `closed`。进行中的排在前面，已结束的排在最后。

全局表多一列 **Project**。每个 Project 的 `tracker/` 下有一组同名的 md 和 csv：`leads`、`applications`、`rounds`（用户已确认，2026-10-22）。每次状态变化后两种格式一起重新生成；md 给人和 AI 读，csv 展开全部字段，可以直接用 Excel 打开。 csv 包括岗位 ID、官方链接、材料、额度等全部字段。

**评分 / 资格 / 下一步 / 阻塞四列已删（P-003 用户确认）**：用户不手工编辑 `job.md`，md 和 csv 都不再有 `score`、`eligibility`、`next_action`、`blocker`；`job.md` 里已有的这些手工键原样保留，只是不进台账。

**台账异步生成（P-003）**：`JobLedger` 写完 `job.md` 和事件以后只登记「哪个 Project / Session 变了」，台账（含 `jobs-index.md`、`exports/applications.csv`、复盘汇总）和 `session.md` 的标签由后台线程在写锁外去抖（约 300 ms）合并后重新生成，最后写文件时才进锁；所以台账比 `job.md` 晚一点点更新，界面不读台账，不受影响。

### 表 2：轮次表（`tracker/rounds.md`）

| 公司 | 岗位 | 轮次 | 类型 | 日期 | 形式 | 结果 | 题数 | 复盘 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 公司 X | Backend | 一面 | technical | 10-18 | 线上 60' | passed | 5 | 链接 |
| 公司 X | Backend | 二面 | system-design | 10-22 | 线上 60' | pending | 3 | 链接 |

## Dashboard（一个页面，按 Project 选择查看）

属于前端的正式页面（施工第 6 段）。数据由后端 API 从 Job 记录计算得出，另外生成一份 `dashboard.md` 快照，供 AI 和用户在命令行里阅读。

### 布局

```text
┌──────────────────────────────────────────────────────────────────────┐
│ Project: AI Infra 2025 ▾          [本周] [本月] [全部]                 │
├────────┬────────┬────────┬────────┬────────┬────────┬────────┬────────┤
│ 投递 34 │ 公司 21 │ 筛选中 9 │ 笔试 4  │ 面试 5  │ Offer 1 │ 已结束 12│ ⚠待追踪 6│
├────────┴────────┴────────┴────────┴────────┴────────┴────────┴────────┤
│ ① 漏斗：已投 34 → 过筛 15 → 笔试 8 → 一面 7 → 二面 4 → 终面 2 → Offer 1 │
│    （可切换按「申请数」或「公司数」统计；每一层的流失按结局着色）          │
├──────────────────────────────────────┬───────────────────────────────┤
│ ② 看板（Linear 风格）                   │ ③ 接下来 7 天                   │
│ 准备中│已投递│筛选│笔试│面试│Offer│结束   │  10-23 公司Y 笔试截止            │
│ [卡片]│[卡片]│ … │ …  │[卡片 ●●◐○]│ …    │  10-25 公司X 三面               │
│ 卡片：公司·岗位·进度点·静默天数          ├───────────────────────────────┤
│ 点卡片打开对应 Session                  │ ④ 待追踪（静默超过阈值）          │
│                                       │  公司Z 已投 15 天无动静 [去查询]  │
├──────────────────────────────────────┴───────────────────────────────┤
│ ⑤ 时间线：每份申请一条圆角长条，点开看详情（C024-fix）                         │
├──────────────────────────────────────┬───────────────────────────────┤
│ ⑥ 每周节奏：投递数 / 面试数（柱状图）     │ ⑦ 复盘概览：常考题主题 Top N、     │
│                                       │    各轮次挂掉的分布                │
└──────────────────────────────────────┴───────────────────────────────┘
```

| 组件 | 回答的问题 | 计算方式 |
| --- | --- | --- |
| ① KPI 卡 | 投了多少、涉及多少家公司、各阶段各有多少 | 按 `phase` 计数；「公司」按公司去重。「投递」不含 `apply_failed`（投不成不算投递，即使之前记过投递）；投递以后才 `gave_up` 的照算（确实投出去过）。C024 加一格「没投成 / 不投了」= `apply_failed` + `gave_up`（含旧的 `not_submitted`）个数 |
| ② 漏斗 | 多少家公司走到了哪一步 | **按公司数统计**（用户已确认）：每家公司各申请里走得最远的那一层就是它的位置，一家公司在每一层最多算 1 次。统计的是「曾经到达过」这一层的公司数，不是当前停在这一层的数量。层级是固定阶段加上轮次序号（一面、二面…）。旁边可以显示每层的申请数作为参考，因为各公司允许投的岗位数不同 |
| ③ 看板 | 每个申请现在在哪 | 列等于 `phase`。**看板只读**（用户已确认）：状态只能通过在 Session 里回复来更新，并写进事件日志。C024-fix：卡片一行（公司 · 岗位 + 阶段字 + 必要的小 chip），一列超过 6 张折起；「已结束」列只放正常结局（含 `posting_closed`），不含 `apply_failed` / `gave_up` / 旧 `not_submitted` |
| ④ 待追踪 | 哪些用户还没同步 | 所有 `unknown` 的申请和轮次，见「unknown 规则」 |
| ⑤ 时间线 | 每个申请的节奏 | C024-fix：每份已投递的申请压成一条圆角长条（公司 · 岗位、走到哪一步、阶段、投递日到最近动静），按最近动静排，先显示最近 8 份、其余「更早 N 份」；点开看岗位信息、用的简历和匹配理由、阶段经过、轮次、结束原因、工作台。不含 Failures 里的 |
| ⑥ 每周节奏 | 投递和面试是否均衡 | 按周统计；投递口径同 ①（不含 `apply_failed`，C024-fix） |
| ⑦ 复盘概览 | 哪些主题常考、常在哪一轮挂掉 | 来自轮次和题库 |
| ⑧ Failures（C024，C024-fix 改名） | 哪些跳过了、没投成、不投了、为什么 | 放在看板正下方，一个池子装三类：候选池里跳过的（`lead_status: skipped`）、`apply_failed`、`gave_up`（含旧 `not_submitted`）。每行类型 chip、公司 · 岗位、原因原话、日期、「工作台 / 详情」「撤销」（用户记的两种）。存的值不变，只是显示的分组；看板、时间线、每周节奏不重复显示；候选池列表不再列跳过的，只给「Failures n」入口。`posting_closed` 不在这里。漏斗和「投递」口径同 ① |

申请总表「已结束」组在阶段后面跟结束原因，用户记的投递失败 / 不投了单独放在最后一组「Failures」（C024-fix）（截断，悬停看全文）；看板卡片悬停显示原因；`tracker/applications.md` 加「结束原因」列，csv 加 `outcome_reason`、`closed_at`。

图表实现时遵循 dataviz 规范（施工时再定具体图表库）。

## 投递之后：在工作台同一 Job Thread 的 `followup` Mode 更新

> **修订（C022 / C030）**：投递之后的更新统一在**该岗位的工作台**内进行，不再分散在 Session 里。确认已投递后，同一 Job Thread 插入 `SegmentBoundary` 并切换为 `followup` Mode（通过 `SegmentBoundaryPlugin` 隔离旧投递段填表快照，开场上下文带用的简历、JD 快照、`lead_note`、阶段与轮次、公司复盘）。`record_status` / `record_round` / `save_review` 都在工作台 `followup` Mode；官网查状态由只读 **`portal-check` 子 Agent** 执行；Session 的调研和本机操作模式均不更新投递后记录。跨工作台的经验通过 `search_experience` 检索（见 [memory.md](memory.md)「经验检索」）。

例如用户在工作台对话里反馈：

> 「X 的一面刚结束，问了限流器设计和一道 LRU，感觉第二题写得不好，面试官说一周内通知。」

Agent 的处理：

1. **识别出这是一轮面试的更新**，整理两份内容：
   - 轮次记录：一面、technical、今天、结果 pending；
   - 复盘草稿：问题列表（每题打上主题标签）、你的作答要点、自评、面试官的反馈和追问、教训。
2. **展示草稿让用户确认或修改**后写入：轮次表、Job 阶段（自动推导为 `interview`）、下一件事（等通知，提醒日期为一周后）、题库。
3. **直接写入 Memory**：例如「公司 X 的流程比模板多一轮」写进公司记忆，「系统设计题要先问清 QPS」写进经验（C014 起直接通过 `remember` 写入并在回复中提示，不再先提候选队列）。

用户回报「二面挂了」时：这一轮的 `result` 改为 `failed`，`phase` 改为 `closed`，`outcome` 改为 `rejected`，并记录挂在第几轮。Agent 会主动问一句要不要做失败复盘。

**结果来源要标注**：面试结果大多只能由用户告知（`result_source: user`），这一点和投递环节「必须有官网证据」不同。官网状态能查到时，会在追踪时顺带核验一次。

## 面试复盘与常考题

### 放在哪里

| 内容 | 位置 | 理由 |
| --- | --- | --- |
| 某一轮的复盘（原始记录） | `projects/<p>/jobs/<job-id>/rounds/<seq>-<type>.md` | 跟着申请走，是原始事实，**只有这里是用户确认过的手写内容** |
| 常考题库 | `storage/review/questions.md`（生成） | 题目和人有关、和侧重无关，所以跨 Project 汇总；每题标注出处 |
| 按公司汇总 | `storage/review/companies/<company>.md`（生成） | 再投同一家公司，或者面试前复习时用：这家公司历次各轮问过什么 |
| 经验总结 | `storage/review/lessons.md` | 从各轮复盘里提出的候选，经用户确认后写入；带来源链接 |
| 公司流程观察 | `companies/<company>.md` | 轮次模板、平均间隔、HR 习惯 |

**这样「X 一面复盘」「X 二面复盘」「X 三面挂了」三种查法都有着落**：
- 原始复盘在各自 Session 的 `rounds/` 下；
- 按公司汇总看 `review/companies/X.md`；
- 按题目复习看 `review/questions.md`。

后两份是生成文件，只有原始复盘需要你确认。

### 轮次复盘文件格式

```markdown
---
job: 2026-10-16-003
session: <记录这一轮的那个 Session>
company: 公司 X
round: { seq: 1, name: 一面, type: technical }
happened_at: 2026-10-18T14:00+08:00
format: 线上 60 分钟
interviewer_role: 组内工程师
result: passed
result_source: user
---

## 经过
（简述）

## 题目
### Q1 · 设计分布式限流器
- topic: [system-design, rate-limiting]
- canonical: q-rate-limiter          # 归并到题库中的同一道题
- 我的作答：令牌桶 + Redis 计数……
- 自评：没讲到多机时钟漂移
- 追问：如何应对热点 key？
- 复习状态：todo                      # todo / reviewed / mastered

### Q2 · LRU Cache（手写）
- topic: [coding, data-structure]
- canonical: q-lru-cache
- …

## 面试官反馈
## 教训（候选）
- 系统设计先问清 QPS 和一致性要求再动笔
```

### 题库（生成）

`review/questions.md` 按主题分组，每道归并后的题目（`canonical`）显示以下信息：

- **出现次数**：被问过几次，这就是「常考」的依据；
- **出处列表**：哪家公司、第几轮、哪个 Project，并链接到原始复盘；
- **最近的复习状态**。

主题按出现次数排序。归并时，Agent 会建议「这题和 `q-rate-limiter` 是同一道」，由用户确认后写入 `canonical`。

### 隐私

- 复盘只存在本地，不进 Git，不发给外部服务（与 `dev-limit.md` 一致）。
- 默认不记录面试官姓名和联系方式。
- 有的公司要求候选人对面试题保密，是否记录由用户自行判断。

## 匹配反馈与提醒（遗漏检查第 9、10 项，已确认）

- **匹配反馈**：第一版不做自动评估。你在候选池里标的「想投 / 不投」及原因写进 `job.md`，以后用来调整评分权重。
- **提醒**：第一版只在 Dashboard「接下来 7 天」和Project 主页里提醒，系统通知后置。

## 对其他文件的影响

- `workflow.md`：状态机改为「阶段 + prep 子状态 + 轮次」；施工顺序加入追踪和复盘。
- `memory.md`：storage 树加入 `rounds/`、`review/`、`tracker/rounds.md`；Session 记录加入 `phase`、`outcome`、`rounds`。

## 已确认（2026-10-22；C022/C026/C030 对齐）

1. 7 个阶段加 9 种结局（含 `apply_failed` / `gave_up`），够用；`prep` 内部为 5 态 `PrepState`（`PREPARING / NEEDS_INPUT / AWAITING_REVIEW / PAUSED / FAILED`）。
2. 投递后的状态更新在工作台统一 Job Thread 的 `followup` Mode 进行，官网门户查询由只读 `portal-check` 子 Agent 执行；用户未同步的记为 `unknown`。
3. 看板只读，状态通过工作台更新或官网查状态核准来更新。
4. 漏斗按公司数统计，因为各公司允许投的岗位数不同。
5. 题库跨 Project 汇总。
