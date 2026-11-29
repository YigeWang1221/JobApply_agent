# 架构可视化套件

用一组本地 HTML 页面展示 JobApply 的系统架构，用于讲解和定位问题。计划与维护约定见 `docs/dev-plans/system-structure-html.md`。

## 怎么打开

每一页都是一个独立的 `.html` 文件，样式和脚本都写在文件里：双击就能打开，单独发给别人也能看。不需要服务器，不依赖网络。右上角按钮切换主题：跟随系统 / 浅色 / 深色。

## 文件

| 文件 | 内容 |
| --- | --- |
| `index.html` | 总览：进程、外部依赖、通信方式。也是共用样式和脚本的**母本** |
| `backend_layers.html` 等 | 其余页面，清单见共用脚本里的 `PAGES` |

## 每页的结构

每页的 `<style>` 和 `<script>` 都分成标好的几段：

- `<style>` 全部是 `/* ==== SUITE SHARED BEGIN ==== */` … `/* ==== SUITE SHARED END ==== */`：颜色变量（含暗色）、导航、tabs、左图右详情、图例、卡片、表格、徽章、演进卡、问题卡。
- `<script>` 前半段是 SUITE SHARED：页面清单 `PAGES` 与顶部导航、tabs 与 hash 深链、按数据画 SVG、悬停高亮上下游、点击出详情、←/→ 巡检、复位、主题。
- `<script>` 后半段是 `/* ==== PAGE DATA BEGIN ==== */` … `/* ==== PAGE DATA END ==== */`：本页的 `NODES`、`EDGES`、`INFO`、`TOUR` 和 `Suite.diagram(...)` 调用。

SHARED 段在所有页面里**逐字相同**，页内不改。页面里不另写样式和内联样式（只允许 `style="--fc:..."` 这类变量）。

## 加一个页面

1. 新建 `xxx.html`，从 `index.html` 原样复制整个 `<style>`，以及 `<script>` 里 SUITE SHARED BEGIN 到 END 的整段。
2. 只改 HTML 正文（`data-page`、标题、tabs、表格等）和 PAGE DATA 段。
3. 页面清单 `PAGES` 在 SHARED 段里。要新增或改名页面时，在 `index.html` 里改，然后把新的 SHARED 段同步到**所有**页面（两个 SHARED 段都可以整段替换），保证每页导航一致。改共用样式或脚本也照这样做。
4. 页面里出现的代码路径都要在仓库里真实存在；写完用 `grep` 或 `ls` 抽查。

### 页面模板

```html
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>JobApply 页面名</title>
<style>
/* ==== SUITE SHARED BEGIN ==== */
/* （从 index.html 原样复制） */
/* ==== SUITE SHARED END ==== */
</style>
</head>
<body>
<nav class="suite-nav" data-page="页面文件名.html"></nav>
<main class="wrap">
  <header class="page-head">
    <h1>页面标题</h1>
    <p class="sub">两三句话说清这页讲什么。</p>
  </header>

  <nav class="tabs">
    <a data-tab="diagram">交互图</a>
    <a data-tab="list">清单</a>
  </nav>

  <section class="tab-panel" id="tab-diagram">
    <div class="legend">
      <span class="tone-forest"><i></i>某类节点</span>
      <span><i class="line"></i>调用</span>
      <span><i class="line dashed"></i>推送</span>
    </div>
    <div class="split">
      <div class="diagram-box">
        <div class="toolbar"><span>悬停看上下游链路，点击看详情</span>
          <button class="btn" type="button" data-reset="map">复位</button></div>
        <svg id="map" aria-label="图的说明"></svg>
      </div>
      <aside class="detail" id="detail" aria-live="polite"></aside>
    </div>
  </section>

  <section class="tab-panel" id="tab-list">
    <div class="table-wrap"><table class="data-table">...</table></div>
  </section>
</main>
<script>
/* ==== SUITE SHARED BEGIN ==== */
/* （从 index.html 原样复制） */
/* ==== SUITE SHARED END ==== */

/* ==== PAGE DATA BEGIN ==== */
var NODES = [ /* 见下 */ ];
var EDGES = [ /* 见下 */ ];
var INFO  = { /* 见下 */ };
var TOUR  = [ /* 节点 id 顺序 */ ];
Suite.diagram({ svg: "map", panel: "detail", width: 1200, height: 680,
                nodes: NODES, edges: EDGES, info: INFO, tour: TOUR, start: "某个节点id" });
/* ==== PAGE DATA END ==== */
</script>
</body>
</html>
```

约定：

- `<script>` 放在 `</body>` 前，SHARED 段在前、PAGE DATA 段在后（共用脚本加载时就会生成导航、初始化 tabs）。
- tab 链接 `<a data-tab="x">` 对应 `<section class="tab-panel" id="tab-x">`。地址 `#x` 打开对应 tab，`#x/节点id` 还会选中该节点（点击节点时地址自动更新，可直接复制分享）。
- 共用脚本监听 `hashchange`：在同一页里改地址栏的 hash，或点页内 `<a href="#x">` / `<a href="#x/节点id">`，都会切 tab 并选中节点（优先在当前可见的图里找）。页面里不需要再自己写 `hashchange` 处理。
- 一页可以有多张图：每张图一个 `<svg id>` + 一个 `<aside class="detail" id>`，各调一次 `Suite.diagram`。←/→ 作用于当前可见的那张图。
- 没有图的页面（例如只有表格和卡片）不调 `Suite.diagram`，导航、tabs、主题照常可用。

## 数据格式

### NODES

```js
{ id: "be", x: 650, y: 186, w: 220, h: 124,      // 坐标是 viewBox 里的像素；w/h 省略时为 190 × 100
  title: "Spring Boot 后端",                      // 卡片标题（也是无障碍名称）
  sub: "127.0.0.1",                               // 可选，标题下一行小字
  tone: "forest",                                 // forest | slate | ochre | ink | muted | risk，决定顶部色条和标签颜色
  chips: ["Java 25", "api"] }                     // 可选，2–3 个短标签，放不下自动换行
```

### EDGES

```js
{ from: "fe", to: "be",            // 方向决定上下游高亮
  label: "REST /api/*",            // 可选，协议或动作，写短
  dashed: true,                    // 可选，虚线：推送、启动、异步
  both: true,                      // 可选，两端都有箭头
  offset: -18,                     // 可选，两节点间有多条线时整体平移，避免重叠
  fromSide: "bottom", toSide: "right",   // 可选，left | right | top | bottom；省略时按相对位置自动选
  fromShift: -18, toShift: 0,      // 可选，沿边平移出发点 / 到达点
  d: "M.. C..", lx: 0, ly: 0 }     // 可选，手写路径和标签位置，自动走线不合适时用
```

连线引用了不存在的节点会直接抛错（控制台可见），不会悄悄少画一条。

### INFO

键是节点 id（也可以是不在图上的 id，只用于巡检）。字段都可省；值是 HTML 片段，可用 `<code>`、`<span class="path">`。

这些字段按 HTML 原样插进面板，不做转义：正文里要显示字面的尖括号（如 `jobs/<id>/job.md`、`List<String>`）必须写成 `&lt;` `&gt;`，否则会被浏览器当成标签吞掉；`&` 写成 `&amp;`。

```js
be: {
  kicker: "本机进程",                     // 面板顶部小字
  tone: "forest",                         // 可选，默认取节点的 tone
  title: "Spring Boot 后端",              // 可选，默认取节点 title
  paths: ["backend/src/main/java/..."],   // 代码路径，以当前代码为准
  one: "一句话职责",
  io: [["输入", "..."], ["输出", "..."]],
  points: ["要点 1", "要点 2"],
  verify: ["怎么验证 / 出问题去哪看"]
}
```

面板底部的上一个 / 下一个按 `TOUR` 的顺序；`TOUR` 省略时按 `NODES` 的顺序。`start` 是默认选中的节点，复位按钮回到它。

## 其它可用组件（只写 HTML，不需要 JS）

- `section-card`：普通卡片；`a.section-card.tone-x` 放进 `card-grid` 做链接卡片。
- `data-table`：表格放在 `table-wrap` 里；行加 `highlight-row`（重点）或 `fail-row`（出错 / 分歧）。
- `badge done | open | deferred | risk`：任务状态，与 `dev-tree.md` 的状态对应。
- `roadmap-card`：`<div class="section-card roadmap-card"><div class="head">标题</div><div class="tried"><b>试过</b>…</div><div class="broke"><b>坏在哪</b>…</div><div class="solved"><b>怎么解决</b>…</div></div>`。
- `fault-card`：`<div class="section-card fault-card"><h3>标题</h3><dl><dt>现象</dt><dd>…</dd><dt>根因</dt><dd>…</dd><dt>修正</dt><dd>…</dd></dl></div>`。
- 代码路径：`<span class="path">backend/...</span>`。

## 写作规范

只写中文；不写 commit SHA，不用 emoji，措辞平实；一段话说一件事，细节放进详情面板而不是堆在页面上。不得出现个人数据、密钥或 `storage/` 里的真实内容（见 `dev-limit.md`）。
