# 设计：Project / Session 与本地 Memory 文件结构

状态：**已确认**（2026-10-22）；未施工。日期：2026-10-22。2026-10-22 追加「资料导入与画像」（用户确认四层、证据分级和中英双语）。

主流程见 [workflow.md](workflow.md)。来源经验见 [research-codex.md](../reference/research-codex.md)。

## 产品形态（用户给出，2026-10-22）

- **界面类似 Claude**：左侧是 Project 列表，每个 Project 下面是 Session 列表；中间是对话区；右侧可以看当前申请的状态和填写报告。
- **Session 只能存在于 Project 里**，不允许有游离的对话。
- **Project = 一种求职侧重**。每个 Project 有自己的本地 Memory：用哪份简历、强调哪些经历、个人信息截至哪个时间点。
  - 例：Project A 基于 2020 年的个人信息；Project B 是更新后的 2024、2025 年信息。
  - 不同 Project 在时间线上有继承关系，但彼此相对独立，可以**同时并行**，用两份不同的简历。
- **base**：所有 Project 共同继承的个人基础信息，放在 `storage/base/`。
- ~~一个 Session 基本对应投递一份简历~~ → **2026-10-22 修订**，原因见下一节。

## 修订：Session 与岗位解耦（用户提出，2026-10-22）

用户指出原模型的三个问题：
1. **同一家公司可以投好几个岗位**，而且这些岗位不一定符合 Project 名字所指的方向（例如一个叫「AI Agent」的 Project，匹配到的可能是三个后端岗）。
2. **调研和投递不在同一个 Session 里完成**。Web research 可能先找到一批公司和岗位，写进本地的推荐列表，过了一个、两个甚至好几个 Session 才开始投。
3. **一个 Session 的工作量不固定**：可能只做调研；可能调研加投递；也可能调研出很多结果，但受上下文等限制只投了一两个。

修订后的模型：

| 对象 | 是什么 | 生命周期 |
| --- | --- | --- |
| **Project** | 一份资料版本 + 一组偏好（简历版本、信息时间点、城市、方向权重） | 长期 |
| **Job（岗位）** | 一个具体岗位。先作为**候选**进入候选池，你选定后**转为申请**，之后经历各轮直到结束 | 跨多个 Session |
| **Session** | 一次对话 / 一段工作。可以做调研、投递、复盘中的任意组合，可以涉及零个或多个 Job | 一次对话 |
| **Company（公司）** | 全局。一家公司下面挂多个 Job，额度按公司或招聘项目计算 | 长期，跨 Project |

- 关系：Project 1─N Job，Project 1─N Session，Session N─N Job（通过事件日志里的 `session` 字段关联），Company 1─N Job。
- **Session 的类型不需要预先选**。系统根据 Session 里实际发生的事自动打标签：`research`（新增了候选）、`apply`（推进了申请）、`review`（记录了轮次或复盘），可以同时有多个标签。
- **跨 Session 接力**：每个 Session 结束时生成一段交接摘要，例如「本次调研出 12 个候选，投了 2 个，另有 1 个停在关卡 B」。新开 Session 时，Agent 先读候选池和未完成的事项，主动提出「下一家投什么」。
- **申请与后续共用一个 Job 线程**：线程 id 是 job id，由 `JobThreadStore` 存盘，投递段在 `runs/<job-id>.json`、后续段在 `jobs/<job-id>/followup/`（两个 workspace，不合并存储）。一个申请可以在 Session A 里填到一半，停在关卡 B，再到工作台或另一个 Session 里继续，投递后同一线程通过 `SegmentBoundary` 切换为 `followup` Mode。
- **Project 命名**：Project 代表「资料版本 + 偏好」，不代表岗位类别，里面的岗位不必和名字一致。建议用资料版本来命名，例如「2025 秋招 · 资料 v2」「2024 版 · 后端简历」。名字可以随时修改，修改不影响内部数据。

## storage 目录

**位置由用户选（用户确认，2026-10-27，C017）**：storage 根目录可以是任意文件夹，记在 storage 外面的 `~/Library/Application Support/JobApply/app.yaml`（只有 `storageRoot` 一项，不放密钥）。取值顺序：命令行 / 环境变量 `JOBAPPLY_STORAGE_ROOT` → `app.yaml` → 默认（开发时 `../storage`）。首次打开 App 和设置页里选；换位置要重启后端，不复制、不移动旧数据。`settings/.env`、`settings/personal.env` 跟着所选的 storage 走。

```text
storage/                              # 整个目录被主仓库 .gitignore 忽略
│
├── base/                             # 全局个人基础信息（所有 Project 继承）
│   ├── facts.md                      # 事实层：身份、联系方式、教育、经历、技能、链接；每条带来源 / 确认日期 / 精度 / 有效期；文字类字段中英双语
│   ├── projects/<slug>.md            # 事实层：项目卡（见「资料导入与画像」）
│   ├── profile.md                    # 画像层：方向、技能分组 → 依据、亮点、定位（由事实层推出，用户可改）
│   ├── glossary.md                   # 中英术语对照（学校、公司、技术名词的固定译法）
│   ├── ledger.md                     # 证据层：论断台账（只给经历、技能、项目成果、量化指标用）
│   ├── evidence/<source-key>.md      # 证据层：每个来源一张清单卡（可以重新生成）
│   ├── sources.md                    # 来源层：本地目录、GitHub 公开仓库的登记（上传的原件在 assets.md）
│   ├── import-runs/<run-id>.json     # 一次整理的状态：来源、估算、进度、候选和用户的决定；不放原文
│   ├── conflicts.md                  # 待核对冲突与空缺
│   ├── writing.md                    # 通用写作偏好
│   ├── assets.md                     # 来源层：原件索引，只登记用户在资料页上传的原件（键 a-YYYY-MM-DD-NNN、文件名、类型、大小、SHA-256、上传时间、说明、分类、Project），不登记副本、解析文本、日志和对话里发来的文件。分类：简历（属于一个 Project，未归属的 Agent 看不到）/ 通用资料（无 Project，所有 Project 都看得到）。2026-11-07，C004-A-fix
│   └── originals/                    # 原件统一保存在这里（简历 docx/pdf、补充 PDF、照片等）；一条登记一个文件，同一文件在两个 Project 各传一次就各存一份
│
├── projects/<project-id>/            # 一个求职侧重
│   ├── project.md                    # frontmatter：继承关系、目标方向、默认简历；正文：这个侧重的说明
│   ├── overrides.md                  # 覆盖 / 补充 base 的事实（同一键名，带来源与日期）
│   ├── preferences.md                # 本 Project 的城市、方向、全职/实习、届别、评分权重
│   ├── candidates.md                 # 待确认的 Memory 候选（来自本 Project 的 Session）
│   ├── jobs/<job-id>/                # 一个岗位：候选 → 申请 → 各轮 → 结束，跨多个 Session
│   │   ├── job.md                    # frontmatter = 岗位与申请的当前状态（单一事实来源）；正文 = JD 快照、资格映射、本次答案、授权、证据
│   │   ├── rounds/<seq>-<type>.md    # 每一轮的记录与复盘（用户确认的原始内容）
│   │   ├── events.jsonl              # 追加式事件；每条事件带 session 字段（C024 加 reopened：撤销投递失败 / 不投了）
│   │   ├── run-log.jsonl             # 填写过程日志：工具、守卫结论、按钮用途、用户反馈；不记填写的值和快照全文
│   │   ├── fill-report.md            # 关卡 B 的填写报告（渲染给人看；P-003 起结构化内容另存 fill-report.json，恢复填写读 JSON）
│   │   ├── fill-report.json          # 填写报告的结构化内容
│   │   └── followup/                 # Job 线程后续段：transcript.jsonl（对话）、followup.md（上一次运行状态）、attachments/；投递段在 storage/runs/<job-id>.json
│   ├── sessions/<session-id>/        # 一次对话：调研 / 投递 / 复盘的任意组合
│   │   ├── session.md                # 标题、自动标签、涉及的 job 列表、结束时的交接摘要
│   │   ├── transcript.jsonl          # 对话原文（不压缩，可追溯）
│   │   └── compactions.jsonl         # P-002：上下文压缩断点（只追加；每行 at / from / up_to / summary / reason / tokens / window）
│   ├── subruns/<subId>.json          # C030：Depth=2/3 Subagent 独立运行记录与精简回传摘要
│   └── tracker/                      # 生成：leads / applications / rounds 各一组 md + csv，以及 dashboard.md 快照
│
├── review/                           # 复盘（跨 Project，按人汇总），详见 tracking.md
│   ├── questions.md                  # 生成：常考题库（按主题、出现次数）
│   ├── companies/<company>.md        # 生成：某公司历次各轮问过什么
│   └── lessons.md                    # 经验总结（由 Agent 直接维护或由 reflect 子 Agent 沉淀）
│
├── playbook/                         # 流程记忆（跨 Project 共享，和个人侧重无关）；按「它是什么」组织，不按站点（用户确认，2026-10-22）
│   ├── skills/                       # 格式兼容 Hermes / agentskills（见 research-hermes.md §5）；上下文里只放名字和描述，需要时读正文
│   │   ├── apply-form/SKILL.md       # 通用：观察页面、多页表单、保存并回读、按钮用途怎么判断
│   │   ├── components/<name>/SKILL.md  # 按 UI 组件：级联城市、日期、只读下拉、上传、简历解析校正……任何公司官网都能用
│   │   └── platforms/<name>/SKILL.md   # 按招聘系统：Moka、飞书、Workday……观察到再加
│   └── sites/<host>.md               # 不是 skill：平台猜测、站点观察记录
├── modes/<name>.md                   # C030-fix：用户自己的 Mode（同名覆盖内置的，也可以新加子 Mode）；每次运行开始时读，写错时这次运行报错。不复制内置的进来
├── companies/<company>.md            # 公司记忆（跨 Project 共享）：招聘项目、额度规则及证据、已用额度、账号标识、排除原因
├── jobs-index.md                     # 生成：所有 Project 的岗位与申请总台账（防止跨 Project 重复投递）
├── settings/                         # 应用设置，见 ui.md「模型设置」
│   ├── computer-use.yaml             # Chrome 全局开关 enabled，默认 false。与 Session 的本机操作独立
│   ├── models.yaml                   # 模型供应商、接口格式、Base URL、模型名、用途分配；只写 key 的变量名
│   └── .env                          # API key（保存在本地 .env，底线见 dev-limit.md）
├── browser/sites.md                  # 站点登录登记（全局，因为浏览器只有一个）
├── uploads/                          # 已选文件的编号副本，按当前申请的文件清单上传
├── model/RAG/                        # C022：本地 ONNX 嵌入模型（multilingual-e5-small），第一次用时下载
├── cache/                            # 可以随时删除：rag/（经验检索的向量索引，可重建）、lead-groups.json（候选池公司名 / 地点归并映射，可删除重建）、web/（抽取结果）、playwright-mcp/（默认模式的临时输出目录）
└── exports/                          # 全局台账的 csv（各 Project 的 csv 在各自 tracker/ 下）
```

默认 Playwright MCP 模式不向模型附加浏览器截图。开启 Computer Use 后的投递画面与 Session 本机操作的原生窗口画面只在内存中处理。经本机遮蔽后，画面仅供下一次模型请求使用，既不写入 `storage/`，也不作为用户上传的附件保存。

### 为什么这样分

| 放在哪里 | 内容 | 理由 |
| --- | --- | --- |
| `base/` | 一个人不会变、或者变了所有侧重都要跟着变的东西 | 改一次，所有 Project 继承 |
| `projects/<id>/` | 侧重相关的：简历版本、经历的强调方式、某个时间点的信息快照、偏好 | 并行的两份简历互不污染 |
| 全局（`playbook/`、`companies/`、`jobs-index.md`、`browser/`、`settings/`） | 和侧重无关、但和这个**人**有关的东西 | 额度、投递历史和登录账号是按人算的。如果放在 Project 里，两个 Project 可能重复投同一个岗位，或者把一家公司的额度用超 |

## 继承与解析

`project.md` frontmatter：

```yaml
id: ai-infra-2025
title: AI Infra / 平台后端（2025 版信息）
inherits: [base]                      # 也可以是 [base, projects/backend-2024]，形成时间线
base_pin: live                        # 只能是 live（跟随 base 最新）：storage 不做版本控制，取不到旧版本
default_resume: resume-ai-2025        # 引用 base/assets.md 的键
status: active | archived
```

填表时取值顺序（先命中先用）：

```text
本 Session 中用户确认的答案
  → 本 Project 的 overrides.md
    → 父 Project（按 inherits 顺序）
      → base（当前版本）
```

- 每个字段在填写报告里**都标出来源层**，比如「来自 Project ai-infra-2025 / overrides，2026-10-13 确认」，方便你在关卡 B 一眼看出是哪一层给的值。
- overrides 可以显式写 `unset`（条目里写 `- unset: true`），表示「这个侧重下不要用 base 的这条」。
- 父 Project 这一层只取父 Project 的 `overrides.md`（当前版本）；base 这一层一律按**本 Project** 的 `base_pin` 取版本。`inherits` 必须包含 `base`，`base` 永远是最后一层（用户确认，2026-10-22）。
- `base_pin` 原来可以固定到某个时间点；storage 不做版本控制以后（2026-10-23）只能是 `live`。要保留「2020 年那一版信息」，就新建一个 Project，把那时的写法放进它的 `overrides.md`。
- 父子 Project 之间不允许出现循环继承，后端加载时要检测。
- ID（用户确认，2026-10-22）：job id 为 `YYYY-MM-DD-NNN`，跨所有 Project 按日期编号，因为它也是申请线程的 thread id；session id 为 `s-YYYY-MM-DD-NNN`；project id 由用户给出，只允许小写字母、数字和 `-`。

## Session 与 Job

- **运行时线程分为三类，均以 JSON / JSONL 文件存盘**：
  - 对话线程（thread id = session id）：存放在 `sessions/<session-id>/transcript.jsonl`，管这次对话；
  - Job 线程（thread id = job id）：由 `JobThreadStore` 管理，是两个 workspace、不合并存储（P-003 用户确认）——投递段在 `runs/<job-id>.json`，后续段在 `jobs/<job-id>/followup/transcript.jsonl`；界面上显示在同一个工作台，在哪一段只看 `job.md` 的 `phase`；
  - Subagent 运行记录（C030）：存放在 `projects/<project-id>/subruns/<subId>.json`，记录 Depth=2/3 子任务状态与回传摘要。

  关闭应用、隔天再打开，都能直接读回这些文件继续运行。
- 对话原文完整保存在 `transcript.jsonl`。给模型的上下文可以压缩，但原文不压缩。Session 上下文占用达到压缩阈值（默认 80%，P-004 起可在上下文面板调整）或服务商报超长时由 `CompactionPlugin` 写一份结构化摘要，断点追加到同目录的 `compactions.jsonl`（`from` 是 `transcript.jsonl` 里开始保留原文的下标），之后发给模型的是「摘要锚点 + `from` 之后的原文」；`transcript.jsonl` 一行不改，界面在断点处显示可折叠的「已自动压缩早期上下文」分隔条。
- **候选池**：调研产出的岗位写成 `jobs/<job-id>/job.md`，`lead_status` 取值为 `new`（新发现）/ `shortlisted`（你标记想投）/ `skipped`（跳过，注明原因；界面上和投递失败 / 不投了一起在 Dashboard 的 Failures，C024-fix）/ `converted`（已转为申请）。生成的 `tracker/leads.md` 按公司分组，同一家公司的多个岗位排在一起，同时生成 `tracker/leads.csv`。
- **转为申请**：你在对话里说「投澜川的这两个」，或者在候选池里勾选，对应的 Job 就从候选转为申请（`phase: prep`）。转换前先查 `jobs-index.md` 和 `companies/<company>.md`：别的 Project 是否已经投过这个岗位，这家公司的额度还剩多少（未核实就写未核实）。命中时提示你，由你决定是否继续。
- **Session 结束时的交接摘要**写进 `session.md`，下次开新 Session 时 Agent 先读它。

## 新建 Project（用户已确认，2026-10-22）

流程：**继承 + 用户上传文件或输入文字 → Agent 提取 → 用户核实 → 写入**。

1. **选继承**：选 `inherits`（base，或者 base 加某个已有 Project），`base_pin` 固定为 `live`（跟随最新）。
2. **上传或输入**：上传这个 Project 要用的简历和资料（Word / PDF / Markdown / 纯文本），或者直接粘贴一段文字。上传的原件存进 `base/originals/`，登记到 `base/assets.md`：简历归属这个 Project（资料页每行一个 Project 下拉框，可改），成绩单、证书等是通用资料，不归属 Project。Agent 只看本 Project 的简历和全部通用资料；同一份简历要给另一个 Project 用就在那里再传一次（2026-11-07，C004-A-fix）。
3. **提取**（2026-10-22 起按下面「资料导入与画像」的四层流程做；这里的对比规则不变）：后端用文档读取工具把文件转成文本，Agent 从中提取候选事实（教育、经历、项目、技能、链接），并**和继承来的事实做对比**：
   - 新增：继承里没有的；
   - 不同：和继承的值不一样（例如学位写法、项目日期）；
   - 相同：直接沿用。
4. **核实**：用「带选项提问」逐组给你确认（参考 Hermes 的 clarify：每个问题给出选项，并且总有「其它」）。「不同」的条目由你选：写进本 Project 的 `overrides.md`（只影响这个 Project）、更新 base（影响所有跟随 base 的 Project）、或者写进 `conflicts.md` 以后再定。
5. **写入**：确认后写文件。C 级内容（证件号、工作授权等）即使出现在文件里也**不提取、不写入**。

### 文档读取工具

| 格式 | 库（Maven Central 最新版，2026-10-22 查询；施工时钉精确版本） |
| --- | --- |
| 统一入口（自动识别类型） | Apache Tika `tika-core` / `tika-parsers-standard-package` 4.1.0 |
| PDF | Apache PDFBox 3.0.8（Tika 内部也用它） |
| Word（docx） | Apache POI `poi-ooxml` 6.0.0（Tika 内部也用它） |
| Markdown / 纯文本 | 直接读取 |

- 倾向只引入 Tika 一个入口，由它统一处理各种格式。
- 扫描件 PDF（图片，没有文字层）需要 OCR，**后置**；遇到时提示你换成文字版或直接粘贴文字。
- 提取结果只用于生成候选，原文件不修改。
- Hermes 的 `productivity/ocr-and-documents` skill 是 Python 实现，只作参考。

## 资料导入与画像（用户确认，2026-10-22）

用户可能丢进来很多东西：简历、成绩单、项目文档、本地的项目文件夹、GitHub 链接。这一节规定怎么把它们变成可以填表、写简历的事实和一份个人画像。分层参考了用户本地作品集的「外部证据 → 论断台账 → 结构化内容 → 输出」，以及旧投递工作区 `PROFILE.md` 的教训（一个文件按日期追加，事实、偏好、写作素材混在一起，只增不减）。

### 四层（用户确认）

| 层 | 文件 | 内容 | 谁写 | 是不是事实来源 |
| --- | --- | --- | --- | --- |
| 1 来源 | `base/assets.md` + `originals/`（上传的原件）；`base/sources.md`（本地目录、GitHub 公开仓库） | 原始材料。本地目录和 GitHub 只登记、只读，不复制进 storage | 系统登记 | 是（原始材料） |
| 2 证据 | `base/evidence/<source-key>.md`（每个来源一张清单卡）；`base/ledger.md`（论断台账） | 清单卡：这个来源里有什么、涉及哪些项目和经历。台账：一条论断一行，出处可选 | 模型起草，系统检查，用户确认时更新状态 | 否；清单卡可以重新生成 |
| 3 事实 | `base/facts.md`（原子事实）；`base/projects/<slug>.md`（项目卡）；`base/glossary.md` | 填表和写简历只从这一层取值 | 只有用户确认后才写入 | **是** |
| 4 画像 | `base/profile.md`；各 Project 在 `preferences.md` 里选要突出的项目和顺序 | 方向、技能分组 → 依据、亮点、定位 | 模型生成，用户可改 | 否；由第 3 层推出 |
| 输出 | `projects/<id>/`、`jobs/<id>/` | 简历版本、表单答案、填写报告 | 各流程 | — |

Project 的 `overrides.md` 仍然覆盖第 3 层，继承规则不变（见「继承与解析」）。

### 来源与使用：用户确认优先（用户修订，2026-10-22）

求职表达遵循 [base.md](base.md)「求职表达与包装」。以下规则取代原先的强制证据链和措辞限制。

| 字段 | 例子 | 要求 |
| --- | --- | --- |
| **基础信息** | 姓名、联系方式、链接、语言能力、教育的学校 / 学位 / 专业 / 起止时间 | **用户确认即可**。`source` 写 `user-confirmed` 或 `resume:<原件键>`，不建台账行 |
| **求职内容** | 工作和实习经历（职责、时间、团队）、技能、项目成果、量化指标 | 用户确认后即可使用。`claim`、关联项目、出处和测试条件按已有材料补充，均为可选，不作为保存或使用门槛 |

台账用于辅助整理，可写论断、类别（经历 / 技能 / 成果 / 指标）、来源、出处定位、值和条件、状态、用途。出处和条件允许留空；用户补充可记为 `user-confirmed`。

- **状态**：`verified`（实现、提交历史或文档能支撑）、`partial`（只支撑一部分）、`owner_attested`（你本人确认，但仓库里找不到证据，例如团队项目、代码没保留）、`discrepancy`（材料之间矛盾，写进 `conflicts.md`，两边都不自动改）、`needs_verification`（尚待用户确认）。
- **用途**：`forms_and_resume`（可以填表、写简历）、`interview_only`（只用来准备面试）、`none`。
- **来源参考**：代码、提交历史、文档、测试、简历与本人补充用于互相补充，不设覆盖用户决定的固定优先级。状态描述材料情况；用户确认的内容默认可用于简历和填表，具体用途由用户调整。
- **团队项目**：按目标岗位突出个人贡献，可使用「主导」「负责」「独立完成某模块」等用户认可的表述；团队人数可选。不以项目属于团队或包含特定措辞为由拒绝保存。

### 中英双语：一份结构化事实，两种语言的描述（用户确认）

以后既要填中国公司的中文网申，也要填英文申请表。两种语言共用同一份结构化事实，不维护两套数据：

- **与语言无关的字段只存一份**：日期、数字和单位、团队人数、技术栈、链接、论断引用。
- **文字字段成对保存**（`zh` / `en`）：职责、项目一句话介绍、成果描述等。专有名词（学校、公司、学位的官方中英文名）也成对保存，固定译法记进 `glossary.md`。
- **数字表达**：可以直接在描述里写数字，也可以用 `{{fact:<键>}}` 复用结构化值；引用为可选。中英文的数字差异提示用户核对，不因直接写数字拒绝保存。中英文的小节仍须一一对应。
- **另一种语言由模型起草，你确认**：没有确认过的译文标为未审阅，填写报告里会提示。
- **填表时按页面语言取值**：中文页面取 `zh`，英文页面取 `en`，日期等格式按语言输出。

### 来源和导入方式（用户确认）

- **页面上传**：沿用 C004-A 的「资料」页，原件复制进 `base/originals/`。
- **本地目录**：你指定一个目录，后端只读扫描，**不复制**；在 `sources.md` 里记下路径、扫描时间和读过的文件清单（带哈希）。代码仓库只读 README、文档、依赖清单和提交历史摘要。**一律跳过**：`.env*`、私钥和证书、`credentials*` / `secrets*` 一类的文件，`.git/` 内部对象，`node_modules/`、`dist/`、`build/` 等生成目录，以及大文件和二进制文件。
- **GitHub**：**只读公开仓库**，按 `owner/repo` 读取，固定到读取时的 commit SHA；只读 README、仓库信息、语言、topics、文件列表、依赖清单和提交摘要。只访问 GitHub 的接口，不做通用的网页抓取。

### 流程

```text
登记来源 → 每个来源做一张清单卡（材料多时先逐个文件摘要，再按来源合并）
  → 拆成台账论断 + 候选事实 + 候选项目卡（按项目别名合并多个来源，去重）
  → 分组请你确认：各类条目均可编辑和确认，有出处和状态时一并展示，不要求补齐证据才能确认
  → 写入第 3 层（冲突进 conflicts.md）→ 重新生成第 4 层画像（作为候选，你确认后替换）
```

- 以后再加材料，只处理新增或变化的来源，结果和已有的事实对比（新增 / 不同 / 相同，规则同「新建 Project」）。
- 导入前先估算会读多少文字、调用几次模型，请你确认再开始。
- 发给模型的只有扫描出的文字，不带 Key；C 级内容不提取（同「新建 Project」第 5 条）。清单卡和台账只存出处和简短摘要，不存大段原文。

## 站点在线简历与备份（遗漏检查第 2、8 项，已确认）

- **在线简历**：`companies/<company>.md` 里按账号记录这个账号在线简历的状态：最近一次完善和核对的时间、已核对的栏目（教育、项目、附件等）、已知的解析问题。同一账号再投时，先只读核对，只补差异，不重复全量填写。
- **备份**：`storage/` 不上传。首次使用引导里建议开启 Time Machine，备份 `storage/`。

## 事实条目格式

```markdown
## education.masters.program_name
- value: <值>                        # 与语言无关的值；文字类字段改用下面两行
- zh: <中文> / en: <English>          # 文字类字段成对保存（2026-10-22，见「资料导入与画像」）
- class: A | B | C                   # 字段分级；C 级的值只能是占位符 {KEY}（2026-10-24，C014）
- source: user-confirmed | resume:<键> | portfolio-meta:<路径> | site-observed
- claim: <台账论断 id>                # 可选，关联已有台账论断
- confirmed_at: 2026-10-13
- valid_from / valid_to: 2025-01 / —  # 用于时间线：这条信息从什么时候起成立
- precision: year-month               # 不补造精度
- notes: 与旧简历写法不一致，见 conflicts.md#degree-name
```

- 精度只能保持或降低，不能凭空提高。
- 同一含义的字段不能互相替代：degree、major、college、当前居住地、籍贯、意向城市各自独立。
- 冲突写进 `conflicts.md`，填表时提示你确认，不自动选一个。

## 字段分级

| 级别 | 例子 | 存放 | 填写方式 |
| --- | --- | --- | --- |
| A 普通事实 | 学校、专业、技能、项目描述、链接 | base / overrides | Agent 自动填写，在关卡 B 报告中列出 |
| B 个人信息 | 姓名、手机、邮箱、照片、精确日期、地址 | base / overrides（`class: B`） | **Agent 能填的统一填完，再交给你在关卡 B 审核**（用户已确认，2026-10-22）；报告里高亮这一类字段 |
| C 敏感 / 法律 | 证件号、工作授权、签证担保、人口统计、健康、薪资期望、法律声明 | 资料里只存占位符 `{KEY}`，真实值在用户自己维护的 `storage/settings/personal.env`（用户确认，2026-10-24，C014） | 有占位符且 personal.env 有值：Agent 填占位符，本机结构化表单工具在写入目标控件时换成真实值，模型、日志、报告只看到占位符；没有占位符的照旧由你在浏览器里亲自填写 |

## Memory 写入（Agent 直接写入，用户确认，2026-10-24，C014；C030 补充）

Agent（对话、申请与后续工作台）发现值得留下的个人事实、站点观察、公司记忆、经验时，通过 `Memory` 插件的 `remember` 直接写进本地 memory，写了什么在回复里提一句，用户不满意就说、Agent 再改。C030 投递后如出现摩擦信号，还会派生 Depth-2 `reflect` 子 Agent 读取 `run-log.jsonl` 与 `fill-report.md` 直接优化本地 Memory / Skills。C 级明文仍然拒绝写入，只能登记 `{KEY}` 占位符。个人事实默认写进当前 Project；`storage/` 不做版本控制（2026-10-23 用户确认）。

## Job 记录（`job.md` frontmatter）

```yaml
id: 2026-10-22-001
project: 2025-fall-v2
company: <公司>                       # 对应 companies/<company>.md，同一公司可以有多个 Job
discovered_in: <session-id>            # 在哪个 Session 里作为候选发现
source: web-search | ats-api | user-link
lead_status: converted                # new / shortlisted / skipped / converted
skip_reason: null
site: moka | feishu | self-campus | workday | ...
recruitment_project: <招聘项目或批次>
title: <岗位名>
job_id: <官方 ID>
type: campus-fulltime | intern | experienced
city: [<城市>]
url: <岗位链接>
history_url: <官方投递历史页>
phase: interview                      # 只在 lead_status=converted 后才有；固定阶段，由 rounds 推导，见 tracking.md
prep_state: null                      # 只在 phase=prep 时使用（5 态）：PREPARING / NEEDS_INPUT / AWAITING_REVIEW / PAUSED / FAILED（兼容旧值读取）
outcome: null                         # 只在 phase=closed 时使用：accepted / rejected / withdrawn / apply_failed / gave_up …
outcome_reason: null                  # C024：结束的原因（用户原话）；投递失败 / 不投了必填，其它结局有原因时也写
closed_at: null                       # C024：结束的时间
reopen_to: null                       # C024：投递失败 / 不投了记之前的状态（例如 prep:needs_input），撤销时回到它
rounds:                               # 只放摘要；每一轮的详情在 rounds/ 目录下
  - { seq: 1, name: 一面, type: technical, happened_at: ..., result: passed, result_source: user }
next_event: { what: 三面, at: ... }
score: 8.1
eligibility: meets | equivalent_pending | hard_gap
materials:
  resume: { asset: resume-ai-2025, upload_name: <文件名>, sha256: <哈希> }
  attachments: [...]
authorization: { scope: job | batch:<id>, granted_at: ..., covers: [select, materials] }
evidence:
  submitted: { kind: success-page | history-record, text: "<官网原文>", official_time: ..., local_time: ..., verified_at: ... }
last_checked_at: 2026-10-22T10:00:00-04:00
# C026：官网查状态的最近结果、待核准的建议、核准过的官网阶段名、下次查看是否按明确日期钉住
portal_check: { result: found | needs_login | not_found, stage: <官网阶段原文>, quote: <原文>, url: ..., checked_at: ... }
status_proposal: { stage, quote, url, at, phase?, outcome?, round?: { name, type, result } }   # 没有时为空
portal_stage: <核准过的官网阶段名>
next_check_pinned: false
next_action: <下一步>
blocker: <阻塞原因>
```

`jobs-index.md`、各 Project 的 `tracker/`、`review/` 下的生成文件，都由后端从这些 frontmatter 和 `rounds/` 生成，并注明「生成文件，请勿手改」。表格栏目与 Dashboard 见 [tracking.md](tracking.md)。

## 存储格式

### 分层保存与引用读取的选型理由（用户补充确认，2026-10-24）

用户明确：选择分层 Markdown 的核心原因是保留逻辑归属与来源关系，而不只是数据量小或便于编辑。同一项目的不同内容、同一求职范围内的不同 Job，语义相似度可能较低，但逻辑上属于同一上层对象。将它们混在扁平向量索引中仅靠相似度召回，可能截断这种关联。

设计保留三个阶段的数据：原始材料、清洗整理后的资料、运行过程中的记录。它们对应现有来源 / 证据 / 事实 / 画像分层以及 Job / Session 记录，不新增一套平行目录。上层概要保留指向下层内容及原件的链接或来源引用；模型根据任务判断是否需要详情，通过读取工具沿引用追溯材料。

用户说明，这一设计思路来自早期对 SillyTavern（酒馆）的研究。此处记录用户给出的设计来源，不将其写成已完成的 SillyTavern 源码核验，也不宣称现有工具已经支持任意 Markdown 链接的自动递归读取。

本项目不以扁平向量相似度检索代替业务层级和来源关系。这不是「所有 RAG 都无法分层」的判断；将来用于相似题检索的辅助索引，也不改变文件、层级与引用的地位。

### 主流的本地 Memory 存储方式（参考，2026-10-22）

| 方式 | 典型代表 | 优点 | 缺点 |
| --- | --- | --- | --- |
| 1. 纯 Markdown 文件 | Claude Code 的 `CLAUDE.md` 和 memory 目录、Codex 的 `AGENTS.md`、Cursor rules；你旧工作区的 PROFILE / WORK_BY_STEPS | 人和 AI 都能直接读；零依赖 | 没有结构，程序难以准确更新；容易膨胀和重复（旧工作区的痛点） |
| 2. Markdown + YAML frontmatter | Obsidian 笔记、Claude Code 带 frontmatter 的 memory 文件、静态站点内容 | 兼顾可读和结构：frontmatter 能被程序解析和校验，正文自由书写 | 跨文件查询（统计、搜索）要靠程序扫描全部文件 |
| 3. JSON / JSONL | 事件溯源日志、对话记录；MCP 官方 memory server 用 JSONL 存知识图谱 | 只追加，适合记录历史；易于重放 | 不适合人去编辑 |
| 4. SQLite（+ FTS5 全文检索） | 大量本地应用和 Agent；Spring AI 的 JDBC ChatMemory | 查询、聚合、全文检索都很快；单个文件；支持事务 | 人和 AI 不能直接读；需从文件重建 |
| 5. 本地向量库 | Chroma、LanceDB、Qdrant 本地模式、sqlite-vec；mem0、Letta 的 archival memory | 语义检索，例如「找相似的题目」 | 结果不精确、难以溯源；要有 embedding 模型（会把文本发给外部服务，除非用本地模型）；对小数据量来说是过度设计 |
| 6. 知识图谱 | Graphiti / Zep、Neo4j、MCP memory server | 适合实体关系复杂、随时间演变的数据 | 运维和建模成本高 |
| 7. Memory 框架 | mem0（自动抽取事实，存进向量库，可选图）、Letta / MemGPT（core memory 块 + archival + recall）、LangMem（按命名空间的 KV + 可选向量） | 开箱即用的「抽取 → 存储 → 检索」 | 自动抽取机制与本项目 C 级字段不落盘、显式作用域等规则冲突；大多是 Python 生态 |

### 本项目的方案：文件是事实来源

| 数据 | 格式 | 理由 |
| --- | --- | --- |
| 个人事实、Project 覆盖、偏好、Playbook、公司记忆、Job 记录、Session 摘要、轮次复盘、经验总结 | **Markdown + YAML frontmatter**（方式 2） | 这些是需要你确认、阅读、偶尔手改的内容；在 Obsidian 和编辑器里直接可读；AI 直接可读 |
| 事件日志、对话原文、Job 线程（`runs/*.json` 与 `followup/transcript.jsonl`）、Subagent 记录（`subruns/*.json`） | **JSON / JSONL**（方式 3） | 只追加或结构化落盘，可追溯、可直接恢复重放 |
| 跨工作台经验检索 | **本地 ONNX 向量索引**（`cache/rag/`） | 仅对轮次、复盘、填写报告建索引；不联网、删掉可重建 |
| 生成视图（台账、题库、`dashboard.md`） | Markdown + CSV | 给你、AI 和 Excel 看的，每次重新生成 |

规则：
- **写入顺序**：先写文件（以文件为唯一事实来源），派生索引或缓存可删掉重建。
- **Obsidian 兼容**（用户要求）：`storage/` 可以直接作为 Obsidian vault 打开浏览。
  - 文件内的链接用相对路径的 Markdown 链接，Obsidian 和编辑器都能识别，并显示在反向链接和关系图里。
  - frontmatter 的常用字段尽量平铺（`company`、`phase`、`project`、`tags`、日期等），这样能在 Obsidian 的 Properties 面板里正常显示；嵌套结构（`materials`、`evidence`、`rounds`）只给程序使用。
  - 用 `tags` 字段标注 `jobapply/session`、`jobapply/round`、`topic/system-design` 等，在 Obsidian 里可以按标签筛选。
  - 生成的文件（台账、题库、`dashboard.md`）也是普通 Markdown 表格，在 Obsidian 里直接可读。
  - `.sqlite`、`.jsonl` 文件 Obsidian 默认不显示，不影响浏览。
  - 不依赖任何 Obsidian 插件。以后可以选用 Dataview 做查询，但这不是必需的。
- **题库相似题检索后置**：题库归并先靠模型建议 + 你确认 `canonical`。

### 借鉴 Hermes 的约束（见 [research-hermes.md](../reference/research-hermes.md) §4、§5）

- **字符预算**：`base/facts.md`、Project `overrides.md`、`playbook/skills/` 下的 skill 这些会注入上下文的文件各设字符上限；超出时提示整理，不让它们越写越长。
- **冻结快照**：Session 开始时把有效资料冻结成快照放进上下文；中途确认的新事实从下一轮生效。
- **事实与流程分开**：事实写进 Memory，流程写进 Playbook skill；写陈述句，不写命令句。
- **修补优先**：复盘出来的站点经验，优先修补已有的站点 skill，不新建，减少规则膨胀。

## 经验检索（用户确认，2026-10-28，C022）

各工作台的经验要能互相用上，包括跨 Session 的工作台。系统在本地对这些文件建向量索引：轮次记录 `jobs/*/rounds/`、`review/questions.md`、`review/companies/`、`fill-report.md`，以及操作经验卡 `review/operations/`（P-006 T04）。嵌入模型是本地 ONNX，放在 `model/RAG/`，第一次用时下载，之后不联网。索引在 `cache/rag/`，删掉也能重建。没有嵌入模型时退回关键词检索。工作台的两段都可以调用 `search_experience` 检索，什么时候查由模型决定。Session 对话、`profile.md` 和密钥文件都不进索引。

### 操作经验卡（P-006 T04，2026-12-16）

投递日志里「连续踩坑、最后换打法成功」的控件片段会被蒸馏成操作经验卡，给以后遇到同类页面 / 控件时参考。

- **筛选**：在 `runs/<job>.json` 的浏览器工具调用序列里，出现卡壳信号（失败 / 被拒、`stale_context`、画面无变化、打转提醒）后 12 步内累计 ≥2 次卡壳、随后一次写操作成功即为一段；中途 `ask_user` 的不算。页面标题与站点按工具名顺序对到 `run-log.jsonl`。
- **蒸馏**：后台增量，启动后与每次填写报告写完后各对一遍；只处理运行记录变了、且不在运行中的工作台，一个工作台一次调用辅助模型（没有时主模型），最多 5 段，同站点已有卡片标题一并给模型去重。
- **卡片**：`review/operations/<site>.md`（`site` 去掉子域名，同一招聘系统共用），每张卡一节：标题、站点 / 页面、控件、目标、踩坑、有效打法。示意（虚构）：「级联下拉 · 选项列表不弹出 —— 先点开输入框等待列表出现，再在列表里滚动点选，不要直接用选项工具」。用户可直接修改或删除。
- **脱敏**：只取工具名、元素描述、动作名和结果第一行，不取填写的值、坐标、截图；交给模型前与写卡前都过 `{KEY}` 还原、C 级去值、个人资料值换 `{字段名}`、去邮箱 / 电话 / Base64。
- **使用**：作为独立类型 `operation` 进同一个本地向量索引；申请工作台在进页 / 切换页面时按站点预注入、在卡壳时救援检索（见 `harness/CONTEXT.md`），模型也可用 `search_experience` 的 `type: operation` 自己查。卡片是参考，不是规则。

## 不做

- 题目规模扩大前暂不做专门的题库相似题聚类向量库（当前仅保留 `cache/rag/` 本地 ONNX 经验检索）。
- 不照搬 Hermes 的后台自动写 memory / skill。
- 原件只在 `base/originals/` 保存；Project 目录不放原件，`uploads/` 只放上传时临时的等字节副本。
- 对话（Session / 工作台）里发来的文件不进资料库：只在那次对话、那个 Job 里用（2026-11-07，C004-A-fix）。
- 原件可以删除：文件挪进 `.trash/<时间>-asset-<键>/`（同 C013），`base/assets.md` 删掉这一行；Job 里记下的文件名保留，开始申请时选定的简历不在了就先重排（2026-11-07，C004-A-fix）。
- 模型不直接写 `storage/` 下的任何文件，一律通过后端 Tool 提交。

## 待用户决定

已确认（2026-10-22）：
1. Project 创建时用 `inherits`（加 `base_pin`），再由用户上传文件或输入文字核实，见「新建 Project」。
2. Session 类型改为自动打标签（见「修订：Session 与岗位解耦」）。
3. `storage/` **不做任何版本控制**（用户确认，2026-10-23，取代 2026-10-22 的「git 可选」）：没有 `storage/.git`、没有自动提交、没有 `storage/.gitignore`；`base_pin` 只能是 `live`，不能回滚。整个 `storage/` 被主仓库的 `.gitignore` 忽略。
4. B 级个人信息：Agent 能填的统一填完，再由用户在关卡 B 审核。
5. 原件保存在 base（`base/originals/`），其它内容跟随各 Project 的 memory。
6. 资料导入与画像（2026-10-22）：保留四层（来源 / 证据 / 事实 / 画像）；各类求职内容由用户确认即可使用，出处、条件和论断引用可选，抽取与画像可以提出量化及表达候选；中英双语共用一份结构化事实；支持页面上传、本地目录和 GitHub 公开仓库；在 C004-B 之前施工，拆成两段：[C004-A-1](../dev-plans/archive/C004-A-1-profile-import.md)（格式、按语言取值、来源扫描，不调用模型；具体格式写在这里）和 [C004-A-2](../dev-plans/archive/C004-A-2-profile-review.md)（整理、确认、画像）。用户确认（2026-10-22）：拆分，其余细节按建议。

待用户决定：无。
