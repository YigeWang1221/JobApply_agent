# jobapply.persistence

## 模块职责

负责 `storage/` 目录下所有本地文件的路径解析、原子读写与台账生成（Markdown + YAML frontmatter、JSONL 事件流、JSON 运行状态、CSV 导出与 600 权限密钥文件），并维护进程级写锁与写入通知；`storage/` 不做任何 git 版本控制。

## 文件 / 子包地图

| 文件 | 职责 |
| --- | --- |
| `StorageLayout.java` | `storage/` 所有路径的唯一来源，按 `Ids` 等规则校验 ID 后解析子路径。上传文件暂存在 `uploads/`，Playwright MCP 日志输出到 `cache/playwright-mcp/`，Computer Use 截图仅在内存中处理 |
| `StorageInitializer.java` | 幂等创建 `base/originals`、`projects`、`exports`、初始 `facts.md`/`conflicts.md` 及全局台账 |
| `PlaybookSeeder.java` | 将 classpath `playbook/skills/` 的 `BUNDLED` 预置 skill 复制到 `playbook/skills/`（按 frontmatter `version` 增量更新）；`isBundled(path)` 判断是否预置 |
| `AtomicFiles.java`、`StorageLock.java`、`StorageWrites.java` | 同目录临时文件原子替换、`StorageLock.WRITES` 进程级可重入写锁、进程级写入监听通知 `StorageWrites.listen` |
| `FrontmatterFile.java`、`MarkdownTable.java`、`BilingualSections.java`、`CsvWriter.java`、`IdSequence.java` | YAML frontmatter + 正文往返、Markdown 表格读写、中英双语小节解析、UTF-8 BOM CSV 导出、连续序号生成 |
| `ProjectRepository.java`、`JobRepository.java`、`SessionRepository.java` | `project.md`、`job.md`、`session.md` 与 `transcript.jsonl` 读写（`session.md` frontmatter 另存上下文占用 `context_tokens` / `context_window` / `context_parts`，P-004） |
| `JobLedger.java` | Job 写操作唯一入口（校验→状态机→`job.md`→`events.jsonl`→登记派生文件）；自身是核心状态变更（入池、跳转、准备推进、调研备注、记为已投递、反馈、投递失败 / 不投了、撤销），其余方法簇转发给同包的类 |
| `LedgerCore.java`、`CheckCycles.java`、`PortalLedger.java`、`ResumeLedger.java`、`RoundLedger.java` | P-003 D 拆分：共用的仓库 / 校验 / 事件 / 写锁与出锁通知；查看周期（间隔与重排）；官网核查与状态建议核准 / 驳回；简历选择；轮次与复盘 |
| `DerivedFiles.java` | P-003 D：`session.md` 的 tags / jobs、`tracker/*`、`jobs-index.md`、`exports/applications.csv`、复盘汇总在后台线程上去抖（300 ms）异步生成，读和渲染在 `StorageLock.WRITES` 外，只在写文件时进锁；`flush()`（`JobLedger.awaitDerivedFiles()`）等它写完 |
| `EventLog.java`、`TrackerWriter.java`、`LedgerFile.java` | 事件 jsonl、`tracker/*.md|csv` 与 `jobs-index.md` 渲染（P-003 D 删了评分 / 资格 / 下一步 / 阻塞四列）、`base/ledger.md` 论断台账 |
| `StorageMigration.java` | P-003 D：启动时一次性存储迁移（`ApplicationConfiguration.storageLayout` 里跑，选好数据位置以后）：`runs/*.json` 的 `plan` → `state.steps`、note 前缀 → `kind`、无状态工具结果补 `status`、无 `lastPage` 的已投递提示补 `showsSubmitted`；Session / 后续段 transcript 与 `subruns/*.json` 同样补 `kind` / `status`；只有 Markdown 的填写报告生成 `fill-report.json`。幂等，改前备份到 `storage/.migrations/p003-<时间>/` |
| `JobAnswers.java`、`JobMaterials.java`、`FillReportWriter.java`、`RunLog.java` | `job.md`「本次答案」追加与 `materials` 选件、填写报告草稿/定稿（结构化 `fill-report.json` 供恢复与判断草稿，`fill-report.md` 只做渲染）、`run-log.jsonl` 过程日志 |
| `JobThreadStore.java`、`SubRunStore.java`、`ImportRunStore.java` | Job 线程两段存储（两个 workspace，不合并：投递段 `runs/<job-id>.json`、后续段 `jobs/<id>/followup/`；旧格式已由迁移改好，不再兜底）、`subruns/<subId>.json`、`base/import-runs/<id>.json` |
| `SessionCompactions.java` | P-002 上下文压缩断点 `sessions/<id>/compactions.jsonl`：只追加的 `Record(at, from, upTo, summary, reason, tokens, window)`，`append` / `read` / `latest`；`transcript.jsonl` 原文不动 |
| `SessionPages.java`、`AttachmentStore.java`、`UploadArea.java`、`Trash.java` | 会话网页快照缓存、`attachments/` 附件存储、`uploads/<job-id>/` 原件 SHA-256 校验暂存、`.trash/` 软删除与 `RESTORE.md`（含 `moveSkill`，P-002） |
| `FactsFile.java`、`ConflictsFile.java`、`EvidenceCardFile.java`、`ProjectCardFile.java`、`ProfileSummaryFile.java`、`GlossaryFile.java` | `base/` 事实条目（强制 C 级占位符）、冲突记录、证据卡、项目卡、画像摘要与中英术语表 |
| `AssetRegistry.java`、`SourceRegistry.java`、`SiteRegistry.java`、`SiteNotes.java`、`MemoryNotes.java`、`RoundReviews.java`、`ReviewWriter.java` | 原件/来源/站点登录登记、站点与公司/经验笔记（4000 字上限）、轮次复盘及跨 Project 题库与公司汇总 |
| `EnvFile.java`、`PersonalEnv.java`、`ChatGptTokenStore.java` | 600 权限 `.env`、`personal.env`（C 级真值）与 `chatgpt-auth.json`/`chatgpt-client.json` |
| `UsageLog.java`、`UsageStats.java` | 模型用量账本 `usage/YYYY-MM.jsonl`（每次调模型一行，只记 Token / 缓存命中 / 模型 / 接口格式 / Mode / Session·Job，不计价）与 `all`/`30d`/`7d` 聚合（总览 KPI、按日、按模型；P-004 起按日 `Day` 末尾追加 `input` / `cacheRead` / `cacheHitRate` 供热力图悬浮提示，旧字段不变） |
| `ModelSettingsFile.java`、`WorkerSettingsFile.java`、`CheckSettingsFile.java`、`ToolCallsFile.java`、`CompactionSettingsFile.java` | `settings/*.yaml` 模型、并发数、查状态间隔、工具调用上限与自动压缩阈值（P-004 T04 `compaction.yaml`，全局，0.3–0.95，缺省 0.8）配置 |
| `ComputerUseSettingsFile.java` | `settings/computer-use.yaml` 保存投递时是否使用 Computer Use（`enabled`），默认关闭，启动读取；同一文件放 Computer Use 像素判断调参键（`tuning()` 按修改时间缓存，缺省 / 非法用默认值，P-006 第一部分修补）。切换开关时只改 `enabled` 这一行，保留调参键与注释，原子写入 |
| `WebSearchSettingsFile.java` | 设置「Web Search」（P-004 T05）：提供方存 `settings/web-search.yaml`（缺省 `auto`），各家 key 经 `EnvFile` 存 `settings/.env`（`DEEPSEEK_SEARCH_API_KEY`、`EXA_API_KEY`、`PARALLEL_API_KEY`、`FIRECRAWL_API_KEY`、`TAVILY_API_KEY`、`ZHIPU_SEARCH_API_KEY`、`BRAVE_API_KEY`），读 key 先 `.env` 再进程环境变量 |
| `DuplicateLeadException.java`、`StorageFormatException.java`、`package-info.java` | 重复岗位异常、存储格式异常与包说明 |

## 核心对外接口 / 入口

- `StorageLayout`：`baseDir()`、`projectFile(String)`、`jobFile(String, String)`、`sessionFile(String, String)`、`modesDir()`、`playbookSkills()`、`uploadsDir(String)`、`trashDir()` 等全量路径访问器。
- `JobLedger`：`addLead(...)`、`transition(...)`、`advancePrep(...)`、`annotate(LeadNotes)`、`chooseResume(ResumeChoice)` 等，统一串行处理 Job 状态变更与事件追加，出锁后通过 `Listener` 通知上层；台账与 `session.md` 标签由 `DerivedFiles` 异步生成（`awaitDerivedFiles()` 等它写完）。
- `StorageMigration.run()`：启动时一次性迁移旧格式（幂等、先备份），返回改过的文件。
- `PlaybookSeeder.seed()`：启动或初始化 Agent 时同步内置 `playbook/skills/`。
- `StorageInitializer.initialize()`：幂等建立 `storage/` 骨架目录与基础文件。
- `UsageLog.append(Entry)` / `read(YearMonth from)`、`UsageStats.report(log, Range, clock)`：用量落盘与聚合（P-002），`GET /api/usage` 直接返回 `UsageStats.Report`。
- `EnvFile` / `PersonalEnv` / `ChatGptTokenStore`：隔离保存与解析 API Key、C 级敏感信息真值和 ChatGPT OAuth 令牌。

## 关键不变量与注意事项

- **路径与 ID 安全**：`StorageLayout` 对所有拼入路径的 ID 先经 `Ids.require*` 校验，`playbookSite`、`companyFile`、`roundReview` 对主机名、公司名与轮次类型做正则/白名单校验，防止目录穿越；`modesDir()` 为 `storage/modes/`，供 `jobapply.agents.Modes` 优先覆盖内置 `classpath:modes/*.md`。
- **预置 Skill 覆盖策略**：`PlaybookSeeder.seed()` 仅在目标缺失或内置 frontmatter `version` 严格大于本地文件时写入；本地同版本、更高版本、无 `version` 或解析失败时保留用户改动。
- **进程级写锁与原子性**：跨实例并发写 `job.md`、`events.jsonl`、`session.md`、`transcript.jsonl` 与 `.trash/` 必须共用 `StorageLock.WRITES`；落盘统一经 `AtomicFiles.write` 临时文件原子替换。
- **用量口径**：`UsageLog.Entry.input` 一律是含缓存命中的全部输入（Anthropic 的换算在 `UsagePlugin` 做），`cacheHitRate = cacheRead / input`；日期与高峰小时按注入 `Clock` 的时区算；按月文件按类加锁追加。聚合结果不含任何价格字段（`UsageStatsTest` 断言）。
- **敏感信息隔离**：`FactsFile` 严禁 C 级明文；`EnvFile`、`PersonalEnv`、`ChatGptTokenStore.writeTokens` 强制 `rw-------`（600）权限，且值不进入异常信息与日志；`UploadArea.stage` 拷贝后复核 SHA-256。

## 验证命令

在 `backend/` 目录执行：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
