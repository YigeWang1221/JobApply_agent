# P-004 · 设置浮窗、用量补全与可选插话模式

- **已结项**。2026-12-14 用户确认 P004-T01 至 P004-T05 全部验证通过。详见[交接与验收记录](P-004-handoff.md)。
- 对应设计：[ui.md](../../system-design/ui.md)、[agent_runtime.md](../../system-design/agent_runtime.md)
- 来源：用户 2026-12-05 试用反馈（截图：设置页「用量」热力图、投递工作台右栏「用量」折叠块）
- 涉及模块：[frontend](../../../frontend/src/CONTEXT.md)、[workflow](../../../backend/src/main/java/jobapply/workflow/CONTEXT.md)、[api](../../../backend/src/main/java/jobapply/api/CONTEXT.md)、[harness](../../../backend/src/main/java/jobapply/harness/CONTEXT.md)
- 分支：`P004`（用户从最新 `origin/main` 新建；`P003` 上未合入的 7ac50a0 不在本分支，本计划不碰它改过的 `AgentLoopEngine` 等文件）

## Goal

在设置浮窗中查看用量和配置搜索服务。在 Session 与投递工作台查看上下文占用、调整压缩阈值，并选择运行中消息的发送时机。

## Scope

1. **T01 设置浮窗与用量提示**。设置浮窗保留深链，关闭后回到原页面。用量热力图和概览卡片支持悬浮查看日期、Token、消息数和缓存命中明细。
2. **T02 上下文占用**。Session 输入框和投递工作台显示最近一次模型调用的输入 Token、模型窗口与占用百分比。
3. **T03 插话与排队**。插话在下次调用模型前送达，排队消息等本轮运行结束后再发。保留「打断并发送」，在「通用」里设置默认方式。
4. **T04 上下文面板**。点击占用指示查看分色进度条、各类 Token 估算和剩余空间。全局自动压缩阈值可选 50%、65%、80% 或 90%，默认 80%。
5. **T05 Web Search 设置与多提供方搜索 / 读取**（用户 2026-12-05 批准）：设置浮窗加「Web Search」分类（provider 下拉 auto / deepseek / exa / parallel / firecrawl / tavily / zhipu / brave / searxng / duckduckgo / off，各家 key 只回显是否已填）；auto 顺序 DeepSeek（填了官方 key）→ Parallel / Exa（会话粘住）→ Firecrawl → 填了 key 的 Tavily / 智谱 / Brave → DuckDuckGo / SearXNG，429 / 额度冷却、401/403 不回退、点名不回退；`web_fetch` 直读不够先走 DeepSeek / Parallel / Firecrawl 读取再开 Chrome；提示词与 skill 改为找岗位、读详情走 `web_search` / `web_fetch`，浏览器只用于官网核验、登录站和投递。不做 deep_search，不改调研页开关策略，不用 Tavily / TinyFish 无 key 模式。

## 明确不做

- 不改 `AgentLoopEngine` 主循环；排队在 Runner / 收件箱层或前端实现。
- 不新写测试脚本、测试页；不改用量统计口径与存储格式（只补展示所需字段）。

## Acceptance

- 实现阶段的最终验证记录显示，后端 `mvn -B clean verify` 和前端 `npm run build` 均以退出码 0 完成。
- 用户已验收设置浮窗与用量提示、两处上下文占用、插话与排队、上下文面板与压缩阈值，以及 Session 找岗时的多提供方搜索与页面读取。
