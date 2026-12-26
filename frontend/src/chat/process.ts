import type { Activity, ChatMessage, ProcessStep, SentAttachment, StepStatus } from "../api";
import { plural, t, type Text } from "../i18n";
import type { IconName } from "./icons";

// 把后端的消息流整理成「一轮」：用户的一句话 + Agent 为它做的事。Agent 写的每一段文字都常显；相邻的思考和工具调用
// 合成一个可折叠的过程块（C006-fix-final-reply，Claude.ai / deep-agents-ui 的做法）。运行的结束说明是这一轮末尾的状态行；
// 申请线程的回报不显示（2026-11-07 用户改动：状态看侧栏圆点），但仍在那里断开一轮，前后的消息不合并。
// 过程只读后端的 steps（P-003 D 起旧的 tools 摘要已删）。思考只在 steps 里真的有时出现

export interface Step extends Omit<ProcessStep, "status"> {
  status: StepStatus | "unknown";
}

// text：Agent 的一段话；ask：ask_user 的原话；steps：折叠的过程；status：系统写的结束说明
export type Block =
  | { kind: "text" | "ask" | "status"; text: string }
  | { kind: "steps"; steps: Step[] };

export interface Turn {
  key: string;
  user: { text: string; at: string | null; attachments: SentAttachment[] } | null;
  blocks: Block[];
  steps: Step[];
  // 这一轮 Agent 写的全部文字（复制用）和最后一条消息的时间
  text: string;
  at: string | null;
  // P-002：上下文压缩断点（不是一轮对话，是一条分隔条）；summary 是发给模型的摘要
  compaction?: { summary: string; at: string | null };
}

type AssistantMessage = Extract<ChatMessage, { role: "assistant" }>;

export function toTurns(messages: ChatMessage[], running: boolean): Turn[] {
  const turns: Turn[] = [];
  let group: { user: Turn["user"]; items: AssistantMessage[] } | null = null;
  const flush = (live: boolean) => {
    if (group) {
      turns.push(build(group.user, group.items, turns.length, live));
    }
    group = null;
  };
  for (const message of messages) {
    if (message.role === "user") {
      flush(false);
      group = { user: { text: message.text, at: message.at, attachments: message.attachments ?? [] }, items: [] };
    } else if (message.kind === "compaction") {
      // 压缩断点：前后的消息分属两段，中间是一条分隔条
      flush(false);
      turns.push({
        key: `compaction-${turns.length}-${message.at ?? ""}`, user: null, blocks: [], steps: [], text: "",
        at: message.at, compaction: { summary: message.text ?? "", at: message.at },
      });
    } else if (message.kind === "report") {
      // 回报只留给 Session 的 Agent 当上下文，界面不显示；它前后的消息仍分属两轮
      flush(false);
    } else {
      group ??= { user: null, items: [] };
      group.items.push(message);
    }
  }
  flush(running);
  return turns;
}

function build(user: Turn["user"], items: AssistantMessage[], index: number, live: boolean): Turn {
  const blocks: Block[] = [];
  const steps: Step[] = [];
  const texts: string[] = [];
  const addSteps = (list: Step[]) => {
    if (list.length === 0) return;
    steps.push(...list);
    const prev = blocks[blocks.length - 1];
    if (prev?.kind === "steps") {
      prev.steps.push(...list);
    } else {
      blocks.push({ kind: "steps", steps: [...list] });
    }
  };
  for (const m of items) {
    const text = m.text?.trim() ?? "";
    if (m.kind === "status") {
      if (text) blocks.push({ kind: "status", text });
      continue;
    }
    const all = stepsOf(m, live);
    // 思考在这条消息的文字之前，工具调用在之后
    addSteps(all.filter((s) => s.kind === "thinking"));
    if (text) {
      texts.push(text);
      blocks.push(...textBlocks(text, all));
    }
    addSteps(all.filter((s) => s.kind !== "thinking"));
  }
  const last = items[items.length - 1];
  return {
    key: `${index}-${user?.at ?? ""}`,
    user,
    blocks,
    steps,
    text: texts.join("\n\n"),
    at: last?.at ?? null,
  };
}

// 一条消息的文字：调了 ask_user 时，末尾的原话单独标成提问；拿不到原话时整段就是提问
function textBlocks(text: string, steps: Step[]): Block[] {
  const askStep = steps.find((s) => s.name === "ask_user");
  if (!askStep) {
    return [{ kind: "text", text }];
  }
  const ask = typeof askStep.args?.message === "string" ? askStep.args.message.trim() : null;
  if (ask && text.endsWith(ask)) {
    const lead = text.slice(0, -ask.length).trim();
    return lead ? [{ kind: "text", text: lead }, { kind: "ask", text: ask }] : [{ kind: "ask", text: ask }];
  }
  return [{ kind: "ask", text }];
}

// 状态由后端给（工具结果产生时定下，没有状态的旧记录已由迁移补上）；没有时按还在不在跑算
function stepsOf(message: AssistantMessage, live: boolean): Step[] {
  return (message.steps ?? [])
    .filter((s) => s.kind === "tool" || s.text?.trim())
    .map((s) => {
      // App 中途退出可能只留下动作请求。已结束的对话里，缺失的回执无法证明是否执行。
      if (!live && isVisualTool(s.name) && s.result == null) {
        return { ...s, status: "unknown", result: t("结果未知，恢复后需重新观察。", "Result unknown. Look at the screen again after resuming.") };
      }
      return { ...s, status: s.status ?? (live ? "running" : "done") };
    });
}

// ---- 说明文字 ----

export function isVisualTool(name: Step["name"]) {
  return name === "desktop" || name === "computer_use";
}

// 工具动作的说法：en 给已经列出的步骤，now 给英文的「正在做」（中文两处同一个说法，前面加「正在」）
interface Action extends Text {
  now: string;
}

const BROWSER_ACTION: Record<string, Action> = {
  browser_click: { zh: "点击", en: "Click", now: "Clicking" },
  browser_type: { zh: "输入", en: "Type", now: "Typing" },
  browser_fill_form: { zh: "填表", en: "Fill form", now: "Filling the form" },
  browser_select_option: { zh: "选择", en: "Select", now: "Selecting" },
  browser_snapshot: { zh: "看页面", en: "View page", now: "Viewing the page" },
  browser_find: { zh: "查找", en: "Find", now: "Finding" },
  browser_press_key: { zh: "按键", en: "Press key", now: "Pressing a key" },
  browser_wait_for: { zh: "等待", en: "Wait", now: "Waiting" },
  browser_tabs: { zh: "切换标签页", en: "Switch tab", now: "Switching tabs" },
  browser_file_upload: { zh: "上传文件", en: "Upload file", now: "Uploading a file" },
  browser_handle_dialog: { zh: "处理弹窗", en: "Handle dialog", now: "Handling a dialog" },
};

const VISUAL_ACTION: Record<string, Action> = {
  open: { zh: "打开应用", en: "Open app", now: "Opening an app" },
  observe: { zh: "查看画面", en: "View screen", now: "Viewing the screen" },
  click: { zh: "点击", en: "Click", now: "Clicking" },
  double_click: { zh: "双击", en: "Double-click", now: "Double-clicking" },
  move: { zh: "移动鼠标", en: "Move pointer", now: "Moving the pointer" },
  drag: { zh: "拖拽", en: "Drag", now: "Dragging" },
  scroll: { zh: "滚动", en: "Scroll", now: "Scrolling" },
  type: { zh: "输入文字", en: "Type text", now: "Typing text" },
  key: { zh: "按键", en: "Press key", now: "Pressing a key" },
};

const OTHER: Record<string, [IconName, Action]> = {
  add_lead: ["lead", { zh: "加入候选池", en: "Add to lead pool", now: "Adding to lead pool" }],
  update_lead: ["lead", { zh: "更新候选", en: "Update lead", now: "Updating lead" }],
  list_jobs: ["lead", { zh: "查看候选池", en: "View lead pool", now: "Viewing lead pool" }],
  start_application: ["lead", { zh: "开始申请", en: "Start application", now: "Starting application" }],
  list_resumes: ["lead", { zh: "查看简历", en: "List resumes", now: "Listing resumes" }],
  read_resume: ["lead", { zh: "读简历", en: "Read resume", now: "Reading resume" }],
  choose_resume: ["lead", { zh: "记下简历排名", en: "Save resume ranking", now: "Saving resume ranking" }],
  mark_submitted: ["lead", { zh: "记为已投递", en: "Mark as applied", now: "Marking as applied" }],
  record_status: ["lead", { zh: "记下投递进展", en: "Record progress", now: "Recording progress" }],
  read_skill: ["skill", { zh: "读 skill", en: "Read skill", now: "Reading skill" }],
  run_skill_script: ["skill", { zh: "运行 skill 脚本", en: "Run skill script", now: "Running skill script" }],
  delegate: ["tool", { zh: "交给子任务", en: "Hand to subtask", now: "Handing to a subtask" }],
  ask_user: ["ask", { zh: "问你", en: "Ask you", now: "Asking you" }],
  update_plan: ["tool", { zh: "更新计划", en: "Update plan", now: "Updating plan" }],
  update_state: ["tool", { zh: "更新申请状态", en: "Update application state", now: "Updating application state" }],
  save_draft: ["tool", { zh: "保存草稿", en: "Save draft", now: "Saving draft" }],
  finish: ["tool", { zh: "停在提交前", en: "Stop before submitting", now: "Stopping before submitting" }],
};

export function urlOf(step: { name?: string | null; summary?: string | null; args?: Record<string, unknown> | null }) {
  const url = typeof step.args?.url === "string" ? step.args.url : step.summary ?? "";
  return /^https?:\/\//.test(url) ? url : null;
}

export function shortUrl(url: string): string {
  try {
    const u = new URL(url);
    const path = u.pathname === "/" ? "" : u.pathname;
    const text = u.host.replace(/^www\./, "") + path;
    return text.length > 48 ? `${text.slice(0, 47)}…` : text;
  } catch {
    return url;
  }
}

// 一个工具调用的图标和一句动作说明（「搜索：…」「读取：…」）；now：正在做，只影响英文的动词形式
export function describeTool(step: { name?: string | null; summary?: string | null; args?: Record<string, unknown> | null },
  now = false): { icon: IconName; label: string } {
  const name = step.name ?? "";
  const summary = step.summary?.trim() ?? "";
  const url = urlOf(step);
  const verb = (action: Action) => t(action.zh, now ? action.now : action.en);
  if (name === "web_search") {
    const query = typeof step.args?.query === "string" ? step.args.query : summary;
    return { icon: "search", label: t(`搜索：${query}`, `Search: ${query}`) };
  }
  if (name === "web_fetch") {
    const page = url ? shortUrl(url) : summary;
    return { icon: "web", label: t(`读取：${page}`, `Read: ${page}`) };
  }
  if (name === "browser_navigate") {
    const page = url ? shortUrl(url) : summary;
    return { icon: "browser", label: t(`在 Chrome 打开：${page}`, `Open in Chrome: ${page}`) };
  }
  if (isVisualTool(name)) {
    const action = typeof step.args?.action === "string" ? step.args.action : summary;
    const label = verb(VISUAL_ACTION[action] ?? { zh: "操作", en: "Action", now: "Working" });
    return name === "desktop"
      ? { icon: "monitor", label: t(`在本机${label}`, `Desktop: ${label}`) }
      : { icon: "browser", label: t(`在 Chrome 里${label}`, `${label} in Chrome`) };
  }
  if (name.startsWith("browser_")) {
    const known = BROWSER_ACTION[name];
    const action = known ? verb(known) : name.replace("browser_", "");
    const label = t(`浏览器${action}`, `${action} in browser`);
    return { icon: "browser", label: summary ? label + t("：", ": ") + summary : label };
  }
  const known = OTHER[name];
  if (known) {
    const label = verb(known[1]);
    return { icon: known[0], label: summary && name !== "ask_user" ? label + t("：", ": ") + summary : label };
  }
  const label = now ? t(name, `Running ${name}`) : name;
  return { icon: "tool", label: summary ? label + t("：", ": ") + summary : label };
}

// 运行中的那一行：「正在思考」「正在搜索「…」」「正在 Chrome 里读 …」
export function activityText(activity: Activity | null): string {
  if (!activity || activity.kind === "thinking" || !activity.name) {
    return t("正在思考", "Thinking");
  }
  const step = { name: activity.name, summary: activity.summary ?? "" };
  const { label } = describeTool(step, true);
  if (isVisualTool(activity.name)) {
    return t(`正${label}`, label);
  }
  const url = urlOf(step);
  const page = url ? shortUrl(url) : activity.summary ?? t("网页", "a page");
  switch (activity.name) {
    case "web_search":
      return t(`正在搜索「${activity.summary ?? ""}」`, `Searching “${activity.summary ?? ""}”`);
    case "web_fetch":
      return t(`正在读 ${page}`, `Reading ${page}`);
    case "browser_navigate":
      return t(`正在 Chrome 里读 ${page}`, `Reading ${page} in Chrome`);
    default:
      return t(`正在${label}`, label);
  }
}

// 没有 activity 时：取最后一轮里还没有结果的工具；都有结果就是在想下一步
export function fallbackActivity(turn: Turn | undefined): Activity | null {
  const pending = turn?.steps.filter((s) => s.kind === "tool" && s.status === "running").pop();
  return pending ? { kind: "tool", name: pending.name, summary: pending.summary, since: pending.startedAt } : null;
}

// 一个过程块折叠时的标题：「搜索了 3 次，读了 2 个页面，加了 1 个候选 · 用时 40 秒」
export function summarize(steps: Step[], live: boolean): string {
  const count = (test: (s: Step) => boolean) => steps.filter(test).length;
  const tool = (name: string) => (s: Step) => s.name === name;
  const parts: string[] = [];
  const thinking = count((s) => s.kind === "thinking");
  const searches = count(tool("web_search"));
  const pages = count((s) => s.name === "web_fetch" || s.name === "browser_navigate");
  const added = count(tool("add_lead"));
  const delegated = count(tool("delegate"));
  const updated = count(tool("update_lead"));
  const browser = count((s) => !!s.name?.startsWith("browser_") && s.name !== "browser_navigate");
  const computer = count(tool("computer_use"));
  const desktop = count(tool("desktop"));
  const known = thinking + searches + pages + added + updated + browser + computer + desktop + delegated;
  const other = steps.length - known;
  if (thinking) parts.push(t("思考", "thought"));
  if (searches) parts.push(t(`搜索了 ${searches} 次`, `ran ${plural(searches, "search", "searches")}`));
  if (pages) parts.push(t(`读了 ${pages} 个页面`, `read ${plural(pages, "page")}`));
  if (added) parts.push(t(`加了 ${added} 个候选`, `added ${plural(added, "lead")}`));
  if (updated) parts.push(t(`更新了 ${updated} 个候选`, `updated ${plural(updated, "lead")}`));
  if (delegated) parts.push(t(`交出 ${delegated} 个子任务`, `handed off ${plural(delegated, "subtask")}`));
  if (computer) parts.push(t(`Chrome Computer Use ${computer} 步`, plural(computer, "Chrome Computer Use step")));
  if (browser) parts.push(t(`在浏览器里操作了 ${browser} 步`, plural(browser, "browser step")));
  if (desktop) parts.push(t(`本机操作 ${desktop} 步`, plural(desktop, "desktop control step")));
  if (other) parts.push(t(`${known ? "其他 " : ""}${other} 步`, plural(other, known ? "other step" : "step")));
  const failed = count((s) => s.status === "failed" || s.status === "rejected");
  const unknown = count((s) => s.status === "unknown");
  const joined = parts.join(t("，", ", "));
  let text = t(joined, joined.charAt(0).toUpperCase() + joined.slice(1)) || t("过程", "Process");
  if (failed) text += t(`（${failed} 步没成功）`, ` (${plural(failed, "step")} failed)`);
  if (unknown) text += t(`（${unknown} 步结果未知）`, ` (${plural(unknown, "step")} with unknown result)`);
  if (live) return t(`${text} · 进行中`, `${text} · in progress`);
  const from = steps.find((s) => s.startedAt)?.startedAt ?? null;
  const to = [...steps].reverse().find((s) => s.endedAt)?.endedAt ?? null;
  const took = elapsed(from, to);
  return took ? t(`${text} · 用时 ${took}`, `${text} · took ${took}`) : text;
}

export function elapsed(from: string | null | undefined, to: string | null | undefined | number): string | null {
  if (!from) return null;
  const start = Date.parse(from);
  const end = typeof to === "number" ? to : to ? Date.parse(to) : NaN;
  if (Number.isNaN(start) || Number.isNaN(end) || end < start) return null;
  const seconds = Math.round((end - start) / 1000);
  if (seconds < 60) return t(`${seconds} 秒`, `${seconds}s`);
  const minutes = Math.floor(seconds / 60);
  return minutes < 60 ? t(`${minutes} 分 ${seconds % 60} 秒`, `${minutes}m ${seconds % 60}s`)
    : t(`${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分`, `${Math.floor(minutes / 60)}h ${minutes % 60}m`);
}

// ---- 工具结果的结构化显示 ----

// 本轮读过的网页（web_fetch / browser_navigate），去重
export function sourcesOf(turn: Turn): string[] {
  const urls = turn.steps
    .filter((s) => (s.name === "web_fetch" || s.name === "browser_navigate") && s.status !== "failed"
      && s.status !== "rejected")
    .map(urlOf)
    .filter((u): u is string => !!u);
  return [...new Set(urls)];
}

// web_search 的结果：「1. 标题\n   网址\n   摘要」
export function searchResults(result: string): { title: string; url: string; text: string | null }[] {
  const out: { title: string; url: string; text: string | null }[] = [];
  const lines = result.split("\n");
  for (let i = 0; i < lines.length; i++) {
    const head = /^\s*\d+\.\s+(.+)$/.exec(lines[i]);
    const url = lines[i + 1]?.trim();
    if (head && url && /^https?:\/\//.test(url)) {
      const next = lines[i + 2];
      const text = next && !/^\s*\d+\.\s/.test(next) && next.trim() ? next.trim() : null;
      out.push({ title: head[1].trim(), url, text });
      i += text ? 2 : 1;
    }
  }
  return out;
}

// web_fetch 的结果：第一行是怎么读的，可能有「全文存在 …」，后面是正文；只给前几段
export function fetchPreview(result: string): { head: string; paragraphs: string[]; savedTo: string | null; more: boolean } {
  const [head, ...rest] = result.split("\n");
  let savedTo: string | null = null;
  const body: string[] = [];
  for (const line of rest) {
    const saved = /全文存在\s*(\S+?)。?$/.exec(line);
    if (saved && savedTo === null) {
      savedTo = saved[1];
    } else if (line.trim()) {
      body.push(line.trim());
    }
  }
  return { head, paragraphs: body.slice(0, 6), savedTo, more: body.length > 6 };
}

// add_lead / update_lead：job 编号取自结果（「已放进候选池：id」）或参数 job
export function leadOf(step: Step): { job: string | null; company: string | null; title: string | null; city: string | null } {
  const arg = (key: string) => {
    const value = step.args?.[key];
    if (Array.isArray(value)) return value.join(t("、", ", "));
    return typeof value === "string" && value.trim() ? value.trim() : null;
  };
  const fromResult = step.result ? /(?:候选池：|候选池里了：)([^\s（(。，]+)/.exec(step.result)?.[1] ?? null : null;
  return { job: fromResult ?? arg("job"), company: arg("company"), title: arg("title"), city: arg("city") };
}
