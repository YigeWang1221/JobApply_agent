# `jobapply.memory` 模块上下文

## 模块职责
负责个人长期记忆与跨工作台经验检索（RAG）：按 `Session → Project → 父 Project → base` 继承链解析有效资料，驱动来源扫描与结构化导入写入，并维护本地向量索引与关键词降级检索。

## 文件地图

| 文件 | 职责与核心类型 |
| --- | --- |
| `package-info.java` | 包职责声明：按 `base` / `Project` 继承解析有效资料 |
| `ProfileResolver.java` | 按继承链解析有效资料（`resolve`），含项目卡字段展开与语言切换 |
| `ResolvedFact.java` | 解析后的有效事实值、显示文本、来源层级（`SESSION`/`PROJECT`/`BASE`）与未审阅标记 |
| `ProfileResolutionException.java` | 循环继承、父 Project 缺失或非法 `base_pin` 异常 |
| `MemoryWriter.java` | Agent `remember` 工具执行端：按 `fact`/`site`/`company`/`lesson`/`skill` 增改删记忆 |
| `FactWriter.java` | 候选决定确认写入（`apply`）及「事实与画像」页编辑（`editFact`、`editProject`） |
| `TranslationDrafter.java` | 基于 `ChatModel` 与 `GlossaryFile` 起草缺失语言的译文（标为未审阅） |
| `ProfileSummaryBuilder.java` | 基于事实、项目卡与台账生成/确认个人画像摘要（`generate`、`confirm`） |
| `ImportEstimator.java` | 扫描来源并估算导入规模与调用次数（`estimate`） |
| `ImportRunner.java` | 异步执行资料整理流水线并处理人工逐条裁决（`start`、`decide`、`view`、`list`） |
| `SourceInventory.java` | 来源文件清点与项目/经历结构化清点摘要 |
| `AssetAnalyzer.java` | 基于 Apache Tika 与 `ChatModel` 的附件类型识别、文本抽取与分析（`analyze`、`text`） |
| `CandidateExtractor.java` | 从来源内容抽取候选事实与项目卡草稿 |
| `CandidateMerger.java` | 多来源候选事实与现有事实/项目卡的去重合并（`merge`） |
| `StructuredCall.java` | 带 JSON Schema 约束的 `ChatModel` 调用封装（解析失败重试一次，不泄露正文） |
| `LeadGroups.java` | 候选池公司与城市分组归纳（`resolve`） |
| `ExperienceIndex.java` | 跨工作台经验向量检索与关键词降级引擎（`search`、`searchTool`） |
| `ExperienceSources.java` | 切分轮次复盘、`fill-report.md` 字段表、题库与公司汇总为检索片段 |
| `ExperienceModel.java` | `multilingual-e5-small` 本地模型的下载、就绪状态与生命周期管理 |
| `E5Embedding.java` | 基于 ONNX Runtime 与 HuggingFace Tokenizer 的本地 384 维嵌入推理 |

## 核心对外接口 / 入口
- `ProfileResolver.resolve(String projectId, List<Fact> sessionAnswers, Language language)`：求当前会话与目标语言下的有效资料映射（按 key 排序）。
- `MemoryWriter.remember(String projectId, Item item, String defaultHost, String defaultCompany)`：供 Agent 直接写入事实覆盖、站点/公司笔记、教训或更新 skill 片段。
- `FactWriter.apply(...)` / `editFact(...)` / `editProject(...)`：用户确认导入候选或「事实与画像」页编辑的事务化落盘入口。
- `ImportRunner.start(String)` / `decide(...)`：启动导入抽取任务并执行用户 `accept`/`edit`/`reject`/`conflict` 决策。
- `ExperienceIndex.search(Query)` / `searchTool(Map<String, Object>)`：供 `search_experience` 工具调用的跨工作台语义/关键词检索入口。

## 关键不变量与注意事项
- **继承优先级与 `unset` 屏蔽**：`ProfileResolver` 严格按 `本 Session 答案 → 本 Project overrides → 父 Project overrides（inherits 深度优先）→ base（facts.md + projectCards）` 先命中先用；`unset` 条目屏蔽更低层同名键；存在继承环或非 `live` 的 `base_pin` 时抛出 `ProfileResolutionException`。
- **C 级数据防护**：`MemoryWriter` 与 `FactWriter` 禁止写入 C 级明文（`FieldClassGuard` 拦截）；`MemoryWriter` 写入 `fact` 时 C 级仅允许登记 `{KEY}` 占位符，写入 `site`/`company`/`lesson` 前也会校验不含 C 级明文。
- **本地 RAG 与降级**：`ExperienceSources` 仅索引轮次复盘、`fill-report.md` 字段表、`review/questions.md` 与 `review/companies/*.md`，**不索引** Session 对话、profile 与密钥文件。`E5Embedding` 索引加 `passage: `、查询加 `query: ` 前缀；模型未就绪、下载中或索引锁占用时，`ExperienceIndex` 自动降级为关键词检索并附带说明，后台由 `StorageWrites.listen` 防抖 2 秒增量同步。

## 验证命令
```bash
cd backend && JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
