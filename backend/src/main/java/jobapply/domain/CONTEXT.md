# `jobapply.domain` 模块上下文

## 模块职责
定义 JobApply 的核心业务领域模型、ID 格式校验及候选与申请的状态机流转规则。本包保持纯内存领域逻辑，**不执行任何文件读写或网络 I/O**。

## 文件地图

| 文件 | 职责与核心类型 |
| --- | --- |
| `package-info.java` | 包职责声明：业务模型与状态机，不读写文件 |
| `ApplicationStateMachine.java` | 纯函数状态机 `next(current, transition, actor)`，驱动全部合法流转 |
| `IllegalTransitionException.java` | 非法状态跳转异常 |
| `Transition.java` / `Actor.java` | 状态跳转密封指令（`MarkLead`/`Convert`/`ChangePrepState`/`MarkApplied`/`ChangePhase`/`Close`/`Reopen`）与 `USER`/`AGENT` |
| `JobStatus.java` / `JobBucket.java` | Job 复合状态快照及工作台分桶视图 `JobBucket.of(status, application)` |
| `LeadStatus.java` / `Phase.java` | 候选池状态（`NEW`/`SHORTLISTED`/`SKIPPED`/`CLOSED`/`CONVERTED`）与申请阶段（含 `AFTER_APPLIED`） |
| `PrepState.java` / `Outcome.java` | 准备细分状态（`PREPARING`/`NEEDS_INPUT`/`FAILED`/`AWAITING_REVIEW`/`PAUSED`）与结束结局（含 `userMarked()`） |
| `Evidence.java` / `EvidenceTier.java` | `applied` 阶段必填证据（`isComplete()`）及实证分级校验 `requireKnownClaims` |
| `Job.java` / `JobPosting.java` / `JobEvent.java` | Job 主记录（`checkDue`、核心键强类型访问 `schedule()` / `closure()` / `portal()` / `leadNotes()` / `resumeChoice()` / `rounds()` 与写回 `with(JobExtra)`）、岗位信息与状态变更事件流水 |
| `JobExtra.java` 及 `CheckSchedule` / `Closure` / `PortalState` / `LeadNotes` / `ResumeChoice` / `Rounds` | P-003 D：`job.md` 核心键的值对象（查看节奏、结束记录、查官网与核准建议、调研备注、简历选择、轮次与 `next_event`）；`toExtra()` 键名与落盘格式不变，值为 null 时原来有的键写成空值、原来没有的不新增 |
| `HiringRound.java` | 笔试/面试轮次模型（`phaseOf`、`effectiveResult`、`withReview`、`toMap`/`fromMap`） |
| `AgentRun.java` / `ApplicationState.java` | 运行记录（`Turn`（带 `kind`：`report` / `status`，`Turn.report` / `Turn.status` 构造，`shownText()` 去掉发给模型的前缀）、`LastPage`、`ApprovedClick`、`Question`、`FileSlot`；`resumeFirst` 标出开始时先排简历、不开页，P-003）与填表阶段状态 |
| `ContextUse.java` | P-004 上下文占用：最近一次调模型的输入 token、窗口与按类别明细 `Part(key, tokens)`（键常量 `SYSTEM`/`TOOLS`/`SKILLS`/`MEMORY`/`STATE`/`PAGE`/`SUMMARY`/`MESSAGES`，各项之和等于 tokens）；`AgentRun.Usage.parts` 存同一份明细 |
| `SubRun.java` / `LiveRuns.java` / `SessionRecord.java` | 子 Agent 运行记录、进程内活跃运行追踪（`interrupted`，资料导入用；Job 线程 / Session / 查状态的运行态在 `workflow.RunTable`）与 Session 记录 |
| `Fact.java` / `FactClass.java` | 个人事实条目（单值/双语、`unsetOf`、`withClaim`）与 A/B/C 敏感分级 |
| `Placeholder.java` / `PersonalKey.java` | `{KEY}` 占位符解析校验与 `PRESETS` 敏感字段预设键表（`sensitive.*`） |
| `ProjectSpec.java` / `ProjectCard.java` / `Claim.java` | Project 继承配置（`parentIds`、`pinsLive`）、双语项目卡渲染与论断台账记录 |
| `Source.java` / `SourceScan.java` | 资料来源登记模型与本地目录/GitHub 扫描摘要（文件列表、跳过项、提交统计） |
| `ImportRun.java` / `ImportCandidate.java` | 导入任务状态模型与候选事实合并条目（含 `Origin`/`Alternative`/`Decision`） |
| `Ids.java` / `Language.java` / `Timestamps.java` | 路径安全 ID 校验（`requireProjectId`/`requireJobId` 等）、中英文格式化与统一时间戳 |

## 核心对外接口 / 入口
- `ApplicationStateMachine.next(JobStatus, Transition, Actor)`：唯一状态机入口；所有候选与申请状态变化均须经此校验。
- `Placeholder.keyOf(String)` / `Placeholder.of(String)` / `PersonalKey.PRESETS`：C 级占位符 `{KEY}` 的语法校验与预设键表（键前缀 `sensitive.`）。
- `Ids.require*` 与 `Ids.is*`：校验 `project`、`job`、`session`、`asset`、`source`、`importRun`、`claim` 格式，防止路径穿越。
- `ProjectCard.render(String, Language)` / `ProjectCard.format(CardFact, Language)`：按页面语言渲染项目卡与格式化带单位数值。

## 关键不变量与注意事项
- **纯函数无 I/O**：`domain` 包禁止读写磁盘、网络或读取 `.env*`；持久化由 `jobapply.persistence` 承担。
- **C 级与占位符**：`FactClass.C` 字段仅存 `{KEY}` 占位符，真实值存 `storage/settings/personal.env`，不进入领域对象与持久化文件。
- **状态机硬约束**：
  - `Phase.CLOSED` 为终态（仅 `Actor.USER` 可通过 `Reopen` 撤销 `userMarked()` 的 `APPLY_FAILED` / `GAVE_UP`）。
  - 进入 `Phase.APPLIED` 必须提供完整 `Evidence.isComplete()`（`kind` 为 `success-page` / `history-record` / `user-reported` 且 `text`、`localTime`、`verifiedAt` 非空）。
  - `Actor.USER` 在 `Phase.PREP` 下可直接将任意准备状态转为 `PrepState.PAUSED`。

## 验证命令
```bash
cd backend && JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
