# 开发计划归档索引

## 已验收的独立计划

| 计划 | 验收日期 | 范围 | 文档 |
| --- | --- | --- | --- |
| P-004 | 2026-12-14 | 设置浮窗、用量与上下文、插话与排队、Web Search（5/5） | [计划](P-004-SettingsUsageInterject.md) · [交接与验收](P-004-handoff.md) |

## v1.0.0 历史开发计划（P-001）

本目录归档 `v1.0.0` 发布前的全部历史阶段计划（`C000`–`C031`、原索引 `dev-plan.md` 与 `plan/README.md`，保留原始 `C###` 文件名以免与 DevTree 的 `P-###` 混淆）。在 [`dev-tree.md`](../../../dev-tree.md) 中已整体冻结为只读基线 **`P-001 [Archived] v1.0.0 基线（C000–C031）`**，后续独立新功能/重构计划从 **`P-002`** 起顺延。

> 历史索引快照：[dev-plan.md](dev-plan.md) · [plan-README.md](plan-README.md) · 历史变更事实：[changelog.md](../changelog.md)

## 01 · Foundation（`C000`–`C003`）

| 归档文件 | 原编号 | 说明 |
| --- | --- | --- |
| [C000-dev-process.md](C000-dev-process.md) | `C000` | 安装开发流程 |
| [C001-scaffold.md](C001-scaffold.md) | `C001` | 本地单模块脚手架 |
| [C002-memory-ledger.md](C002-memory-ledger.md) | `C002` | Memory 与台账 |
| [C003-playwright-mcp.md](C003-playwright-mcp.md) | `C003` | Playwright MCP 接通 |

## 02 · Core Agent（`C004`–`C006`）

| 归档文件 | 原编号 | 说明 |
| --- | --- | --- |
| [C004-harness-guard.md](C004-harness-guard.md) | `C004` | Harness 拆分索引 |
| [C004-A-model-guard.md](C004-A-model-guard.md) | `C004-A` | 模型与资料导入、提交守卫 |
| [C004-A-1-profile-import.md](C004-A-1-profile-import.md) | `C004-A-1` | 资料导入流水线 |
| [C004-A-2-profile-review.md](C004-A-2-profile-review.md) | `C004-A-2` | 资料核实视图 |
| [C004-B-fixed-graph-harness.md](C004-B-fixed-graph-harness.md) | `C004-B` | 固定图 Harness（历史已取代） |
| [C004-C-agent-rework-draft.md](C004-C-agent-rework-draft.md) | `C004-C` | Agent 重构草案（历史作废） |
| [C004-D-agent-loop.md](C004-D-agent-loop.md) | `C004-D` | 申请 Agent 循环 |
| [C004-A-fix-resume-project.md](C004-A-fix-resume-project.md) | `C004-A-fix` | 原件归属 Project 与软删 |
| [C005-research-agent.md](C005-research-agent.md) | `C005` | 调研 Session Agent |
| [C005-ui.md](C005-ui.md) | `C005-ui` | 主界面、侧栏与工作台 |
| [C005-fix-posting-status.md](C005-fix-posting-status.md) | `C005-fix` | 岗位下线状态与详情核对 |
| [C005-fix-session-opening.md](C005-fix-session-opening.md) | `C005-fix` | 新建 Session 空白开场 |
| [C006-front-chat-ui.md](C006-front-chat-ui.md) | `C006-front` | 对话界面重做 |
| [C006-agent-live-steps.md](C006-agent-live-steps.md) | `C006-agent` | 后端思考与步骤流式推送 |
| [C006-fix-attachments.md](C006-fix-attachments.md) | `C006-fix` | 整屏工作台与附件/图片 |
| [C006-fix-ui-mockup.md](C006-fix-ui-mockup.md) | `C006-fix` | 示意页版式对齐 |
| [C006-fix-runtime.md](C006-fix-runtime.md) | `C006-fix` | 事件日志、可续接推送与工具可重放 |
| [C006-fix-runtime-2.md](C006-fix-runtime-2.md) | `C006-fix` | 申请排队、标签页认领与循环合并 |
| [C006-fix-browser.md](C006-fix-browser.md) | `C006-fix` | 浏览器连接状态与标签页约束 |
| [C006-fix-real-run.md](C006-fix-real-run.md) | `C006-fix` | 真实跑通问题记录与修补 |
| [C006-fix-final-reply.md](C006-fix-final-reply.md) | `C006-fix` | 结果展示与线程静默回报 |
| [C006-fix-global-dashboard.md](C006-fix-global-dashboard.md) | `C006-fix` | 全局单处 Dashboard 与 Project 下拉 |

## 03 · Features（`C007`–`C019`）

| 归档文件 | 原编号 | 说明 |
| --- | --- | --- |
| [C007-after-submit.md](C007-after-submit.md) | `C007` | 提交后状态记录与跟进提醒 |
| [C008-resume-match.md](C008-resume-match.md) | `C008` | 按岗位简历排名与建议 |
| [C008-fix-resume-confirm.md](C008-fix-resume-confirm.md) | `C008-fix` | 确认简历作为默认上传文件 1 |
| [C009-sensitive-placeholders.md](C009-sensitive-placeholders.md) | `C009` | 敏感信息占位符（并入 `C014`） |
| [C010-steer.md](C010-steer.md) | `C010` | 运行中插话（steer）与打断发送 |
| [C011-concurrent-workers.md](C011-concurrent-workers.md) | `C011` | 多 Worker 并发共享 Chrome |
| [C011-smoke-test.md](C011-smoke-test.md) | `C011-smoke` | 并发冒烟手册与观测脚本（[c011_smoke_observe.py](c011_smoke_observe.py)） |
| [C011-fix-stuck-tab.md](C011-fix-stuck-tab.md) | `C011-fix` | 卡住标签页与睡着页 MCP 预加载修复 |
| [C012-worker-settings.md](C012-worker-settings.md) | `C012` | 设置页配置并发 Worker 数量 |
| [C013-delete-session-project.md](C013-delete-session-project.md) | `C013` | 软删除 Session / Project |
| [C014-interviews-memory-cover-letter.md](C014-interviews-memory-cover-letter.md) | `C014` | 面试轮次复盘、Memory 更新与 Cover Letter |
| [C015-readme.md](C015-readme.md) | `C015` | README 项目介绍与架构图 |
| [C016-dropdowns.md](C016-dropdowns.md) | `C016` | 下拉框、级联与日期控件填表 |
| [C017-macos-app.md](C017-macos-app.md) | `C017` | macOS WKWebView App 打包 |
| [C017-fix-chrome-port.md](C017-fix-chrome-port.md) | `C017-fix` | App 直连 9222 端口与快速退出 |
| [C017-fix-back-navigation.md](C017-fix-back-navigation.md) | `C017-fix` | 侧栏返回上一页与 `⌘[` 快捷键 |
| [C017-fix-app-size.md](C017-fix-app-size.md) | `C017-fix` | App 与 DMG 打包瘦身 |
| [C018-tool-call-limits.md](C018-tool-call-limits.md) | `C018` | 设置页工具调用上限配置 |
| [C019-application-state.md](C019-application-state.md) | `C019` | `ApplicationState` 字段清单与进度计划 |

## 04 · Refinement & Base Agent（`C020`–`C031`）

| 归档文件 | 原编号 | 说明 |
| --- | --- | --- |
| [C020-holistic-refinement.md](C020-holistic-refinement.md) | `C020` | A–E 整体精炼 |
| [C021-workspace-flow-and-sidebar.md](C021-workspace-flow-and-sidebar.md) | `C021` | 工作台闭环投递、三级 Memory 与三级侧栏 |
| [C022-workspace-followup-and-rag.md](C022-workspace-followup-and-rag.md) | `C022` | 工作台后续段与跨工作台经验 RAG |
| [C023-ui-polish-resizable.md](C023-ui-polish-resizable.md) | `C023` | UI 视觉打磨与可拖拽伸缩栏 |
| [C024-manual-outcome-reason.md](C024-manual-outcome-reason.md) | `C024` | 手动投递结果与原因记录 |
| [C024-fix-status-and-timeline.md](C024-fix-status-and-timeline.md) | `C024-fix` | 状态用词规范与时间线详情 |
| [C025-settings-ui-polish.md](C025-settings-ui-polish.md) | `C025` | 设置页输入法与表单控件打磨 |
| [C025-fix-model-delete.md](C025-fix-model-delete.md) | `C025-fix` | 模型与提供方删除修复 |
| [C026-portal-status-check.md](C026-portal-status-check.md) | `C026` | 官网投递状态批量巡检 |
| [C026-fix-keep-login-tabs.md](C026-fix-keep-login-tabs.md) | `C026-fix` | 批末去重打开待登录门户标签页 |
| [C027-thinking-strength.md](C027-thinking-strength.md) | `C027` | DeepSeek 思考强度选择 |
| [C027-fix-gemini-thinking.md](C027-fix-gemini-thinking.md) | `C027-fix` | Gemini 思考强度与签名回传 |
| [C028-chatgpt-plan-signin.md](C028-chatgpt-plan-signin.md) | `C028` | ChatGPT 套餐 OAuth 登录与 Responses API |
| [C029-jvm-memory.md](C029-jvm-memory.md) | `C029` | JVM 内存限制与嵌入模型按需加载/卸载 |
| [C030-unified-base-agent-and-detox.md](C030-unified-base-agent-and-detox.md) | `C030` | 统一 Base Agent 运行时与安全排毒 |
| [C030-fix-storage-modes.md](C030-fix-storage-modes.md) | `C030-fix` | `storage/modes/` 外置与热加载 |
| [C031-ui-claude-notion-polish.md](C031-ui-claude-notion-polish.md) | `C031` | Claude / Notion 风格 UI 与 macOS 融合标题栏 |
