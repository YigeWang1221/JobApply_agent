import { useEffect, useState, useSyncExternalStore } from "react";

// 主区域显示什么，记在 location.hash 里（不加路由库）：刷新、前进后退都能回到同一页
export type Route =
  // Project / Dashboard 合并视图（C030 IA）：project 是下拉框选中的那个；不带时页面自己选。
  // 旧的 #/project/<id> 链接也落到这里
  | { kind: "global"; project?: string }
  | { kind: "session"; id: string }
  | { kind: "job"; id: string }
  | { kind: "settings"; tab: SettingsTab };

// 设置浮窗（P-004）的分类：通用、模型、Web Search（T05）、资料、用量（P-002，#/settings/usage）。#/settings 不带分类时落到「模型」
export type SettingsTab = "general" | "models" | "search" | "profile" | "usage";

const SETTINGS_TABS: SettingsTab[] = ["general", "models", "search", "profile", "usage"];

export function parseRoute(hash: string): Route {
  const [kind, raw] = hash.replace(/^#\/?/, "").split("/");
  const id = raw ? decodeURIComponent(raw) : "";
  switch (kind) {
    case "session":
    case "job":
      return id ? { kind, id } : { kind: "global" };
    case "settings":
      return { kind: "settings", tab: (SETTINGS_TABS as string[]).includes(id) ? (id as SettingsTab) : "models" };
    case "project":
    case "global":
      return id ? { kind: "global", project: id } : { kind: "global" };
    default:
      return { kind: "global" };
  }
}

export function href(route: Route): string {
  switch (route.kind) {
    case "global":
      return route.project ? `#/global/${encodeURIComponent(route.project)}` : "#/global";
    case "settings":
      return `#/settings/${route.tab}`;
    default:
      return `#/${route.kind}/${encodeURIComponent(route.id)}`;
  }
}

export function go(route: Route) {
  window.location.hash = href(route);
}

// 换页但不压返回栈、也不加浏览器历史（Dashboard 下拉框换 Project 时用）：把栈顶改成新地址
export function replaceRoute(route: Route) {
  const next = href(route);
  stack[stack.length - 1] = next;
  window.location.replace(next);
}

// 这次打开窗口里 Dashboard 最后选的 Project（只在内存里，不存本机）：侧栏「Dashboard」带着它回去，
// 点进别的 Project / Session / 工作台再回来还是它；窗口重新加载后从「最近有 Session 活动的」开始
let dashboardProject: string | undefined;

export function lastDashboardProject(): string | undefined {
  return dashboardProject;
}

export function rememberDashboardProject(id: string | undefined) {
  dashboardProject = id;
}

export function useRoute(): Route {
  const [route, setRoute] = useState(() => parseRoute(window.location.hash));
  useEffect(() => {
    const onChange = () => setRoute(parseRoute(window.location.hash));
    window.addEventListener("hashchange", onChange);
    return () => window.removeEventListener("hashchange", onChange);
  }, []);
  return route;
}

// App 里的「返回」（C017-fix-back-navigation）：自己记一份页面栈，只放在内存里——
// 窗口每次加载（启动、重启后端、⌘R）都是新的 JS，栈自然是空的；不用 history.length，也不碰 WKWebView 自己的前进后退列表
const MAX_STACK = 50;
const stack: string[] = [href(parseRoute(window.location.hash))];
const listeners = new Set<() => void>();

// 进入的页和栈顶不同才压栈；返回时先弹栈再跳，所以返回不会再压一条（不会 A→B→返回→A→返回 来回跳）
window.addEventListener("hashchange", () => {
  const current = href(parseRoute(window.location.hash));
  if (stack[stack.length - 1] !== current) {
    stack.push(current);
    if (stack.length > MAX_STACK) {
      stack.shift();
    }
  }
  listeners.forEach((l) => l());
});

// 页面还在不在（App 按侧栏已读到的列表给）。没给时都当还在
type Exists = (route: Route) => boolean | Promise<boolean>;
let exists: Exists = () => true;

export function setRouteExists(check: Exists) {
  exists = check;
}

// 侧栏列表刷新后，把已删掉的页从栈里去掉（当前页不动），按钮该置灰就置灰
export function pruneStack(gone: (route: Route) => boolean) {
  const kept = [...stack.slice(0, -1).filter((h) => !gone(parseRoute(h))), stack[stack.length - 1]];
  // 去掉一页后前后两条可能相同，合成一条
  const next = kept.filter((h, i) => i === 0 || kept[i - 1] !== h);
  if (next.length !== stack.length) {
    stack.splice(0, stack.length, ...next);
    listeners.forEach((l) => l());
  }
}

let backing = false;

// 返回：一直弹到一页还在的；都没了就回全局
export async function back() {
  if (stack.length < 2 || backing) {
    return;
  }
  backing = true;
  try {
    stack.pop();
    while (stack.length > 0 && !(await exists(parseRoute(stack[stack.length - 1])))) {
      stack.pop();
    }
    if (stack.length === 0) {
      stack.push(href({ kind: "global" }));
    }
    listeners.forEach((l) => l());
    // replace：不往浏览器历史里再加一条
    window.location.replace(stack[stack.length - 1]);
  } finally {
    backing = false;
  }
}

// ---- 设置浮窗（P-004）：设置仍是 #/settings/<分类> 路由（深链、刷新照常），但画成盖在原页面上的模态框 ----

// 打开设置前最后看的那一页（不含设置本身）：浮窗下面继续渲染它，关掉时回到它。直接打开深链时没有，背景用 Dashboard
let pageBehind: Route | null = null;

function rememberPage(route: Route) {
  if (route.kind !== "settings") {
    pageBehind = route;
  }
}

rememberPage(parseRoute(window.location.hash));
window.addEventListener("hashchange", () => rememberPage(parseRoute(window.location.hash)));

/** 设置浮窗下面显示的页面。 */
export function pageBehindSettings(): Route {
  return pageBehind ?? { kind: "global" };
}

/** 打开设置（侧栏入口）；浮窗已开着时只换分类，不再压一层返回栈。 */
export function openSettings(tab: SettingsTab) {
  if (parseRoute(window.location.hash).kind === "settings") {
    replaceRoute({ kind: "settings", tab });
  } else {
    go({ kind: "settings", tab });
  }
}

/** 关掉设置浮窗：把栈顶连续的设置页弹掉，回到打开前那一页（replace，不在浏览器历史里多加一条）。 */
export function closeSettings() {
  while (stack.length > 0 && parseRoute(stack[stack.length - 1]).kind === "settings") {
    stack.pop();
  }
  const target = href(pageBehindSettings());
  if (stack[stack.length - 1] !== target) {
    stack.push(target);
  }
  listeners.forEach((l) => l());
  window.location.replace(target);
}

export function useCanGoBack(): boolean {
  return useSyncExternalStore(
    (l) => { listeners.add(l); return () => listeners.delete(l); },
    () => stack.length > 1,
  );
}
