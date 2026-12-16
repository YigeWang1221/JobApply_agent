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

### 2026-12-16 · P-006 第一部分修补：滑动窗口与可调参数

- **起因**：T02/T03 的阈值写死在代码里，目标附近有轮播、加载转圈、闪烁光标、hover 效果时每次都被当成重排，模型卡在「点击 → 被跳过 → 再点」的循环。
- **改动**（`tools/FrameWindow`、`tools/VisionTuning` 新增；改 `tools/ChromeVision`、`tools/FrameDiff`、`tools/BrowserSession`（`Timing.vision`）、`tools/BrowserFillTools`、`tools/ToolOutcome`、`persistence/ComputerUseSettingsFile`、`config/ApplicationConfiguration`）：
  1. **滑动窗口**：每个标签页（每个 `ChromeVision`）在内存里保留最近 `window_frames` 张灰度采样，放入的是交付画面、点击前的邻域采样、稳态采帧的最后一张。系统发输入前打断配对，所以只统计「中间没有系统输入」的相邻两张；同一块在这些配对里至少变过 `active_changes` 次就是活动区。重排检查、「画面无明显变化」、稳态判定都排除活动区；稳态门槛 = max(`steady_blocks`, 总块数 0.25%, 窗口抖动)，窗口抖动取这些配对排除活动区后变化块数的中位数，最多按总块数 5% 算。视口尺寸变化、相邻两张大半屏都变（导航、换页、大滚动）、或调用时没有依据画面（frame 代次重置）时清空。不落盘。
     - 轮播误判的脱困路径：第一次点击被判重排 → 跳过时照常交新图（又一对无输入配对）→ 第二次点击前邻域采样再形成一对，此时轮播块已累计 ≥2 次变化，被排除，点击放行。
  2. **yaml 热调**：参数放在 `storage/settings/computer-use.yaml`，与 `enabled` 同一文件（不含密钥）。每次动作读一次，按文件修改时间缓存；保存后下一次动作生效，不用重启。缺省、类型不对或越界的键单独用默认值，YAML 暂时不合法时全部用默认值；只有 `enabled` 的旧文件照常可用。设置页切换开关时只改 `enabled` 这一行，保留调参键与注释；新建文件时附一段注释掉的调参说明。
  3. **日志实测值**：`kind=timing` 行 `note` 末尾追加数字（只有数字，`stale_context` 那次也记）。

- **yaml 示例（全部键与默认值）**：

```yaml
enabled: true
window_frames: 8          # 每个标签页内存里保留的最近灰度采样张数（滑动窗口）；1 表示不判活动区（回到修补前的行为）
active_changes: 2         # 窗口里同一块在无系统输入的相邻采样之间至少变过几次，才算活动区（动画/轮播/光标/hover）
reflow_ratio: 0.4         # 点击前目标邻域（排除活动区）变化块占比 >= 这个值判为重排并跳过点击；>1 等于关闭重排检查
reflow_radius: 24         # 重排检查的目标邻域半径（CSS 像素）
effect_radius: 32         # 判「画面无明显变化」时看的目标邻域半径（CSS 像素）
effect_noise_blocks: 3    # 判「画面无明显变化」时整屏（排除活动区）允许的零星变化块数
block_diff: 16            # 一块（8×8 CSS 像素）平均灰度差超过这个值才算变了（0–255）
steady_blocks: 3          # 稳态判定最少容忍的变化块数（另参考总块数 0.25% 与窗口抖动）
settle_step_ms: 30        # 稳态采帧间隔（毫秒）
settle_max_ms: 1200       # 稳态采帧最长等待（毫秒）
same_hash_bits: 12        # 两张画面 dHash 相差 <= 这么多位（共 256 位）算同一画面，视觉打转提醒用
```

  合法范围：`window_frames` 1–64、`active_changes` 1–63、`reflow_ratio` 0.01–1.01、两个半径 4–400、`effect_noise_blocks` / `steady_blocks` 0–10000、`block_diff` 1–255、`settle_step_ms` 10–1000、`settle_max_ms` 0–10000、`same_hash_bits` 0–128；整数键必须是整数。

- **timing 行示例**（`note` 字段）：

```
call=call_7 target=8F2C… frame=a1b2c3d4e5f6 steps=0/1 capture_to_ready_ms=2140 ready_to_start_ms=- execution_ms=- input_to_frame_ms=- new_frame=true no_frame_total=0 reflow=0.56 effect_blocks=4 effect_patch=- active_blocks=0 hash_diff=9 settle_ms=- settle_samples=-
call=call_8 target=8F2C… frame=0f9e8d7c6b5a steps=1/1 capture_to_ready_ms=1830 ready_to_start_ms=12 execution_ms=41 input_to_frame_ms=210 new_frame=true no_frame_total=0 reflow=0.08 effect_blocks=37 effect_patch=6 active_blocks=14 hash_diff=21 settle_ms=95 settle_samples=3
```

  字段：`reflow` 点击前目标邻域变化比例（batch 里多步取最大，没做重排检查为 `-`）；`effect_blocks` / `effect_patch` 动作前后整屏 / 目标邻域（`effect_radius`）变化块数，已排除活动区；`active_blocks` 最近一次计算时的活动区块数；`hash_diff` 新交付画面与上一张交付画面的 dHash 位差；`settle_ms` / `settle_samples` 稳态等待毫秒与采样张数（采不到图退回固定等待时 samples=0）。

- **调参方法**：
  - **误判重排**（timing 行 `outcome=skipped decision=stale_context`，`reflow` 只比 `reflow_ratio` 略高，而页面其实没动）：先把 `reflow_ratio` 调大（0.4 → 0.6 / 0.8）；目标附近有大块动画时把 `reflow_radius` 调小（24 → 16）；画面有细微噪声（视频背景、渐变）时把 `block_diff` 调大（16 → 24）。动画区域没被识别为活动区（`active_blocks=0`）时，把 `active_changes` 调成 1 或把 `window_frames` 调大。实在不想要重排检查时 `reflow_ratio: 1.01`。
  - **漏判重排**（点歪了却没被拦下）：反方向调，`reflow_ratio` 调小、`active_changes` 调大。
  - **「画面无明显变化」误报**（明明有反应）：`effect_noise_blocks` 调小或 `block_diff` 调小；漏报（点空白也不提示）：`effect_noise_blocks` 调大。
  - **新图交得太早 / 太晚**：看 `settle_ms` 与 `settle_samples`。太早（截到过渡中途）调小 `steady_blocks`、调大 `settle_step_ms`；总是顶到 `settle_max_ms` 而页面早已稳定，说明有持续动画未被识别，调大 `steady_blocks` 或降低 `settle_max_ms`。
  - **视觉打转提醒**：误报调小 `same_hash_bits`（12 → 8），漏报调大（12 → 16）；参考 `hash_diff` 的实际分布。
- **验证**：`JAVA_HOME=…openjdk@25… JOBAPPLY_APP_CONFIG=<不存在的 yaml> mvn -B clean verify` 退出码 0，157 个测试 0 失败（`CdpConnectionTest.verifyVisualClick` 未改，照常通过）；用 jshell 在临时目录手动核对过 yaml 缺省、单键非法、开关写入保留调参键与注释、flow 写法合并。未新增测试。
- **未运行**：真实 Chrome 上轮播 / 转圈 / hover 场景的实测，需用户在监控下跑，看 timing 行的 `reflow` 与 `active_blocks` 是否符合预期。
- **已知风险**：
  - 活动区要靠「无输入的相邻采样」积累，页面刚打开或刚清空窗口时第一次点击仍可能被误判一次（第二次放行）。
  - 被点击过、连续两次动作后又自己变化的区域（例如展开后自动收起的提示）可能被当成活动区，那里的重排检查与「无变化」判断会变得不敏感。
  - 真人在模型思考期间的操作也会被计入窗口配对，可能把它碰过的区域标为活动区；用户介入仍由 `visual.js` 的事件检查单独拦截。
  - 改了 `block_diff` 后，窗口里已有的配对仍是按旧值算的，下一次清空或滚出窗口后才完全按新值。
