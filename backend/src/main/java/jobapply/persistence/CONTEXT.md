# jobapply.persistence

## 模块职责

负责 `storage/` 目录下所有本地文件的路径解析、原子读写与台账生成（Markdown + YAML frontmatter、JSONL 事件流、JSON 运行状态、CSV 导出与 600 权限密钥文件），并维护进程级写锁与写入通知；`storage/` 不做任何 git 版本控制。

## 文件 / 子包地图

| 文件 | 职责 |
| --- | --- |
| `StorageLayout.java` | `storage/` 所有路径的唯一来源，按 `Ids` 等规则校验 ID 后解析子路径 |
| `StorageInitializer.java` | 幂等创建 `base/originals`、`projects`、`exports`、初始 `facts.md`/`conflicts.md` 及全局台账 |
| `PlaybookSeeder.java` | 将 classpath `playbook/skills/` 的 `BUNDLED` 预置 skill 复制到 `playbook/skills/`（按 frontmatter `version` 增量更新）；`isBundled(path)` 判断是否预置 |
| `AtomicFiles.java`、`StorageLock.java`、`StorageWrites.java` | 同目录临时文件原子替换、`StorageLock.WRITES` 进程级可重入写锁、进程级写入监听通知 `StorageWrites.listen` |
| `FrontmatterFile.java`、`MarkdownTable.java`、`BilingualSections.java`、`CsvWriter.java`、`IdSequence.java` | YAML frontmatter + 正文往返、Markdown 表格读写、中英双语小节解析、UTF-8 BOM CSV 导出、连续序号生成 |
| `ProjectRepository.java`、`JobRepository.java`、`SessionRepository.java` | `project.md`、`job.md`、`session.md` 与 `transcript.jsonl` 读写 |
| `JobLedger.java`、`EventLog.java`、`TrackerWriter.java`、`LedgerFile.java` | Job 写操作唯一入口（校验→状态机→`job.md`→`events.jsonl`→`session.md`→台账）、`tracker/*.md|csv` 与 `jobs-index.md` 生成、`base/ledger.md` 论断台账 |
| `JobAnswers.java`、`JobMaterials.java`、`FillReportWriter.java`、`RunLog.java` | `job.md`「本次答案」追加与 `materials` 选件、`fill-report.md` 草稿/定稿、`run-log.jsonl` 过程日志 |
| `JobThreadStore.java`、`SubRunStore.java`、`ImportRunStore.java` | Job 线程两段存储（`runs/<job-id>.json` 与 `followup/`）、`subruns/<subId>.json`、`base/import-runs/<id>.json` |
| `SessionCompactions.java` | P-002 上下文压缩断点 `sessions/<id>/compactions.jsonl`：只追加的 `Record(at, from, upTo, summary, reason, tokens, window)`，`append` / `read` / `latest`；`transcript.jsonl` 原文不动 |
| `SessionPages.java`、`AttachmentStore.java`、`UploadArea.java`、`Trash.java` | 会话网页快照缓存、`attachments/` 附件存储、`uploads/<job-id>/` 原件 SHA-256 校验暂存、`.trash/` 软删除与 `RESTORE.md`（含 `moveSkill`，P-002） |
| `FactsFile.java`、`ConflictsFile.java`、`EvidenceCardFile.java`、`ProjectCardFile.java`、`ProfileSummaryFile.java`、`GlossaryFile.java` | `base/` 事实条目（强制 C 级占位符）、冲突记录、证据卡、项目卡、画像摘要与中英术语表 |
| `AssetRegistry.java`、`SourceRegistry.java`、`SiteRegistry.java`、`SiteNotes.java`、`MemoryNotes.java`、`RoundReviews.java`、`ReviewWriter.java` | 原件/来源/站点登录登记、站点与公司/经验笔记（4000 字上限）、轮次复盘及跨 Project 题库与公司汇总 |
| `EnvFile.java`、`PersonalEnv.java`、`ChatGptTokenStore.java` | 600 权限 `.env`、`personal.env`（C 级真值）与 `chatgpt-auth.json`/`chatgpt-client.json` |
| `UsageLog.java`、`UsageStats.java` | 模型用量账本 `usage/YYYY-MM.jsonl`（每次调模型一行，只记 Token / 缓存命中 / 模型 / 接口格式 / Mode / Session·Job，不计价）与 `all`/`30d`/`7d` 聚合（总览 KPI、按日、按模型） |
| `ModelSettingsFile.java`、`WorkerSettingsFile.java`、`CheckSettingsFile.java`、`ToolCallsFile.java` | `settings/*.yaml` 模型、并发数、查状态间隔与工具调用上限配置 |
| `DuplicateLeadException.java`、`StorageFormatException.java`、`package-info.java` | 重复岗位异常、存储格式异常与包说明 |

## 核心对外接口 / 入口

- `StorageLayout`：`baseDir()`、`projectFile(String)`、`jobFile(String, String)`、`sessionFile(String, String)`、`modesDir()`、`playbookSkills()`、`uploadsDir(String)`、`trashDir()` 等全量路径访问器。
- `JobLedger`：`addLead(...)`、`transition(...)`、`advancePrep(...)`、`annotate(...)`，统一串行处理 Job 状态变更、事件追加与台账重算，并通过 `Listener` 通知上层。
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
