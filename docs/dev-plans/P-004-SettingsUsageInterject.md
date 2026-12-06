# P-004 · 设置浮窗、用量补全与可选插话模式

- 对应设计：[ui.md](../system-design/ui.md)、[agent_runtime.md](../system-design/agent_runtime.md)
- 来源：用户 2026-12-05 试用反馈（截图：设置页「用量」热力图、投递工作台右栏「用量」折叠块）
- 涉及模块：[frontend](../../frontend/src/CONTEXT.md)、[workflow](../../backend/src/main/java/jobapply/workflow/CONTEXT.md)、[api](../../backend/src/main/java/jobapply/api/CONTEXT.md)、[harness](../../backend/src/main/java/jobapply/harness/CONTEXT.md)
- 分支：`P004`（用户从最新 `origin/main` 新建；`P003` 上未合入的 7ac50a0 不在本分支，本计划不碰它改过的 `AgentLoopEngine` 等文件）

## Goal

补齐 P-002 用量做得潦草的地方，把设置改成类 ChatGPT 的悬浮窗口，并让运行中发消息可选「插话 / 排队」。

## Scope（一次做完）

1. **用量热力图悬浮提示**（设置 → 用量）：鼠标悬浮格子显示日期、Token、消息数、缓存命中等；概览卡片同样可悬浮看说明/明细。
2. **上下文占用**：P-002 只做了 80% 自动压缩，界面从未显示占用。投递工作台右栏「用量」与 Session 对话都显示「当前上下文已用 / 模型窗口（百分比）」，口径与 `CompactionPlugin` 判定一致（最近一次响应的 promptTokens）。
3. **设置改为悬浮窗口**：类 ChatGPT 设置——遮罩上的居中模态框，左侧分类导航（模型 / 资料 / 用量 / 通用），右侧内容；Esc、点遮罩、× 关闭，关闭后回到原页面；侧栏「模型设置」入口与 `#/settings/...` 深链继续可用。
4. **可选插话模式**：输入框旁可切换「插话」（现状：Agent 下一步就看到，C010 steer）与「排队」（等本轮运行结束后作为新消息发出）；「打断并发送」保留；选择记住，「通用」设置页可改默认值。

5. **Web Search 设置与多提供方搜索 / 读取**（T05，用户 2026-12-05 批准）：设置浮窗加「Web Search」分类（provider 下拉 auto / deepseek / exa / parallel / firecrawl / tavily / zhipu / brave / searxng / duckduckgo / off，各家 key 只回显是否已填）；auto 顺序 DeepSeek（填了官方 key）→ Parallel / Exa（会话粘住）→ Firecrawl → 填了 key 的 Tavily / 智谱 / Brave → DuckDuckGo / SearXNG，429 / 额度冷却、401/403 不回退、点名不回退；`web_fetch` 直读不够先走 DeepSeek / Parallel / Firecrawl 读取再开 Chrome；提示词与 skill 改为找岗位、读详情走 `web_search` / `web_fetch`，浏览器只用于官网核验、登录站和投递。不做 deep_search，不改调研页开关策略，不用 Tavily / TinyFish 无 key 模式。

## 明确不做

- 不改 `AgentLoopEngine` 主循环；排队在 Runner / 收件箱层或前端实现。
- 不新写测试脚本、测试页；不改用量统计口径与存储格式（只补展示所需字段）。

## Acceptance

- `frontend` `npm run build`、`backend` `mvn -B clean verify` 退出码 0。
- 用户在本机 App 目测：热力图悬浮有提示；工作台与 Session 能看到上下文占用；设置以浮窗打开关闭；运行中切到「排队」发出的消息在本轮结束后才被处理。
