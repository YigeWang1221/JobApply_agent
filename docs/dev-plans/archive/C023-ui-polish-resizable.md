# C023 · UI 增量：视觉打磨与左右栏可拖拽伸缩

- 对应 Master：[ui.md](../../system-design/ui.md)「界面结构」（不改结构，只改样子和栏宽）
- 依据：用户（2026-10-31）：「做 UI design 的增量开发，第一个是现在不够美观，第二个是现在的 app 左右边框栏不能自由伸缩」。
- 状态：**A、B、C、D、E 已施工，等用户在浏览器里看**（2026-10-31；计划经用户确认后施工）。
- 设计语言不变：沿用 C005 / C006-fix 版式定下的样子（[ui-mockup.html](../../reference/ui-mockup.html)：暖灰底、白面板、细边框、8px 圆角、IBM Plex、深色跟随系统）。这是打磨，不是重做。

## 现状（无头 Chromium + 虚构数据截图看到的，2026-10-31）

截图用本地 mock 接口在草稿目录里拍，不是用户数据，不进仓库。

1. **侧栏太挤、太吵**：248px 固定宽，Session 标题被截成「找上海的 Ag…」，工作台行也截断；每一行常驻铅笔和**红色**垃圾桶图标，满屏红点；Project id（`autumn`）用等宽字体挤在标题旁；底部一大段说明文字常驻，占掉约 70px。
2. **图标混用**：「⌂ 全局」「▤ 资料与简历」「⚙ 模型设置」用 Unicode 字符，其它地方用 SVG（`chat/icons.tsx`），大小、基线都对不齐。
3. **按钮层级乱**：主按钮是纯黑（`button.primary` = `--ink`），强调色蓝只用在链接和选中；同一行里「开始投递」黑色实心、「详情」「打开工作台」描边；禁用的「开始申请」是灰色实心块，看着像坏了。工作台头部两行按钮（岗位链接、回到 Project、发现它的 Session、岗位下线了）同一权重挤在一起。
4. **标签（chip）不统一**：Session 标签 `research` 用等宽字体 + 蓝描边，状态 chip 用无衬线；右栏一行里常出现两个意思重复的 chip（「待审阅」+「停在提交前」、「等你」+「等你」），把岗位名挤成「星河数据 · …」。
5. **字小、对比度低**：大量 11–12px 文字用 `--muted #898781`，在 `#fcfcfb` 上约 3.5:1，低于小字 4.5:1；每周节奏图的坐标字约 7px。
6. **原始数据直出**：工作台右栏事件时间是 `2026-10-30T13:22:22.460Z` 这样的 ISO 串。
7. **对齐与留白**：对话页头部（约 72px）和右栏标题不在一条线；Dashboard 两列面板高度不齐，左列下方大块空白；看板空列只有「—」。
8. **深色模式**基本可用，问题同上（红色删除图标、低对比小字更明显）。

## A · 视觉打磨（只动样式和少量 JSX，不加依赖）

1. **侧栏**：行内铅笔 / 垃圾桶只在 hover、键盘聚焦、当前行时出现，垃圾桶平时用 `--muted`，hover 才变 `--crit-ink`；Project id 改成小号次要文字或只在 title 里；底部说明文字折成一个「?」提示（hover / 点击看全文）；行高、缩进、分组标题统一到 4px 网格。
2. **图标统一**：全局、资料、设置换成 `chat/icons.tsx` 里的 SVG（缺的在同一文件补 2–3 个 path）。
3. **按钮三级**：primary（实心，保持 `--ink`，见待定 1）、secondary（描边）、ghost（无边框，用于行内次要操作）；统一高度（28px / 紧凑 24px）和圆角；禁用态改为降低对比的描边样式，不再是灰实心块。工作台头部把「回到 Project / 发现它的 Session / 岗位下线了」收成 ghost 按钮或一个「更多」菜单，主操作只留一个实心。
4. **chip 统一**：一套 `.chip` 尺寸和字体（无衬线，11.5–12px，圆角 999px），语义色只用 good / warn / crit / accent / 中性五种；右栏每行只显示一个状态 chip（服务器给的 `label`），重复的那个去掉。
5. **字号与对比**：定 4 级字号变量（12 / 13 / 14 / 16，标题 20），去掉 11px 以下的字；`--muted` 调深到小字 ≥ 4.5:1（浅色约 `#74726c`，深色同步检查）；图表坐标字 ≥ 11px。
6. **时间格式**：事件时间显示成本地 `MM-DD HH:mm`（参照 `chat/MessageList.tsx` 的 `Time` 和 `dashboard/metrics.ts` 的 `dayOf`），不显示 ISO 串。
7. **对齐**：对话页头部、右栏头部同一高度；Dashboard 两列 `align-items: start` 并让较短一列不留大块空白（或改为自然流）；看板空列显示一行淡色「暂无」。
8. 只用现有颜色变量；所有新增颜色在 `:root` 和深色块各写一份。

## B · 左右栏可拖拽伸缩

- **左侧栏**：在侧栏右边缘加一条拖拽手柄（`role="separator"`、`aria-orientation="vertical"`、`aria-valuenow/min/max`、`tabIndex=0`）。宽度范围 200–420px，默认 248px。
- **右栏**（Session 页岗位栏、工作台「要你做的事」栏共用一个组件）：手柄在右栏左边缘，范围 280–560px，默认 340px；主对话区保持最小 480px，不够时先压右栏。
- **交互**：指针拖动（pointer capture，拖动时 `body` 禁止选中文字、光标 `col-resize`）；双击手柄回到默认宽；键盘 ←/→ 每次 16px，Home / End 到最小 / 最大。
- **记住宽度**：localStorage，每栏一个键：`jobapply.sidebar.width`、`jobapply.sessionPanel.width`、`jobapply.jobPanel.width`（两种右栏内容不同，分开记）。读写都包 try/catch，读不到用默认值；松手时才写。
- **收起照旧**：左栏收起到 52px 的 rail 和 `jobapply.sidebar.collapsed` 不变；收起时不显示手柄，展开回到上次拖的宽度。右栏的开 / 关按钮不变。
- **窄屏照旧**：≤1100px 右栏仍是浮层、不显示手柄；≤760px 侧栏仍堆在上方、不显示手柄。
- **实现**：一个小组件 + hook 放在 `frontend/src/`（例如 `ResizeHandle.tsx`，与 `RenameTitle.tsx` 同层），宽度写成 CSS 变量（`--side-w`、`--panel-w`），`.app` 的 `grid-template-columns` 和 `.jobsside` 的 `width` 改读变量。不加拖拽库。

## 要改的文件

- `frontend/src/styles.css`：A 的大部分；B 的手柄样式和变量。
- `frontend/src/App.tsx`：侧栏图标、行内按钮、说明折叠；左栏手柄与宽度。
- `frontend/src/pages/SessionPage.tsx`、`frontend/src/pages/JobPage.tsx`：右栏手柄与宽度；工作台头部按钮分级；右栏 chip 去重；事件时间格式。
- `frontend/src/chat/icons.tsx`：补缺的图标。
- 新增 `frontend/src/ResizeHandle.tsx`（手柄组件 + 宽度 hook）。
- 视需要小改 `frontend/src/dashboard/*.tsx`（对齐、空列、坐标字号）。不碰 `backend/`。

## 怎么确认能用

- `npm run build` 退出码 0。
- 用户在浏览器里看：全局、Project、Session、工作台、设置五页，浅色和深色各看一遍；拖左右栏、双击复位、刷新后宽度还在、收起 / 展开侧栏、把窗口缩到 1100px 和 760px 以下看布局不乱；Tab 到手柄用方向键能调宽。
- 代理可另用无头 Chromium + 草稿目录里的 mock 接口拍前后对照截图（不进仓库）。

## 不做

- 不换设计语言、字体、配色体系，不做新页面，不改信息结构和路由。
- 不加 UI 库、图标库、拖拽库或 CSS 框架。
- 不改后端接口和数据；不改窄屏（≤1100px / ≤760px）的现有行为。
- 不做手动切换深浅色的开关（仍跟随系统）。
- 不为这一步写测试。

## 已确认（用户，2026-10-31）

1. **主按钮颜色**：保持纯黑实心（`--ink`）。
2. **侧栏底部说明文字**：折成「?」提示（hover / 点击看全文）。
3. **左右栏都能自由拉伸**（用户原话：「我需要左右栏都能自由拉伸」）：左侧栏和右栏（Session 页岗位栏、工作台右栏）都可拖拽，**不设 420 / 560 这类紧上限**。每栏只有一个小的下限（左栏 180px，右栏 240px）；上限按当前窗口宽度推出来，保证主对话区至少留约 400px；窗口变化时重新夹住。右栏宽度 Session 页和工作台分开记。双击复位、键盘调宽照计划；收起 / rail、窄屏（≤1100 / ≤760）行为不变。
4. **左栏上限**：用户没单独回答，按第 3 条用「由窗口宽度推出的上限」代替 420px。

上面 B 节里的 200–420 / 280–560 / 主区 480px 以本节为准。

## 施工记录（2026-10-31）

**A · 视觉打磨**

- 侧栏（`App.tsx`、`styles.css`）：铅笔 / 垃圾桶平时隐藏，悬停、键盘聚焦（`:focus-within`）、当前行才出现；垃圾桶和铅笔同为 `--muted`，悬停才变 `--crit-ink` + 浅红底（工作台行的垃圾桶同样处理）。Project id 不再挤在标题旁，放进 `title`。底部说明折成「Projects」旁的「?」（`SideHelp`，悬停 / 聚焦 / 点击显示，浮层宽度不超出侧栏）。全局、资料与简历、模型设置换成 `chat/icons.tsx` 的 SVG；`icons.tsx` 补一个 `help` 图标（`home` / `file` / `gear` 原来就有）。
- 按钮：主按钮仍是 `--ink` 黑实心；禁用的主按钮改为透明底 + 细描边 + `--muted` 字（不再是灰实心块）；新增 `button.ghost`（无边框）；`btn-xs` 最小高度 24px。工作台头部「回到 Project / 发现它的 Session / 会话已删除 / 岗位下线了」收进一个「更多 ▾」菜单（`<details>`），头部只剩一个实心主按钮「开始申请」。
- chip：`.chip` 固定无衬线、12px、行高 18px、圆角 999px；Session 标签 `tagc` 改为 `chip tagc`（Session 页头部和 Dashboard「最近的 Session」）。`JobState` 加 `compact`：申请线程在动时只显示申请状态，否则显示阶段，另一个写进 `title`；Session 右栏每行和工作台头部用 `compact`。
- 字号与对比：`:root` 加 `--fs-xs/sm/md/lg/xl`（12/13/14/16/20）；所有 9 / 10.5 / 11 / 11.5px 改成 12px，图表坐标字保留 11px（原 9px 的柱内数字改 11px）。`--muted` 浅色 `#898781` → `#6f6d67`（在 `--surface` 上约 4.9:1、在 `--bg` 上约 4.6:1），深色 → `#9a9890`。
- 每周节奏图：宽度随周数（每周 56，360–960），`maxWidth` 等于自身宽度，不再把 960 宽的图缩进窄列（坐标字原来约 7px）。
- 事件时间：工作台右栏事件、简历排名时间显示本地 `MM-DD HH:mm`（`JobPage.tsx` 的 `shortTime`）。
- 对齐：对话页头部和右栏头部都至少 64px、同一条底线。Dashboard 改为两列各一叠：左「漏斗 + 每周节奏」，右「接下来 7 天 + 待追踪 + 复盘概览」，下面是看板和时间线；看板空列显示一行淡色「暂无」。

**B · 左右栏拖拽**

- 新增 `frontend/src/ResizeHandle.tsx`：`ResizeHandle`（`role="separator"`、`aria-orientation/valuenow/valuemin/valuemax`、`tabIndex=0`；指针拖动用 pointer capture，拖动中直接改目标元素上的 CSS 变量、不每帧重渲染，`body.resizing` 禁选中、光标 `col-resize`；双击复位；←/→ 每次 16px，Home / End 到下限 / 上限）、`useStoredWidth`（localStorage，读写包 try/catch，松手才写）、`useWindowWidth`、`ResizablePanel`（右栏共用）。
- 左栏：`.app` 的 `grid-template-columns` 读 `--side-w`；默认 248，下限 180，上限 = 窗口宽 − 400（对话页 / 工作台且宽于 1100 时再减右栏下限 240）；窗口变化时重新夹住（只夹显示值，记住的值不变）。键 `jobapply.sidebar.width`。手柄 `position: fixed` 贴在侧栏右边缘；收起（rail）时不渲染手柄。
- 右栏：`.jobsside` 用 `flex: 0 1 var(--panel-w)`、`min-width: 240px`，宽屏时 `.chatmain` `min-width: 400px`，所以窗口或左栏变宽时由 CSS 先压右栏；拖动上限 = 对话页宽 − 400。默认 340。Session 页键 `jobapply.sessionPanel.width`，工作台键 `jobapply.jobPanel.width`。右栏窄于 300px 时（容器查询）岗位行的按钮换到标题下面。
- 窄屏照旧：≤1100 右栏仍是浮层、不显示右栏手柄；≤760 侧栏仍堆在上方、不显示左栏手柄。

**验证**

- `frontend/` 里 `npm run build` 退出码 0。
- 无头 Chromium（Playwright 自带的 headless shell，草稿目录 mock 接口，虚构数据）拍了全局 / Project / Session / 工作台浅深各一张，另拍拖宽、拖到极限、拖到下限、工作台右栏拖宽、1200 / 1000 / 700 宽、「?」提示、「更多」菜单。用 CDP 发鼠标事件拖手柄，量到：默认 248 / 340 → 拖宽 388 / 500；拖到极限侧栏 800、右栏被压到 240、主区 400；拖到下限 180 / 240；同页刷新后宽度还在；工作台右栏单独记（默认 340，拖到 460，双击回 340）；键盘 → 两次 +32；1200 宽时侧栏、右栏、主区仍合计不溢出。
- 用户在浏览器里看：未运行（等用户）。

## 偏差

- 计划 A-3 写「收成 ghost 按钮或一个『更多』菜单」：选了「更多」菜单，因为改成 ghost 后头部在 1440 宽仍折成两行。
- 工作台头部的状态 chip 也用了 `compact`（计划只点了右栏）：原来同样是「待审阅 + 停在提交前」两个意思重复的 chip。
- Dashboard 的「每周节奏」「复盘概览」挪进上面两列（原来在看板和时间线下面单独一行），用来消掉左列下方的空白；信息没有增减。
- 截图里过程摘要的「其他 -2 步」是 mock 数据（步骤里 `kind` 与工具计数对不上）造成的，没在真实数据里复现，没追。

## C 候选池：先公司、再地点；名字不完全一样时由模型归并

- 依据：用户（2026-10-31）：「在全局中，池子的分类应该先公司再位置（就是公司点进去之后在根据位置分类（如果有位置的话）），如果名字不是100% 同样的话应该让LLM辅助分类，现在池子太乱了」。
- 状态：**已施工，等用户在浏览器里看**（2026-10-31；用户「按照建议开发」，待定 1–3 取建议）。
- 对应 Master：[ui.md](../../system-design/ui.md)「候选池」、[memory.md](../../system-design/memory.md) 目录树里的 `cache/`（改动见下「要用户确认的 Master 改动」）。

### 现状（为什么乱）

- `LeadPool.tsx`（全局页和 Project 页的「候选池」页签共用，经 `Dashboard.tsx`）按 `job.company` **原文精确相等**分组；`city` 只在每行小字里显示，不参与分组。
- `company` / `city` 是 `add_lead` 时模型照页面写的原文（`job.md` frontmatter），没有任何归一。真实数据里同一集团写成了 6 种名字（集团名、事业群、工作室、括号注明部门……），各成一组；城市同时有「北京」和「北京市」这类写法。公司记忆 `companies/<company>.md` 也已出现同一家的两种写法（本步不动，见不做）。
- 后端没有分组逻辑：`GET /api/jobs`（全局）和 `GET /api/projects/{id}` 只把原文给前端；去重键 `JobPosting.dedupeKey()` 也只做大小写 / 空白归一。

### 目标与可观察行为

- 输入：候选池里的岗位（全局页是所有 Project，Project 页是本 Project）。
- 输出：**全局页**第一层按 **Project** 分组，Project 内再按公司、地点；**Project 页**直接从公司开始。分组永远在一个 Project 内，不跨 Project 合并（不同 Project 的投递时间和个人背景不同，用户确认，2026-10-31）。公司这一层按**公司组**折叠，公司组名由模型归并（同一家公司的不同写法进同一组）；展开后，如果组内岗位有 ≥2 个不同地点，再按**地点组**分小节（地点同样归并，「北京 / 北京市」一组）；只有一个地点或都没写地点时不出小节，直接列岗位。每行仍显示岗位**原文**公司名（看得出是哪个部门），以及原文城市。
- 状态：归并结果存在一份映射文件里（原文 → 组名），已映射过的名字不再调模型；新名字第一次出现时调一次辅助模型。
- 失败可见：没配模型或调用失败时，候选池按原文精确分组照常显示，上面一行淡色字「有 N 个公司名 / 地点没有归并：<原因>」+「重试」。

### 设计

1. **映射放在哪**：一份全局文件 `storage/cache/lead-groups.json`：`{"companies": {原文: 组名}, "cities": {原文: 组名}}`。映射本身跨 Project 共用（同一个原文名在哪个 Project 都归到同一组名，只调一次模型）；但分组只在一个 Project 内做，全局页不把不同 Project 的岗位并进同一个公司组。不写进 `job.md`，不改 Job 数据字段；删掉这份文件，下次打开候选池会重新归并一次。
2. **什么时候调模型**：打开候选池时（懒触发）。前端把当前池子里出现的原文公司名、城市名发给后端；后端查映射，**只有不在映射里的名字**才调模型，一次调用处理全部新名字，写回映射后返回完整映射。已全部映射时不调模型、立即返回。前端在组件挂载和 `leads` 里出现新名字时各调一次，不是每次渲染都调。先用原文分组渲染，映射回来后重排（第一次见到新名字时有一次重排）。
3. **怎么调模型**：用 `ModelRegistry.auxiliaryOrMain()`（辅助模型，没有就用主模型，和 `AssetAnalyzer` 同一路）。提示词给出：已有的组名（让新名字优先并入已有组）+ 新的原文名，要求返回 JSON 映射；「哪些算同一家」完全由模型判断（集团 / 事业群 / 工作室 / 子品牌并成一家，见待定 1），代码里不写别名表、不写去「市」「（…）」之类规则。后端只校验返回的是请求过的原文名、组名非空；漏掉的名字留作「未归并」。同一时刻只跑一次（单飞锁），并发请求等同一次结果。
4. **地点**：每个岗位的 `city` 是列表。地点组键 = 各城市归并后的组名去重排序、用「、」连接（例如「北京、上海」自成一组）；没有城市的进「地点未写」。
5. **全局页的 Project 层**：每个 Project 一行（Project 名、候选数），展开后是这个 Project 的公司组；Project 页没有这一层。行内不再重复显示 Project 名。
6. **公司头那行的计数**（候选 N、想投 N、已申请 N…）按「本 Project 内的公司组」算，已转申请的岗位同样用映射归组。排序规则不变（想投 + 新发现多的公司在前）。
7. **失败**：模型未配置 / 调用异常 / 返回不是合法 JSON 时，接口照样 200 返回已有映射，附 `error`（原因原文）；不写半截映射。前端未归并的名字按原文分组，并显示上面那一行提示和「重试」（重试 = 再调一次接口）。

### 要改的文件

- 新增 `backend/src/main/java/jobapply/memory/LeadGroups.java`：读写映射文件、对未映射名字调辅助模型、单飞锁。
- `backend/src/main/java/jobapply/persistence/StorageLayout.java`：加 `cache/lead-groups.json` 路径。
- 新增 `backend/src/main/java/jobapply/api/LeadGroupController.java`：`POST /api/lead-groups`，请求 `{companies: [...], cities: [...]}`，返回 `{companies: {...}, cities: {...}, error?}`。
- `backend/src/main/java/jobapply/config/SettingsConfiguration.java`：注册 `LeadGroups` bean（`registry::auxiliaryOrMain`）。
- `frontend/src/api.ts`：`leadGroups(...)` 和类型。
- `frontend/src/dashboard/LeadPool.tsx`：调接口、分组（全局页 Project → 公司 → 地点，Project 页 公司 → 地点）、未归并提示和「重试」；行内显示原文公司名。
- `frontend/src/dashboard/Dashboard.tsx`：候选池说明文字改成「按公司、再按地点分组」。
- `frontend/src/styles.css`：地点小节标题样式（沿用现有变量）。

### 怎么确认能用

- `backend/` 里 `mvn -B clean verify`、`frontend/` 里 `npm run build` 退出码 0。
- 用户在浏览器里看全局页和 Project 页的候选池：全局页先按 Project 分，同一家公司在两个 Project 里各自出现、不合并；同一集团的几种写法进一组、组内按地点分小节、「北京 / 北京市」一组；再打开一次不再调模型（看 `cache/lead-groups.json` 没变、页面立即分好）；把辅助 / 主模型都去掉或断网时，候选池按原文分组并出现那行提示，恢复后点「重试」能归并。

### 不做

- 不改 `job.md` 的 `company` / `city` 原文，不改 `add_lead`、去重键和公司记忆 `companies/<company>.md` 的文件名。
- 不改 `tracker/leads.md` / `leads.csv` 的分组（台账生成不调模型）。
- 不做手动改映射的界面（要改就删掉文件重来，见待定 3）。
- 申请总表、看板、Session 右栏不按公司组改。
- 不为这一步写测试。

### Master 改动（用户确认，2026-10-31，已改）

- `ui.md`「候选池」第 1 条改为：「分组永远在一个 Project 内：全局页按 Project → 公司 → 地点，Project 页按公司 → 地点（公司内有 ≥2 个地点时才分地点）；不跨 Project 合并，因为不同 Project 的投递时间和个人背景不同。公司名、地点写法不完全一样时由辅助模型归并成同一组，归并结果缓存，不重复调用；没有模型或调用失败时按原文分组并提示。每个岗位行仍显示原文公司名。」
- `ui.md`「模型设置」辅助模型那一行的用途加「候选池公司名 / 地点归并」。
- `memory.md` 目录树 `cache/` 一行加 `lead-groups.json`（候选池公司名 / 地点归并映射，可删除重建）。`job.md` 字段不变。

### 待定（已全部确认，用户 2026-10-31「按照建议开发」）

1. **已确认：并成一家**。**集团和下属部门 / 事业群算不算一家**（例如集团名 vs 集团下的游戏工作室、括号注明部门）：建议**并成一家**（按集团 / 品牌），行内保留原文部门名，求职者一眼看到这家投了几个；如果你希望事业群单独成组（各自额度不同），提示词改成「同一法人 / 同一招聘入口才并」。
2. **已确认：打开候选池时懒触发**。**触发时机**：建议用上面的「打开候选池时懒触发」一条路（同时覆盖已有数据和新岗位），不在 `add_lead` 时另加后台归并；代价是新公司第一次出现时页面会重排一次。
3. **已确认：不做编辑界面，映射在 `cache/lead-groups.json`，可删重建**。**归并错了怎么办**：建议本步不做编辑界面；映射在 `cache/` 里可删重建。如果你希望能手动纠正，改放 `storage/companies/` 下作为可编辑记忆、模型只补新名字。
4. **全局页跨 Project 是否合并成同一公司组**：**已确认（用户，2026-10-31）**：不合并。全局页按 Project → 公司 → 地点；Project 页按公司 → 地点。公司名映射缓存仍是全局的，但分组只在 Project 内。

### 施工记录（C，2026-10-31）

- 后端：新增 `memory/LeadGroups.java`（读写 `cache/lead-groups.json`；只对映射里没有的名字调 `auxiliaryOrMain`，一次调用处理全部新名字，走 `StructuredCall`（JSON Schema：`companies` / `cities` 两个 `{name, group}` 列表，解析失败重试一次）；只收请求过的原文名、组名非空；`synchronized` 单飞，后到的请求等前一次写完再查映射，已映射的不再调模型；失败返回已有映射 + `error`，不写半截映射；映射文件坏了按空映射重建）。`StorageLayout.leadGroups()`；`SettingsConfiguration` 注册 bean；新增 `api/LeadGroupController.java`：`POST /api/lead-groups`，失败也 200 带 `error`。提示词只说「同一集团 / 品牌下的事业群、工作室、子公司、括号部门并成一组；同城不同写法并成一组；不确定就单独成组；新名字并入已有组时组名一字不差」，代码里没有别名表或去后缀规则。
- 前端：`api.ts` 加 `leadGroups` 和 `LeadGroups` 类型。`LeadPool.tsx` 重写分组：全局页 Project → 公司组 → 地点小节，Project 页公司组 → 地点小节；公司组内有 ≥2 个地点组才分小节（多城市岗位的地点键是归并后的城市去重排序用「、」连接，没写城市的进「地点未写」，排最后）；公司头的计数和「已申请」都按本 Project 内的公司组算；公司头 `title` 列出页面上的各种写法；每行小字第一个是原文公司名、原文城市，不再重复 Project 名。挂载和出现新名字时各问一次后端（用 ref 记已问过的名字），先按原文渲染、映射回来后重排；有没归并的名字且有原因时，列表上面一行淡色字「有 N 个公司名 / 地点没有归并（按原文分组）：<原因>」+「重试」（重试把全部名字再发一次）。`Dashboard.tsx` 的候选池说明按页面改；`TabBody` 加 `projectTitle`，`Global.tsx` 传 Project 名。`styles.css` 加 `.projbody`、`.locsec`、`.lochead`、`.groupnote`（只用现有变量）。
- Master：`ui.md`「候选池」第 1 条、「模型设置」辅助模型用途；`memory.md` 目录树 `cache/` 加 `lead-groups.json`（用户确认，2026-10-31）。
- 验证：`backend/` 里 `JOBAPPLY_APP_CONFIG=/tmp/jobapply-nonexistent-app.yaml mvn -B clean verify`（JDK 25）退出码 0（单元 662 + 场景 1，0 失败）；`frontend/` 里 `npm run build` 退出码 0。无头 Chromium + 草稿目录 mock（虚构岗位：两个 Project，同一集团 4 种写法、「北京 / 北京市」「上海 / Shanghai」等，mock 的 `/api/lead-groups` 返回固定映射或失败）拍了全局收起 / 展开（浅、深）、Project 展开、失败提示、点「重试」后归并：全局页两个 Project 各自有「星河集团」组、不合并；同集团四种写法进一组、按北京 / 上海 / 北京、上海分小节；失败时按原文分 8 组并显示提示和「重试」，切回成功后点重试提示消失、重新归并。真实模型归并：未运行。用户在浏览器里看：未运行（等用户）。
- 偏差：无功能偏差。`resolve` 返回完整映射（不只请求的名字），页面统计「没归并」时按当前池子里的名字算。

## D 表格横向滚动、工作台对话样式与 Session 一致

- 依据：用户（2026-10-31）：对话里的 Markdown 表格在窄栏里经常折得很难看，要 ChatGPT / Claude 那样的响应式表格；工作台（投递段、后续段）的对话现在像微信 / WhatsApp 的气泡，要和 Session 对话一个样子。
- 状态：**已施工，等用户在浏览器里看**（2026-10-31）。

### 现状（无头 Chromium + 虚构数据截图看到的）

- 所有 Markdown 都走同一个组件 `chat/Markdown.tsx`（Session 对话、工作台两段、过程块里的说明、复盘、报告）。表格外面已有 `.mdtable` 横向滚动外框，但 `.md { overflow-wrap: anywhere }` 让每一列的最小宽度变成一个字，表格永远「放得下」、从不滚动，9 列的表在 460px 宽的消息列里被挤成一字一行，网址按字母断开。
- 工作台和 Session 用的是同一套 `MessageList` / `ProcessBlock` / `Markdown` / `Composer`，版式本来一样；看起来像微信，是因为投递段几乎每轮都以 `ask_user` 结尾，提问渲染成填色的黄色圆角框 `.askblock`，和右边的用户气泡一左一右交替出现。

### 目标与可观察行为

1. 表格：外框贴着表格宽度，最宽是消息列；列宽按内容自动分配、每列至少约 6 个字宽，不挤成一字一行；装不下时只在表格自己的外框里横向滚动，页面不出现横向滚动条。长网址在单元格里可以断开。浅色、深色和拖拽后的各种栏宽下都一样（只用现有颜色变量）。
2. 工作台对话：Agent 的提问和普通回复同一种排版（不再是填色框），只用左边一条细的 warn 色竖线 + 一行「需要你回复」小标题标出来；Session 页的提问同样变化（两边共用一个组件，保持一致）。阶段头部、「已投递 · 后续」分隔线、折起来的只读投递段、右栏不动。

### 要改的文件

- `frontend/src/styles.css`：`.mdtable`、`.md table / th / td`、`.askblock`。不改 JSX，不加依赖，不碰后端。

### 怎么确认能用

- `frontend/` 里 `npm run build` 退出码 0。
- 无头 Chromium + 草稿目录 mock（虚构消息：9 列宽表、4 列中表、2 列窄表；Session、工作台投递段、工作台后续段）拍前后对照：默认栏宽和拖宽两栏后（消息列约 460px），浅色和深色。
- 用户在浏览器里看真实的工作台和 Session。

### 不做

- 不换 Markdown 库、不加表格组件或滚动阴影；不改工作台的数据、阶段头部、分隔线、右栏。
- 不改用户消息气泡（Session 和工作台一直是同一个靠右浅色气泡，和 ChatGPT 一致）。
- 不为这一步写测试。

### 施工记录（D，2026-10-31）

- 表格（`styles.css`）：`.mdtable` 改为 `width: fit-content; max-width: 100%; overflow-x: auto`，外框 1px `--grid` 细线、8px 圆角；`table` 用 `border-collapse: separate`（圆角能裁住表头底色），`overflow-wrap: break-word; word-break: normal` 覆盖 `.md` 的 `anywhere`；`th / td` `min-width: 6em`、`padding: 6px 12px`，只画行线和列线、外圈由外框画；单元格里的链接和行内代码保留 `overflow-wrap: anywhere`，长网址不把一列撑开。
- 提问块（`styles.css`）：`.askblock` 去掉填色背景、圆角和外框，只留左边 2px `--warn` 竖线和 12px 缩进；小标题「需要你回复」不变。JSX 没改。
- 验证：`npm run build` 退出码 0。无头 Chromium（Playwright 自带 headless shell，草稿目录 `mock-d.mjs` / `shoot-d.mjs`，虚构数据）前后各 10 张。量到：之前 9 列表在 680 / 460px 消息列里都「刚好放下」（`scrollWidth` = 外框宽），最窄列 38–42px；之后 9 列表 `scrollWidth` 796px、外框 678 / 458px（在外框里横向滚动），每列至少 84px；2 列窄表外框 167px、不拉满、不滚动；4 列中表在 458px 里放得下、不滚动。工作台投递段和后续段的提问不再是黄色框，和 Session 一样是正文排版。用户在浏览器里看：未运行（等用户）。
- 偏差：Session 页的提问也跟着变成细线样式（同一个组件；分开处理反而不一致）。

## E 工作台右栏：进度与报告分层折叠

- 依据：用户（2026-10-31）：右栏「进度」和填写报告「现在是 plan/report 的形式，能不能拆分层次折叠的方式处理」。
- 状态：**已施工，等用户在浏览器里看**（2026-10-31）。
- 对应 Master：[ui.md](../../system-design/ui.md) 工作台右栏（信息不增不减，只改层次）；进度的内容见 [C019](C019-application-state.md) 第 6 节。

### 目标与可观察行为

1. 右栏各块（要你回答、上传位置、轮次、简历排名、进度、交标签页、填写报告、用量、事件）用同一种折叠头：箭头 + 标题 + 一行状态 / 计数（折起来也看得到要紧的数）。状态说明和「确认提交」不折。
2. 默认展开：要你回答、上传位置、轮次、进度（有没做完的）、报告里的「未解决」；做完的、参考性的（简历排名、交标签页、用量、事件、决定和站点规律）默认折起。用户点过的开 / 合用 localStorage 记住（每块一个键，读写包 try/catch）；数据决定默认值的子层（字段区域、报告小节）不记。
3. 进度：第一行「当前阶段」；计划是步骤列表，状态用小圆点 / 勾表示（进行中高亮、完成变淡、卡住标红），不再写「[进行中]」前缀；字段按区域成第二层折叠（区域名 + 好了几个 / 共几个，要问你的单独标），每行一个状态小标记 + 标签 + 说明（一行截断，点一下看全文）；「决定和站点规律」第二层，默认折起。
4. 填写报告：按报告自己的 `## ` 标题拆成第二层折叠（字段 / 附件 / 未解决 / 守卫记录，后端 `FillReportWriter` 的格式），头部显示行数或「无」；`# ` 标题行变成一行淡色说明。没有 `## ` 标题时整份照旧渲染。「查看原文」不再到处断行：不换行、横向滚动。
5. 不改后端、不加依赖、不写测试。改 `frontend/src/pages/JobPage.tsx`、`frontend/src/styles.css`。

### 怎么确认能用

- `npm run build` 退出码 0；无头 Chromium + 草稿目录 mock（虚构的申请状态和报告）拍前后、浅深、右栏窄 / 宽。

### 施工记录（E，2026-10-31）

- `JobPage.tsx`：新增本文件内的 `Fold`（折叠头按钮 `.foldhead`：`chev` 箭头 + 标题 + `.foldmeta` 一行状态；`level 2` 是块内第二层；`remember` 给了时开合记在 `jobapply.jobPanel.fold.<名字>`，读写包 try/catch）。右栏各块包进 `Fold`：要你回答（默认开，meta「N 个 · 必填没答 N」）、上传位置（开，「N 个 · 已选 k」）、轮次（开，记）、简历排名（合，记，meta 拟用简历 + 时间）、进度（有没做完的字段 / 步骤时开，记）、把标签页交给 Agent（合，记）、填写报告（停在提交前时开，meta 草稿 / 定稿；不记）、用量（合，记，meta 三个数）、事件（合，记，meta「N 条 · 最近 MM-DD HH:mm」）。状态说明和「确认提交」不折。
- 进度：「当前阶段」一块浅底标题行；「计划 k/N」步骤列表用 `.psmark` 圆点（完成：灰底勾、文字变淡；进行中：蓝色实心点、加粗；卡住：红点 + 红字 + `卡住` chip；待做：空心圈），点之间一条细竖线；状态文字放在点的 `aria-label` / `title`。「字段 k/N」一行带图例，区域是第二层折叠（meta「k/N · 要问你 n」，有没做完的默认开），字段行 = `FieldMark`（已核对绿勾、已填灰勾、待填空心圈、要问你黄点 + `要问你` chip、跳过一道横线）+ 标签 + 说明（`FieldNote`，一行截断，点一下展开全文）。「决定和站点规律」第二层，默认合、记住。
- 报告：`splitReport` 按 `## ` 拆节（`# ` 那行变成一行淡色说明），每节第二层折叠，meta 是表格行数（减表头两行）或列表条数（「- 无」算 0，显示「无」）；「字段」「未解决」有内容时默认开，附件、守卫记录、空节默认合。没有 `## ` 时整份照旧渲染。工具按钮改 `btn-xs`，「表格视图」改叫「分节视图」。
- `styles.css`：去掉 `.sidesec`、`.progress p`、`ul.checklist`（只在这里用），加 `.fold / .foldhead / .foldmeta / .foldbody / .stagehead / .subhead / ol.plansteps / .psmark / ul.fieldrows / .frmark / .frnote / ul.noterows`，只用现有颜色变量（深色跟着变量走）。`pre.report` 改为 `white-space: pre`，不再 `overflow-wrap: anywhere`，原文横向滚动。
- 验证：`npm run build` 退出码 0。无头 Chromium + 草稿目录 `mock-e.mjs` / `shoot-e.mjs`（虚构申请状态：7 步四种状态、4 个区域 14 个字段含 2 个要问你、3 条决定；虚构报告：字段 / 附件 / 未解决 / 守卫记录四节，含 7 列表格）拍前后：右栏 340 / 540px，浅色和深色，另拍全部展开和原文模式。量到原文 `pre` 在 340 栏里 `clientWidth` 305、`scrollWidth` 1064（横向滚动，不再断行）。用户在浏览器里看：未运行（等用户）。
- 偏差：「轮次」「简历排名」「交标签页」「用量」「事件」也换成同一折叠头（计划第 1 条已列，非额外）；深色截图是在同一无头 profile 里接着拍的，记住的开合沿用了浅色那轮全部展开的状态，正好看到「记住开合」生效。
