# P-006 交接记录 · Computer Use 视觉感知与轨迹 RAG + 视频/多模态理解插件

[开发计划](P-006-ComputerUseVisualRagAndVideo.md) · [任务树](../../dev-tree.md) · [Skydive 调研](../reference/research-skydive.md) · [P-005 基线](P-005-handoff.md)

## 起始基线（2026-12-16）

- **分支**：用户分支 `P006`（基于 `main` 的 `7cefcf2`，含 `docs/reference/research-skydive.md`）；不另开 `feat/*` 分支。
- **测试结构基线（2026-12-16 清理完成）**：`backend/src/test/` 已精简至 17 个守底线测试 + 3 个纯内存助手（156 项用例，`mvn -B clean verify` ~16s 全过），移除了 88 个冗余测试/假仿真器/手动脚本与 30 个假夹具。
- **性能参照**：P-005 T05 纯视觉优化后（Moka 差异核对 + 修补 + 保存回读，`deepseek-v4.1-flash` 512k）：21 轮 / 25 次工具调用 / 0.77M tokens / ~5 分钟。
- **结构划分**：
  - 第一部分（T01–T04）：Computer Use 本地视觉感知、稳定回执与操作轨迹 RAG；
  - 第二部分（T05–T07）：面向非视频 / 纯文本模型的视频与多模态理解插件。

## 进展与验证记录

### 2026-12-16 · 第一部分（T01–T04）代码完成，待实机验收

- **提交**：`b0c5b6c`（T04）、`ed99e75`（T01–T03），均在 `P006`，未推送。
- **T01–T03**（`tools/ChromeVision`、新增 `tools/FrameDiff`、`resources/browser/visual.js`、`BrowserSession`/`ChromePage`/`ChromeComputer`/`ChromeOwner`/`ChromeSession`、`ToolOutcome`、`BrowserFillTools`、`Workbench`、`persistence/RunLog`、`LoopDetector`/`LoopReminderPlugin`）：
  - 每次写调用产出与截图分离的回执：`succeeded`；`skipped` + `stale_context` / `dialog_open` / `file_chooser_open`；`interrupted` + `stopped`；`failed` + `rejected` / `error`。
  - 220ms 固定等待改为 30ms 一帧的内存稳态采帧，上限 1.2s，取不到采样时退回 220ms。
  - 点击、双击、拖拽前比对目标邻域 24px，变化超过 40% 视为重排；另查用户在页面上的真人输入。命中任一条即跳过剩余步骤，返回 `stale_context` 和新图。
  - 坐标动作后画面无变化时追加「系统：操作后画面无明显变化，可能点偏或控件未响应。」
  - 每帧在内存计算 256 位 dHash；画面回到 t-2 / t-3 连续两次时提醒「提醒：画面在来回打转（visual_loop）」，过程日志记 `loop_detected` / `decision=visual_loop`。
  - `run-log.jsonl` 新增 `kind=timing` 行，`note` 含 `capture_to_ready_ms`、`ready_to_start_ms`、`execution_ms`、`input_to_frame_ms`、`new_frame`、`no_frame_total`（同源 `System.nanoTime`，不含画面与填写值）。
- **T04**（新增 `memory/StuckSignal`、`memory/OperationTrails`、`memory/OperationDistiller`、`harness/plugins/OperationExperiencePlugin`；改 `ExperienceSources`/`ExperienceIndex`/`StorageLayout`/`BaseAgent`/`RagConfiguration`/`ExperienceTools`）：
  - 筛片段规则：浏览器工具卡壳后 12 步内累计 ≥2 次卡壳，随后有一次无卡壳的写操作成功；中间有 `ask_user` 的不算。
  - 用辅助模型把片段蒸馏成脱敏操作经验卡，写入 `review/operations/<site>.md`，进 e5 索引，类型为 `operation`。
  - 蒸馏时机：启动后 60s 跑一次；每次 `fill-report.md` 写完 120s 后跑一次，按运行文件指纹增量处理。
  - 两个注入时机：进页或换页时推同站点卡片，最多 3 张；命中 `StuckSignal` 时做救援检索，最多 2 张。同一次运行一张卡只推一次。
  - 插件由 `BaseAgent` 接在 `loop-reminder` 之后。
- **调研**：只读 macair 投递存储里的 `runs/*.json` 与 `run-log.jsonl`，未接触 `settings/`、`.env*`、`uploads/`、`base/`；本地副本已删除。43 次运行筛出 79 段，主要类型为下拉/级联、点击超时被遮挡、ref 失效、上传、日期面板。43 次运行中只有 1 次使用 computer_use。
- **信号对齐**：已核对 `StuckSignal` 认的 `stale_context`、「画面无明显变化」、「提醒：…打转」与 T01–T03 输出的文字一致。
- **验证**：两个提交合并后在 `P006` 上跑 `JAVA_HOME=…openjdk@25… JOBAPPLY_APP_CONFIG=<不存在的 yaml> mvn -B clean verify`，退出码 0，157 个测试 0 失败。新增 1 个脱敏底线测试 `memory/OperationRedactionTest`；`CdpConnectionTest.verifyVisualClick` 改为断言旧画面返回 `skipped/stale_context`。
- **未运行（需用户在监控下实机验）**：
  1. 在带上传框的页面发一个会点开文件选择框的 batch，结果应为 `status=skipped reason=file_chooser_open，已执行 N/M 步`，并且 `jobs/<id>/run-log.jsonl` 有 `"kind":"timing"` 行、`new_frame=false`。
  2. 模型看图思考时手动点一下或滚一下页面，再让它点击：应返回 `stale_context` 和新图，且没有发出点击。连续点空白处应出现「画面无明显变化」。`grep -c base64 run-log.jsonl` 应为 0。
  3. 启动约 1 分钟后，`storage/review/operations/` 出现 `<site>.md`，人工检查不含个人信息。再投同类站点，对话里应出现「系统附：以前在同类页面/控件上蒸馏出的操作经验」。
  4. 和 P-005 基线（Moka 21 轮 / 0.77M / ~5 分钟）对比轮数、token 和耗时。
- **已知风险**：
  - 阈值（重排 40%、无变化判定、稳态判定、dHash ≤12/256）是经验值，未经实机校准。
  - 用户介入检测只能看到页面内事件，看不到地址栏等浏览器界面操作。
  - `ChromeOwner` 层的旧 frame id 仍沿用原失败提示，没有改成 `stale_context`。
  - 首次启动会对历史约 43 个工作台做后台蒸馏，产生辅助模型费用。
  - 跨站点救援检索没有相似度阈值。
  - `docs/system-design/html/*` 中「220ms」的描述归 system-structure-html 长期线，这次未改。
