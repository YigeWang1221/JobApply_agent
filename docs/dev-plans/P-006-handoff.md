# P-006 交接记录 · Computer Use 视觉感知与轨迹 RAG + 视频/多模态理解插件

[开发计划](P-006-ComputerUseVisualRagAndVideo.md) · [任务树](../../dev-tree.md) · [Skydive 调研](../reference/research-skydive.md) · [P-005 基线](P-005-handoff.md)

## 起始基线（2026-12-16）

- **分支**：`feat/P-006-cu-visual-video-rag`（自本地 `main` 提交 `736765e` 切出，已包含合并入库的 `docs/reference/research-skydive.md`）。
- **测试结构基线（2026-12-16 清理完成）**：`backend/src/test/` 已精简至 17 个守底线测试 + 3 个纯内存助手（156 项用例，`mvn -B clean verify` ~16s 全过），移除了 88 个冗余测试/假仿真器/手动脚本与 30 个假夹具。
- **性能参照**：P-005 T05 纯视觉优化后（Moka 差异核对 + 修补 + 保存回读，`deepseek-v4.1-flash` 512k）：21 轮 / 25 次工具调用 / 0.77M tokens / ~5 分钟。
- **结构划分**：
  - 第一部分（T01–T04）：Computer Use 本地视觉感知、稳定回执与操作轨迹 RAG；
  - 第二部分（T05–T07）：面向非视频 / 纯文本模型的视频与多模态理解插件。

## 进展与验证记录

- 计划与任务已登记，尚未开始代码实施；下一待执行任务：`P006-T01`（解耦 batch 回执与四段耗时埋点）。
