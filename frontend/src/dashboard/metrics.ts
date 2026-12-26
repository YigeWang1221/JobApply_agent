import { localDay, type JobView } from "../api";
import { getLang, locale, type Text } from "../i18n";

// Dashboard 的口径（tracking.md「Dashboard 组件」，C006-fix-ui）：全部从 JobView 的 phase、事件、日期算出来

export const DAY_MS = 24 * 3600 * 1000;

// 看板的列（阶段固定枚举）；「已结束」只放正常结局，投递失败 / 不投了在 Failures（C024-fix）
export const BOARD_PHASES: [string, Text][] = [
  ["prep", { zh: "准备中", en: "Preparing" }],
  ["applied", { zh: "已投递", en: "Applied" }],
  ["screening", { zh: "筛选", en: "Screening" }],
  ["assessment", { zh: "笔试", en: "Assessment" }],
  ["interview", { zh: "面试", en: "Interview" }],
  ["offer", { zh: "Offer", en: "Offer" }],
  ["closed", { zh: "已结束", en: "Closed" }],
];

// 漏斗的层：第 i 层（从 1 起）是「曾经走到过」这一步
export const FUNNEL_LEVELS: Text[] = [
  { zh: "已投递", en: "Applied" },
  { zh: "简历筛选", en: "Screening" },
  { zh: "笔试 / OA", en: "Assessment" },
  { zh: "面试中", en: "Interviewing" },
  { zh: "Offer", en: "Offer" },
];
const LEVEL: Record<string, number> = { applied: 1, screening: 2, assessment: 3, interview: 4, offer: 5 };

export function applications(jobs: JobView[]): JobView[] {
  return jobs.filter((j) => j.leadStatus === "converted");
}

// 真的投出去了：现在在投递以后的阶段（服务器的分组 applied），或者投递以后才结束。
// 投递失败（C024）不算投递，即使之前记过投递；投递以后才「不投了」的照算（确实投出去过）
export function submitted(job: JobView): boolean {
  if (job.label === "closed:apply_failed") {
    return false;
  }
  return job.bucket === "applied" || (job.phase === "closed" && reached(job) > 0);
}

// 用户记的「投递失败 / 不投了」（C024）；旧记录里的 not_submitted 也算「不投了」
export function markedOutcome(job: JobView): "apply_failed" | "gave_up" | null {
  if (job.label === "closed:apply_failed") {
    return "apply_failed";
  }
  return job.label === "closed:gave_up" || job.label === "closed:not_submitted" ? "gave_up" : null;
}

// Dashboard 的分区（C024-fix）：flow 在走（prep…offer）；ended 正常结局（被拒、撤回、Offer 接受 / 拒绝、无回应、岗位下线）；
// dropped 用户记的没投成（投递失败、不投了、旧 not_submitted）。看板、时间线只吃 flow + ended，Failures 只吃 dropped
export type Lane = "flow" | "ended" | "dropped";

export function lane(job: JobView): Lane {
  if (markedOutcome(job) !== null) {
    return "dropped";
  }
  return job.phase === "closed" ? "ended" : "flow";
}

// 候选「跳过」是哪天记的：最后一条 lead:skipped 事件（列表带事件时才有）
export function skippedAt(job: JobView): string | null {
  const marks = (job.events ?? []).filter((e) => e.to === "lead:skipped");
  return marks.length ? marks[marks.length - 1].at : null;
}

// 走到过的最远一层：当前阶段和事件日志里出现过的阶段取最大；接受 / 拒绝 Offer 算走到 Offer
export function reached(job: JobView): number {
  let level = LEVEL[job.phase ?? ""] ?? 0;
  for (const e of job.events ?? []) {
    level = Math.max(level, LEVEL[e.to] ?? 0);
  }
  if (job.label === "closed:accepted" || job.label === "closed:declined") {
    level = 5;
  }
  if (level === 0 && job.appliedAt) {
    level = 1;
  }
  return level;
}

// 时间（带时区的时间戳或 yyyy-MM-dd）→ 本地日期 yyyy-MM-dd
export function dayOf(value: string | null | undefined): string | null {
  if (!value) {
    return null;
  }
  if (/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    return value;
  }
  const t = Date.parse(value);
  return Number.isNaN(t) ? value.slice(0, 10) : localDay(new Date(t));
}

// yyyy-MM-dd → 本地零点的毫秒数
export function dayMs(day: string): number {
  const [y, m, d] = day.split("-").map(Number);
  return new Date(y, m - 1, d).getTime();
}

// 短日期：中文 MM-DD，英文 Dec 26
export function md(value: string | null | undefined): string {
  const day = dayOf(value);
  if (day && getLang() === "en" && !Number.isNaN(dayMs(day))) {
    return new Date(dayMs(day)).toLocaleDateString(locale(), { month: "short", day: "numeric" });
  }
  return day ? day.slice(5) : "—";
}

export function daysBetween(from: string, to: string): number {
  return Math.round((dayMs(to) - dayMs(from)) / DAY_MS);
}

export function addDays(day: string, n: number): string {
  const [y, m, d] = day.split("-").map(Number);
  return localDay(new Date(y, m - 1, d + n));
}

// 这一天所在周的周一
export function weekStart(day: string): string {
  const [y, m, d] = day.split("-").map(Number);
  const date = new Date(y, m - 1, d);
  const back = (date.getDay() + 6) % 7;
  return localDay(new Date(y, m - 1, d - back));
}

// 结束的那一天：最后一条 closed 事件
export function closedAt(job: JobView): string | null {
  const closed = (job.events ?? []).filter((e) => e.type === "closed");
  return closed.length ? dayOf(closed[closed.length - 1].at) : null;
}

// 查官网状态（C026）：投递以后、还没结束的申请才查
export const CHECKABLE_PHASES = new Set(["applied", "screening", "assessment", "interview", "offer"]);

export function checkable(job: JobView): boolean {
  return job.leadStatus === "converted" && CHECKABLE_PHASES.has(job.phase ?? "");
}

const PHASE_ORDER: Record<string, number> = { prep: 0, applied: 1, screening: 2, assessment: 3, interview: 4, offer: 5, closed: 6 };

// 阶段筛选的排序：先按阶段，再按最近一轮的序号（OA1 在 OA2 前面）
export function stageOrder(job: JobView): number {
  const phase = PHASE_ORDER[job.phase ?? ""] ?? 7;
  const rounds = job.rounds ?? [];
  const seq = rounds.length ? rounds[rounds.length - 1].seq : 0;
  return phase * 1000 + seq;
}
