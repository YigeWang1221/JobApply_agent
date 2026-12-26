# P-007 · 中英文切换与侧栏 Session 列表

2026-12-26 · 分支 `P007` · 状态：**第一部分已完成，用户 2026-12-26 验收通过**（任务见[任务树](../../dev-tree.md)，验证记录见[交接](P-007-handoff.md)）

依据：[开发边界](../../dev-limit.md)、[界面设计](../system-design/ui.md)、[前端模块地图](../../frontend/src/CONTEXT.md)。

## 目标

1. **T01**：在「设置 → 通用」切换中文 / English，整个前端界面立即跟着变。
2. **T02**：侧栏每个 Project 默认只显示 5 个 Session，点「展开更多」看全部；Session 列表有自己的滚动区和看得见的滚动条。

## 不做

- 不翻译后端返回的文字、Agent 的回复、提示词和用户数据（切到英文后哪些仍是中文，见 T01 末尾）。
- 不加第三种语言，不按系统语言自动选择。
- 侧栏不加相对时间，不加 Project 整组折叠，不改 Session 的排序和工作台的展开方式。
- 不改后端，不加依赖，不新增测试。

---

## 第一部分：两个小修复（T01–T02）

### P007-T01　设置中的中英文切换

**现状**

- 前端没有任何多语言机制，文案直接写在代码里：69 个 ts/tsx 文件，去掉整行注释后约 1200 行含中文。工作量主要在改文案，开关本身很小。
- [theme.ts](../../frontend/src/theme.ts) 已有「localStorage + 启动时初始化」的写法，语言设置沿用它。

**可观察行为**

- 「通用」页最上方多一行「语言 / Language」，选项是「中文」和「English」。默认中文。
- 点选后，侧栏、当前页面和设置浮窗立即变成所选语言。页面不刷新，输入框草稿、滚动位置和浮窗都保留。
- 刷新或重开 App 后仍是上次选的语言。首次启动的「选择数据位置」页也遵守这个设置。
- 日期、星期和时间跟着语言变，例如「12月26日」变成 “Dec 26”。
- 切换前已经弹出的提示和报错保持原文，下一条起用新语言。

**做法要点**

- **自己写一个小文件 `i18n.ts`，不引依赖。** 语言存在 localStorage 的 `jobapply:language`（`zh` / `en`），切换时同时更新 `<html lang>`。
- **中英文写在一起**：`t("新对话", "New chat")`。不建按键名查找的词典，1200 行文案就不用逐条起键名，review 时也能直接对照两种语言。
- **漏译怎么发现**：英文是必填参数，少写就编译失败；英文为空时显示中文。完全没包 `t()` 的中文编译器看不出来，完工前用 `rg '\p{Han}' frontend/src` 逐条过一遍，只留下注释、中文译文和下面「不能翻译」的几类。
- **写在模块顶层的文案**（如 `GeneralSettings` 的 `MODES`、`status.tsx` 的状态名、`Settings` 的分类名）只在加载时算一次，切换后不会变。统一改成存 `{ zh, en }`，显示时再用 `t()` 取。
- **即时生效**：`App` 和外层的 `StorageGate` 都订阅语言变化并重新渲染。两处都要订阅，因为 `App` 是作为子元素传给 `StorageGate` 的，只刷新外层带不动它。不用「换 key 重新挂载」，那样会丢掉页面状态。

**不能翻译的中文（代码拿它做判断、存储或发给 Agent）**

| 位置 | 用途 | 处理 |
| --- | --- | --- |
| [Assets.tsx](../../frontend/src/pages/Assets.tsx)、[ReplyForm.tsx](../../frontend/src/pages/job/ReplyForm.tsx) 的 `"简历"` / `"通用资料"` | 后端的分类值 | 值不动，只翻译显示的字 |
| [Report.tsx](../../frontend/src/pages/job/Report.tsx) 的「未解决」「字段」「- 无」 | 匹配后端报告的标题和内容 | 不动 |
| [process.ts](../../frontend/src/chat/process.ts)、[SubRuns.tsx](../../frontend/src/chat/SubRuns.tsx)、[ProcessBlock.tsx](../../frontend/src/chat/ProcessBlock.tsx) 的正则 | 从工具结果里取编号、去前缀 | 不动 |
| [JobPage.tsx](../../frontend/src/pages/JobPage.tsx) 的 `RESUME_SLOT` | 识别简历上传位置 | 不动 |
| [Profile.tsx](../../frontend/src/pages/Profile.tsx) 的 `SUGGESTIONS`（学历、政治面貌等） | 会存进用户资料 | 不动 |
| [PersonalSettings.tsx](../../frontend/src/pages/PersonalSettings.tsx) 的 `SUGGESTIONS`、`ETHNIC_GROUPS`（证件类型、民族等） | 会原样存下，并填进申请表 | 不动 |
| [Progress.tsx](../../frontend/src/pages/job/Progress.tsx) 的 `OTHER_SECTION`（「其它」） | 没写区域的字段的分组标识 | 值不动，显示时再翻译 |
| [SessionPage.tsx](../../frontend/src/pages/SessionPage.tsx) 的 `RESUME_DESKTOP`、[FollowUps.tsx](../../frontend/src/dashboard/FollowUps.tsx) 预填的草稿 | 作为用户消息发给 Agent | 不动，避免影响 Agent 的回复语言 |
| [ToolCallSettings.tsx](../../frontend/src/pages/ToolCallSettings.tsx) 的「不限」「默认（N）」 | 既显示又解析输入 | 两种语言的写法都要能解析 |

另外，侧栏的「今天 / 昨天 / 更早」、候选池的「地点未写」和用量页的「其他」同时被用作分组名，改成固定标识加显示文字。

**切到 English 后仍是中文的内容**

- **报错**：后端接口返回的原因，例如「投递或浏览器操作正在进行，请先停止……」。前端直接显示原文。
- **对话和工作台里由后端写的文字**：中断与出错说明、申请进展通知、工具步骤里的部分摘要（如「更新申请状态」）和工具结果。
- **填写报告**：标题、表头和内容由后端生成。
- **零散说明**：新 Session 的默认标题「新对话 · …」、经验检索的索引状态、后端代写的结束原因（如「用户说岗位下线了」）。
- **模型提供方预设**：部分名称和说明（如「通义千问（DashScope）」），写在后端 `ModelPresets`。
- **敏感信息**：字段的悬浮说明来自后端；证件类型、民族等输入建议会存下并填进表单，保持中文。
- **本机操作的「Continue」**：点了以后，以你的名义发给 Agent 的那句话（`RESUME_DESKTOP`）仍是中文。
- **macOS 外壳**：菜单栏、启动页和系统弹窗，写在 Swift 里，不属于前端。
- **Agent 的回复和用户数据**：公司、岗位、Session 标题、资料等。

**涉及文件**：新增 `frontend/src/i18n.ts`；`main.tsx`、`App.tsx`、`pages/GeneralSettings.tsx`、`pages/StorageLocation.tsx`；其余含界面文案的 ts/tsx 文件只换文案。文件数会很多，但一次做完，不分批。

**Verify**

- `cd frontend && npm run build` 退出码为 0。
- 切到 English 后逐页看：侧栏（含收起状态）、Dashboard 三个标签、Session、申请工作台、设置五个分类。除上面列出的内容外没有中文，按钮和表头没有被撑坏。
- 输入框里留一段草稿再切换，草稿还在；刷新后仍是 English；切回中文，文案与现在一致。
- 英文界面下，简历仍归在正确分类，填写报告的「未解决」一节有内容时仍自动展开。

### P007-T02　侧栏显示 5 个 Session 与独立滚动区

**现状**

- [App.tsx](../../frontend/src/App.tsx) 的 `Sidebar` 把每个 Project 的全部 Session 按「今天 / 昨天 / 更早」列出，没有条数限制。后端已按创建时间从新到旧排好。
- 侧栏其实能滚动，滚动条也没有被隐藏。[layout.css](../../frontend/src/styles/layout.css) 的 `.side` 设了 `overflow-y: auto`，[base.css](../../frontend/src/styles/base.css) 定义了 7px 细滚动条。从代码看有三个问题：
  1. **滚动的是整个侧栏**，标题、「新对话」和底部的设置会一起滚走，没有单独的列表滚动区。
  2. **滚动条颜色太淡**：滑块与侧栏背景的对比度，浅色约 1.5:1，深色约 1.7:1。
  3. **滚动条难以拖动**：调整侧栏宽度的手柄盖在侧栏右边缘，7px 的滚动条约有 4px 在它下面，拖到那里会变成调宽度。
- 用户没注意到滚动条，具体是哪一条造成的，待实机确认；下面的做法把三条都解决。

**可观察行为**

- **条数**：每个 Project 先显示最新的 5 个 Session。Session 下面的工作台（workspace）不计数，照常跟着所属 Session 显示。
- **展开与收起**：还有没显示的 Session 时，列表末尾出现灰色小字「展开更多」；点一下显示全部，文字变为「收起」。不超过 5 个时不出现。每个 Project 各管各的。
- **日期分组**：先取 5 个，再按今天 / 昨天 / 更早分组；没有内容的分组不显示。
- **当前打开的 Session 不在前 5 个里**：把它额外显示在自己的日期分组下，此时最多 6 行，不自动展开全部。打开的是工作台时，按它所属的 Session 处理。
- **是否记住**：不记住。刷新页面或收起侧栏后，回到默认的 5 个。
- **滚动区**：logo、「新对话」、Dashboard 和「Projects」标题固定在上方，资料、设置、外观固定在下方；中间的 Project 列表（含「新建 Project」）单独滚动。
- **滚动条**：内容超出时，列表右侧一直显示细滚动条，明暗主题下都看得清，悬停时加深，拖动不会误触宽度手柄。

**做法要点**

- `Sidebar` 里把 Project 列表包进新的滚动容器，`.side` 自身不再滚动。滚动容器在侧栏的内边距以内，滚动条自然避开宽度手柄，手柄不用改。
- 滚动条沿用全局 7px 样式，只在这个容器里加深滑块颜色，用现有的 `--muted` 变量，明暗主题自动适配。
- 收起后的窄侧栏保持现状；窄屏（≤760px）时侧栏堆在页面上方，列表随页面滚动，不单独限高。

**涉及文件**：`frontend/src/App.tsx`、`frontend/src/styles/layout.css`、`frontend/src/styles/components.css`（窄屏规则）。

**Verify**

- `cd frontend && npm run build` 退出码为 0。
- 用一个超过 5 个 Session 的 Project 看：默认 5 个，「展开更多」和「收起」正常；展开某个 Session 的工作台不影响条数；5 个及以下的 Project 没有这行字。
- 打开一个较早的 Session 或它的工作台，再收起列表，它仍然可见并高亮。
- 列表超出高度时，只有中间滚动，上下两块不动；明暗主题下都能看见并拖动滚动条，侧栏宽度仍能调整。在 macOS App 和浏览器里各看一次。

### 施工顺序与文档

先做 T02，再做 T01。两者都改 `App.tsx`，这样 T02 新增的「展开更多 / 收起」会在 T01 里一起翻译。

完成后同步：

- [ui.md](../system-design/ui.md)：侧栏的条数与滚动规则、「通用」里的语言设置（设计改动，随本计划一起确认）。
- [frontend/src/CONTEXT.md](../../frontend/src/CONTEXT.md)：登记 `i18n.ts`、新文案必须中英文一起写的约定，以及不能翻译的几类中文。
- `dev-tree.md`：计划通过后登记 P-007 与两个任务。

---

## 第二部分

待用户补充。
