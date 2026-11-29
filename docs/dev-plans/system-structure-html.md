# system-structure-html：系统架构可视化（长期维护）

> 不是一次性阶段计划，没有 P 编号。代码或设计变化时就地更新页面，任务在 `dev-tree.md` 的 `system-structure-html` 下追加。

## 目标

用一组本地 HTML 页面展示 JobApply 的系统架构与逻辑设计，用于对外讲解，也用于定位问题：一个模块在哪个文件、和谁相连、哪条链路断了、哪里文档与代码不一致。

## 位置与形式

- 目录：`docs/system-design/html/`
- 每页是一个独立的单 HTML 文件，CSS 与 JS 内联，可单独打开、单独发送。各页共用的样式与行为（导航、tabs + hash 深链、左图右详情面板、上下游链路高亮、←→ 巡检）放在用 `SUITE SHARED BEGIN/END` 注释标出的同一段代码里，各页逐字一致；改共用部分时同步所有页。
- 不依赖 CDN，双击即可打开；支持暗色模式；只做中文。
- 写作规范沿用参考套件：不写 commit SHA、不用 emoji、措辞平实；所有代码路径以**当前代码**为准，不照抄过时文档。

## 页面

| 页 | 内容 |
| --- | --- |
| `index.html` 总览 | 进程与外部依赖（前端 / 后端 / Playwright MCP / 用户 Chrome / LLM / 搜索 / macOS 外壳）及通信方式（REST、SSE、MCP、CDP） |
| `backend_layers.html` 后端分层 | api → workflow → agents → harness → tools / memory → persistence → domain（domain 最底层），主要类与文件路径 |
| `agent_runtime.html` Agent 运行时 | AgentLoopEngine 循环、插件钩子、Mode、工具集、Skill、提交守卫与 `{KEY}` 占位符链路 |
| `flows.html` 端到端流程 | 找岗位 → 开始申请 → 填表 → 提交前停下 → 用户亲手提交 → 后续 → 查状态，每步经过的类 |
| `state_and_data.html` 状态与数据 | 状态枚举与 ApplicationStateMachine 转移、storage 目录树、Job.extra |
| `issues.html` 问题与分歧 | 文档/代码分歧、handoff 已知坑、未关闭任务（对应 dev-tree 状态） |

## 维护约定

- 改动跨模块代码、或改 `docs/system-design/*.md` 时，顺手核对对应页面；页面与代码冲突时以代码为准并修页面。
- 新发现的文档/代码分歧先记进 `issues.html`，是否改文档由用户决定。
- 不得出现个人数据、密钥、storage 里的真实内容（见 `dev-limit.md`）。

## 验收

浏览器打开每页：导航、tabs、节点点击/悬停、暗色模式正常，无控制台报错；抽查页面中的代码路径在仓库中真实存在。

## 交接记录

### 2026-11-29 首版（SSH-T01）

- 产出：`docs/system-design/html/` 下 6 个单文件页（index / backend_layers / agent_runtime / flows / state_and_data / issues）+ `README.md`（加页、加节点的数据约定）。
- 共用段 `SUITE SHARED BEGIN/END`（CSS + JS）6 页逐字一致（md5 已比对）；内置 hash 深链与 `hashchange`、详情面板长代码换行。
- 已运行：各页脚本 `node --check`；临时 profile 无头 Chrome（非 9222）在 390px / 1400px 加载 6 页，控制台报错 0、tab / 节点 / 深链正常；页面内 446 条代码路径全部存在；无外部 URL。
- 未运行：用户在自己浏览器中目测验收。
- `issues.html` 记录 D1–D27 文档/代码分歧与 K1–K11 已知坑，只报告未修改；其中 D16（Mode 的 `tool-call-limit` 运行时不生效，子运行沿用父运行上限）是行为问题，是否修由用户决定。
- 坑：并行子代理共用 scratchpad 会互相覆盖临时文件，之后并行时每个子代理用独立子目录。
