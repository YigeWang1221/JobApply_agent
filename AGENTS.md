# Agent 工作约定

<!-- devtree:managed:start -->
## 1. Git & Branch Safety
- **Protected branches**: Never write, modify, or commit directly on `main` / `master`.
- **Sync first**: Check upstream status (`git fetch origin && git status -sb`) before coding; if remote `main` is ahead, notify the user before proceeding.
- **Branching**: Work on a scoped feature branch (e.g., `feat/<topic>` or `P-<id>-<Topic>`). Do not commit, push, or switch branches unless authorized.

## 2. Document Architecture & Routing
| Change Type | Target Location | Rule |
| --- | --- | --- |
| Task state, scope, defer/reopen | `dev-tree.md` | Mutate via `devtree_*` tools (or a narrow patch); preserve IDs |
| System architecture & interface contracts | `docs/system-design/` | Update before or alongside cross-module code changes |
| Phase implementation & handoff notes | `docs/dev-plans/P-<id>-<Summary>.md` | Plan-first before substantive edits |
| Package-level module map & APIs | `<module>/CONTEXT.md` | Keep in sync when adding, splitting, or renaming files |

- **Documentation language**: Write repository docs, plan files, and code comments in Chinese (中文) unless the user specifies otherwise.
- **Creating plans**: Init does not create any plan or design doc. Create a plan (`devtree_upsert_plan`, next free `P-<id>`) and its plan/design docs only after the user approves the scope.

## 3. Plan-First & State Sync Loop
1. **Read before coding**: Call `devtree_get_state` (or read `dev-tree.md`), inspect the active Plan's linked `Design`, `Handoff`, and target module `CONTEXT.md`.
2. **Respect approval boundaries**: Record and execute only approved tasks. Mark explicitly deferred items via `devtree_set_status` (`deferred`); never execute deferred items automatically.
3. **Sync in the same work unit**: When an approved design/contract changes, update the linked design doc and `dev-tree.md` task context in place without adding duplicate variants.
4. **Verify before Done**: Never mark a task `done` merely because code was written. Run the task's `Verify` check (or obtain explicit user acceptance); if blocked, leave `open` and report the blocker.
<!-- devtree:managed:end -->

本文件是本仓库里编码代理的常驻指令。每次动手前先读它，再读 `dev-limit.md`、`dev-tree.md`；需要历史背景时可查阅 `docs/dev-plans/changelog.md` 与 `docs/system-design/decision_log.md`。文档与代码冲突时，以用户当次指令为准，并在同一步把文档改到与指令一致。

## 项目是什么

产品是 **JobApply**（求职投递 Agent），放在本仓库。一句话目标和当前任务状态写在 `dev-tree.md`。**计划与设计的具体内容写在 `docs/` 里的文件**，`dev-tree.md` 只做任务状态与文档索引。

可只读参考同级目录 `../Eco_Agent/`（同一套技术栈与流程），不修改它的文件。

Agent 运行时设计的常用参考（用户放在同级目录，2026-10-23；只读，不改，`git pull` 更新由用户决定）：`../OpenMAIC/`（THU-MAIC）、`../deepagents/`、`../deep-agents-ui/`、`../langgraphjs/`（LangChain），以及本机 `~/.hermes/hermes-agent`。改运行时结构前先看它们怎么做，结论写进 `docs/reference/research-agent-design.md`，写明看的是哪个提交。秘密文件与只读约束见 `dev-limit.md`。

## 谁做决定

- 用户决定本步做什么、做到哪停、什么算完成。
- 代理只执行当前一步，也就是当前审批通过的 `P-###` 计划与任务。没有写进它的事项，不做。
- 发现计划缺口时，先写进 `docs/dev-plans/` 并向用户确认，不自行补全产品，确认后再通过 `devtree_*` 工具登记进 `dev-tree.md`。

## 文档怎么分工

| 文件 | 写什么 |
| --- | --- |
| `dev-tree.md` | 任务树与索引（仅通过 `devtree_*` 工具修改）：Plan、任务状态（open/done/deferred）、Context/Code/Verify 门禁。 |
| `docs/system-design/*.md` | L2 系统设计：做什么、为什么、总体怎么设计（需求、架构、接口契约、模块关系）。相对稳定，改动要用户确认。 |
| `docs/system-design/decision_log.md` | 长期决策实录（原 `dev-recoding.md`）：原意、取舍、未决问题。 |
| `docs/dev-plans/P-###-*.md` | L3 阶段计划：一次可执行的开发任务（Goal、Scope、Acceptance）。 |
| `docs/dev-plans/P-###-handoff.md` | L3 交接记录：运行环境、已知坑点、基线验证与下一步。 |
| `docs/dev-plans/archive/` | 已结项版本的历史计划归档（索引见 `docs/dev-plans/archive/INDEX.md`）。 |
| `docs/dev-plans/changelog.md` | 历史变更日志（原 `dev-log.md`）：已发生的事实、验证命令与偏差记录。 |
| `<module>/CONTEXT.md` | L4 模块代码地图：文件表、对外 API、不变量与测试命令。 |
| `docs/reference/*.md` | 参考材料，不是施工步骤。 |
| `dev-limit.md` | 现在不能越过的线。变了才改。 |

## Plan 生命周期与防膨胀约定

- **单主题粒度（不打包巨型阶段）**：每个独立新功能或独立重构单独建一个 `P-###` Plan（粒度对齐原 `C028`–`C031`，从 `P-002` 起顺延），不把多个无关需求塞进同一个大 Plan。
- **小修不单开 Plan**：仅针对**当前活跃 Plan** 的后续修补（`-fix`）才在该 Plan 下通过 `devtree_upsert_task` 追加 `Task` 或记入对应 `P-###-handoff.md`，不再每修一个问题就新建一份 `P-###` 文件。
- **归档基线严格冻结**：`dev-tree.md` 中的 `P-001 [Archived] v1.0.0 基线（C000–C031）` 为只读历史基线，**严禁向其追加任何新任务或修补**；后续每完成并验收一个版本/阶段，再将已结项的 `P-###` 文档通过 `git mv` 归档进 `docs/dev-plans/archive/` 并登记到 `INDEX.md`，保持 `dev-tree.md` 聚焦在当前活跃的少数 Plan（通常 3–10 个）。

## 每一步怎么做

1. 用一两句话复述本步目标，以及明确不做的部分。
2. 只改完成本步所需的文件。
3. 用本步约定的方式验证行为。没跑过的检查写成「未运行」。
4. 更新记录：本次实现的细节与交接进对应的 `docs/dev-plans/P-###-*.md` / `P-###-handoff.md`，设计变化回写 `docs/system-design/*.md`（需用户确认）；通过 `devtree_*` 工具更新 `dev-tree.md`；重要取舍可补充进 `docs/system-design/decision_log.md`；新边界才改 `dev-limit.md`。
5. 向用户报告：完成了什么、验证了什么、下一步仍等待哪一条指令。

## 本机构建

- 项目用 Java 25（LTS），本机 JDK 是 Homebrew `openjdk@25`，`JAVA_HOME` 与 `PATH` 在 `~/.zshrc` 全局设置，项目内不再单独配置。Homebrew 的 Maven 依赖 `openjdk`（最新版），没设 `JAVA_HOME` 时会跑在那个版本上；代理的非交互 shell 不加载 `~/.zshrc`，所以跑 Maven 前要显式设置 `JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home`。
- 在 `backend/` 执行 `mvn -B clean verify` 验证编译与底线测试通过（`mvn -B clean test` 只跑测试不打包）。
- **测试目录极简原则（2026-12-16 清理后）**：`backend/src/test/` **只保留守底线测试**（防误点最终提交、C 级/密钥零明文外泄、多标签防串页与驱动隔离、Skill 脚本/导入隔离、删除不误删、启动零副作用）。**禁止**新增假浏览器/假服务端仿真器、假网页夹具、`*ManualCheck`/`*Smoke` 脚本、CRUD / `@SpringBootTest` 样板单测；任务 `Verify` 门禁写可观察行为与构建/实机验证，不默认写「单测覆盖……」。

## 编码原则

- 先有可观察行为，再写实现。行为用输入、状态变化、输出来描述。
- 垂直薄切。一个路径走通后，再加下一条路径。
- 目录与分层以 `docs/system-design/architecture.md` 里已确认的架构为准。不新增 `utils/`、`helpers/`、`adapt/` 这类模糊目录。放不进既有层时先问用户。
- 名字表达职责。公共接口小，调用方不依赖内部细节。
- 配置与密钥留在环境变量或本地忽略文件里，不写入文档、日志和提交。
- 失败要可见：错误返回给调用方，不吞掉，不伪装成成功。
- 先让流程能跑起来。不主动写测试；只有用户要求，或者一个行为改坏了会造成实际损失时才写。
- 语言、运行时和依赖版本以 `docs/system-design/` 里已确认的表为准，不把版本表复制进 `dev-tree.md`。

## Agent 开发原则（用户确认，2026-10-23）

JobApply 是一个特化的 Agent，不是脚本，也不是 SaaS 系统。目标是**加速用户的投递**：由 LLM 主持，靠提示词、工具和 skill 在循环里一次一次调用，遇到什么页面就随机应变。用户自己写脚本或用通用 Agent 就能做到的东西，不是这个项目的价值。

- **第一优先：一个能跑通、能随机应变的流程**。先让模型真的把一份申请从打开页面走到提交前；流程上的事（登录了没有、下一步做什么、卡住了怎么办、要不要问用户）交给模型判断，不在代码里写成固定的步骤、状态和分支。
- **不过度设计安全和限制**。只守 `dev-limit.md` 里定下的底线，不额外加守卫、确认、输入净化层、预算或断点，也不主动写安全/负向测试；已有硬提交守卫和 C 级 `{KEY}` 占位符不削弱，其余一律以跑通和简洁维护为先（除非当次计划明确点名）。
- **浏览器就是用户正在用的 Chrome（用户确认，2026-10-24）**。Agent 在用户当前运行的 Chrome、用户自己的 profile 和 Google 账号下工作：搜索、并行申请、登录状态、同步都靠它。不另起空白 / 测试 Chrome，不换 profile，不为隔离或安全改掉这一点；出了问题在这个前提下修。
- **不为安全把系统改坏（用户确认，2026-10-24）**。安全只守 `dev-limit.md` 里用户定的线；其它安全考虑不能影响系统正常运行，也不能成为改架构的理由。遇到问题先修让流程跑通的根因，不拿「更安全的架构」替代。
- **主动推进，不乱写测试**。发现问题就找根因、直接改设计和代码；不要用「再写一个测试」代替修改。不写测试页、测试脚本来代替用户能用的界面。
- **改动要小、能看懂**。一次只改一件事，用户能 review 得过来；不一次改上百个文件。
- **参考别人怎么做**：Hermes、Deep Agents、OpenMAIC 等项目怎么用简单的循环让 LLM 驱动任务，见 `docs/reference/research-agent-design.md` 和 `docs/system-design/agent_runtime.md`。
- **计划简短，留给模型和后续施工去决定细节**。架构方向先和用户对齐；不在计划里把每个类、每个测试、每条规则写死。

## 禁止

- 跳到计划中更后面的里程碑。
- 为了「完整」追加用户没要的模块、接口、页面或依赖。
- 把推测写成已确认的事实。
- 在 `dev-tree.md` 里展开本该写在 `docs/` 里的细节。
- 在文档里粘贴完整隐私数据（简历、联系方式、账号等个人信息）。
- 不整仓复制参考仓库来代替本仓库的实现。
- 违反 `dev-limit.md` 的任何底线（不替用户点最终提交；秘密文件与 C 级明文禁读禁改禁外泄；未经当次指令不代发邮件、注册或登录第三方账号）。
