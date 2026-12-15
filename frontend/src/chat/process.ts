import type { Activity, ChatMessage, ProcessStep, SentAttachment, StepStatus } from "../api";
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
        return { ...s, status: "unknown", result: "结果未知，恢复后需重新观察。" };
      }
      return { ...s, status: s.status ?? (live ? "running" : "done") };
    });
}

// ---- 说明文字 ----

export function isVisualTool(name: Step["name"]) {
  return name === "desktop" || name === "computer_use";
}

const BROWSER_ACTION: Record<string, string> = {
  browser_click: "点击",
  browser_type: "输入",
  browser_fill_form: "填表",
  browser_select_option: "选择",
  browser_snapshot: "看页面",
  browser_find: "查找",
  browser_press_key: "按键",
  browser_wait_for: "等待",
  browser_tabs: "切换标签页",
  browser_file_upload: "上传文件",
  browser_handle_dialog: "处理弹窗",
};

const VISUAL_ACTION: Record<string, string> = {
  open: "打开应用",
  observe: "查看画面",
  click: "点击",
  double_click: "双击",
  move: "移动鼠标",
  drag: "拖拽",
  scroll: "滚动",
  type: "输入文字",
  key: "按键",
};

const OTHER: Record<string, [IconName, string]> = {
  add_lead: ["lead", "加入候选池"],
  update_lead: ["lead", "更新候选"],
  list_jobs: ["lead", "查看候选池"],
  start_application: ["lead", "开始申请"],
  list_resumes: ["lead", "查看简历"],
  read_resume: ["lead", "读简历"],
  choose_resume: ["lead", "记下简历排名"],
  mark_submitted: ["lead", "记为已投递"],
  record_status: ["lead", "记下投递进展"],
  read_skill: ["skill", "读 skill"],
  run_skill_script: ["skill", "运行 skill 脚本"],
  delegate: ["tool", "交给子任务"],
  ask_user: ["ask", "问你"],
  update_plan: ["tool", "更新计划"],
  update_state: ["tool", "更新申请状态"],
  save_draft: ["tool", "保存草稿"],
  finish: ["tool", "停在提交前"],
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

// 一个工具调用的图标和一句动作说明（「搜索：…」「读取：…」）
export function describeTool(step: { name?: string | null; summary?: string | null; args?: Record<string, unknown> | null }):
  { icon: IconName; label: string } {
  const name = step.name ?? "";
  const summary = step.summary?.trim() ?? "";
  const url = urlOf(step);
  if (name === "web_search") {
    const query = typeof step.args?.query === "string" ? step.args.query : summary;
    return { icon: "search", label: `搜索：${query}` };
  }
  if (name === "web_fetch") {
    return { icon: "web", label: `读取：${url ? shortUrl(url) : summary}` };
  }
  if (name === "browser_navigate") {
    return { icon: "browser", label: `在 Chrome 打开：${url ? shortUrl(url) : summary}` };
  }
  if (isVisualTool(name)) {
    const action = typeof step.args?.action === "string" ? step.args.action : summary;
    const label = VISUAL_ACTION[action] ?? "操作";
    return name === "desktop"
      ? { icon: "monitor", label: `在本机${label}` }
      : { icon: "browser", label: `在 Chrome 里${label}` };
  }
  if (name.startsWith("browser_")) {
    const action = BROWSER_ACTION[name] ?? name.replace("browser_", "");
    return { icon: "browser", label: summary ? `浏览器${action}：${summary}` : `浏览器${action}` };
  }
  const known = OTHER[name];
  if (known) {
    return { icon: known[0], label: summary && name !== "ask_user" ? `${known[1]}：${summary}` : known[1] };
  }
  return { icon: "tool", label: summary ? `${name}：${summary}` : name };
}

// 运行中的那一行：「正在思考」「正在搜索「…」」「正在 Chrome 里读 …」
export function activityText(activity: Activity | null): string {
  if (!activity || activity.kind === "thinking" || !activity.name) {
    return "正在思考";
  }
  const step = { name: activity.name, summary: activity.summary ?? "" };
  if (isVisualTool(activity.name)) {
    return `正${describeTool(step).label}`;
  }
  const url = urlOf(step);
  switch (activity.name) {
    case "web_search":
      return `正在搜索「${activity.summary ?? ""}」`;
    case "web_fetch":
      return `正在读 ${url ? shortUrl(url) : activity.summary ?? "网页"}`;
    case "browser_navigate":
      return `正在 Chrome 里读 ${url ? shortUrl(url) : activity.summary ?? "网页"}`;
    default:
      return `正在${describeTool(step).label}`;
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
  if (thinking) parts.push("思考");
  if (searches) parts.push(`搜索了 ${searches} 次`);
  if (pages) parts.push(`读了 ${pages} 个页面`);
  if (added) parts.push(`加了 ${added} 个候选`);
  if (updated) parts.push(`更新了 ${updated} 个候选`);
  if (delegated) parts.push(`交出 ${delegated} 个子任务`);
  if (computer) parts.push(`Chrome Computer Use ${computer} 步`);
  if (browser) parts.push(`在浏览器里操作了 ${browser} 步`);
  if (desktop) parts.push(`本机操作 ${desktop} 步`);
  if (other) parts.push(`${known ? "其他 " : ""}${other} 步`);
  const failed = count((s) => s.status === "failed" || s.status === "rejected");
  const unknown = count((s) => s.status === "unknown");
  let text = parts.join("，") || "过程";
  if (failed) text += `（${failed} 步没成功）`;
  if (unknown) text += `（${unknown} 步结果未知）`;
  if (live) return `${text} · 进行中`;
  const from = steps.find((s) => s.startedAt)?.startedAt ?? null;
  const to = [...steps].reverse().find((s) => s.endedAt)?.endedAt ?? null;
  const took = elapsed(from, to);
  return took ? `${text} · 用时 ${took}` : text;
}

export function elapsed(from: string | null | undefined, to: string | null | undefined | number): string | null {
  if (!from) return null;
  const start = Date.parse(from);
  const end = typeof to === "number" ? to : to ? Date.parse(to) : NaN;
  if (Number.isNaN(start) || Number.isNaN(end) || end < start) return null;
  const seconds = Math.round((end - start) / 1000);
  if (seconds < 60) return `${seconds} 秒`;
  const minutes = Math.floor(seconds / 60);
  return minutes < 60 ? `${minutes} 分 ${seconds % 60} 秒` : `${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分`;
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
    if (Array.isArray(value)) return value.join("、");
    return typeof value === "string" && value.trim() ? value.trim() : null;
  };
  const fromResult = step.result ? /(?:候选池：|候选池里了：)([^\s（(。，]+)/.exec(step.result)?.[1] ?? null : null;
  return { job: fromResult ?? arg("job"), company: arg("company"), title: arg("title"), city: arg("city") };
}
