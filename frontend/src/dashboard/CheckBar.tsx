import { useEffect, useMemo, useRef, useState } from "react";
import { api, errorText, type JobView, type StatusCheckAttention, type StatusChecks } from "../api";
import { eventsUrl, subscribe } from "../chat/eventStream";
import { plural, t, texts, useLang, type Text } from "../i18n";
import { stageKey, stageText } from "../status";
import { toast } from "../toast";
import { checkable, stageOrder } from "./metrics";

// 查官网状态（C026）：Dashboard 和申请总表上面的一条：按阶段 / 到期 / 官网结果筛申请，按筛出来的批量查状态，改查看间隔。
// 进度只跟着全局事件流里的 statusChecks 事件走（P-003 C，不轮询）；要登录 / 没找到状态页 / 出错的申请在条下面各一个入口：
// 点了把你的 Chrome 切到那页（整批查完后开好的那页），登录后点「重查」只查这一份

export type PortalFilter = "all" | "found" | "needs_login" | "not_found" | "never" | "pending";

const PORTAL_FILTERS: [PortalFilter, Text][] = [
  ["all", { zh: "全部", en: "All" }],
  ["found", { zh: "已查到", en: "Found" }],
  ["needs_login", { zh: "要手动登录", en: "Sign-in needed" }],
  ["not_found", { zh: "没找到", en: "Not found" }],
  ["never", { zh: "没查过", en: "Never checked" }],
  ["pending", { zh: "待核准", en: "Needs approval" }],
];

export interface CheckFilter {
  /** 阶段的固定标识（stageKey），不是显示的字 */
  stages: string[];
  dueOnly: boolean;
  portal: PortalFilter;
}

const FILTER_KEY = "jobapply.dashboard.checkFilter";
const EMPTY: CheckFilter = { stages: [], dueOnly: false, portal: "all" };

// 筛选记在本机浏览器里，每个 Project 一份（C006-fix 全局 Dashboard）：A 里选的不带到 B。
// 换 Project 时 Dashboard 页会按 Project 重新挂载 TabBody，这里只在挂载时读一次
export function useCheckFilter(projectId: string): [CheckFilter, (next: CheckFilter) => void] {
  const key = `${FILTER_KEY}.${projectId}`;
  const [filter, setFilter] = useState<CheckFilter>(() => {
    try {
      const saved = JSON.parse(window.localStorage.getItem(key) ?? "null");
      if (saved && typeof saved === "object") {
        return {
          stages: Array.isArray(saved.stages) ? saved.stages.filter((s: unknown) => typeof s === "string") : [],
          dueOnly: saved.dueOnly === true,
          portal: PORTAL_FILTERS.some(([p]) => p === saved.portal) ? saved.portal : "all",
        };
      }
    } catch {
      // 读不到就从不筛开始
    }
    return EMPTY;
  });
  return [filter, (next: CheckFilter) => {
    setFilter(next);
    try {
      window.localStorage.setItem(key, JSON.stringify(next));
    } catch {
      // 本地存储不可用：只在这次打开里有效
    }
  }];
}

// 现有申请里出现过的阶段 [stageKey, 当前语言的显示文字]，按阶段、再按轮次排
export function stageOptions(jobs: JobView[]): [string, string][] {
  const order = new Map<string, number>();
  const names = new Map<string, string>();
  for (const job of jobs) {
    if (job.leadStatus !== "converted") {
      continue;
    }
    const key = stageKey(job);
    order.set(key, Math.min(order.get(key) ?? Infinity, stageOrder(job)));
    names.set(key, stageText(job));
  }
  return [...names].sort(([a, x], [b, y]) => order.get(a)! - order.get(b)! || x.localeCompare(y));
}

// 只筛申请；候选原样留着。选过的阶段在这个范围里都不存在时（包括 P-007 以前按显示文字存的旧值）当作不按阶段筛
export function applyFilter(jobs: JobView[], filter: CheckFilter): JobView[] {
  const options = new Set(jobs.filter((j) => j.leadStatus === "converted").map(stageKey));
  const stages = new Set(filter.stages.filter((s) => options.has(s)));
  return jobs.filter((job) => {
    if (job.leadStatus !== "converted") {
      return true;
    }
    if (stages.size > 0 && !stages.has(stageKey(job))) {
      return false;
    }
    if (filter.dueOnly && !job.due) {
      return false;
    }
    switch (filter.portal) {
      case "found":
      case "needs_login":
      case "not_found":
        return job.portalCheck?.result === filter.portal;
      case "never":
        return !job.portalCheck;
      case "pending":
        return !!job.proposal;
      default:
        return true;
    }
  });
}

// 后端的查状态是一整批（可能混着别的 Project）；这里只数这个 Project 的 Job（C006-fix 全局 Dashboard）
interface Progress {
  active: boolean;
  done: number;
  total: number;
  found: number;
  needsLogin: number;
  notFound: number;
}

function progressOf(checks: StatusChecks | null, jobs: JobView[]): Progress {
  const mine = new Map(jobs.map((j) => [j.id, j]));
  const pick = (ids: string[] | undefined) => (ids ?? []).filter((id) => mine.has(id));
  const queued = pick(checks?.queued);
  const running = pick(checks?.running);
  const done = pick(checks?.done);
  // 查到 / 要手动登录 / 没找到按这些 Job 自己记下的 portalCheck 数（Job 列表跟着全局事件刷新）
  const result = (r: string) => done.filter((id) => mine.get(id)?.portalCheck?.result === r).length;
  return {
    active: queued.length + running.length > 0,
    done: done.length,
    total: queued.length + running.length + done.length,
    found: result("found"),
    needsLogin: result("needs_login"),
    notFound: result("not_found"),
  };
}

/**
 * @param jobs      范围里的全部 Job（阶段选项从这里来）
 * @param filtered  筛过的 Job：「查状态」只查这里面的
 * @param projectId 选中的 Project：间隔改的是它的；进度和「停止」只管它的 Job
 * @param onDays    查看间隔（生效的天数）读到 / 改了以后告诉上层（待追踪的「每 N 天」）
 */
export function CheckBar({ jobs, filtered, filter, onFilter, projectId, onDays }: {
  jobs: JobView[];
  filtered: JobView[];
  filter: CheckFilter;
  onFilter: (next: CheckFilter) => void;
  projectId: string;
  onDays?: (days: number) => void;
}) {
  const lang = useLang();
  const options = useMemo(() => stageOptions(jobs), [jobs, lang]);
  const [checks, setChecks] = useState<StatusChecks | null>(null);
  const progress = useMemo(() => progressOf(checks, jobs), [checks, jobs]);
  const running = progress.active;

  // 打开页面时读一次进度，之后跟着推送里的 statusChecks 事件（带完整进度）；事件流重连（caught_up / reset）时再读一次。
  // 批量开始、一份查完、停下、门户页开好、整批结束都会推
  useEffect(() => {
    let alive = true;
    const load = () => api.statusChecks().then((c) => alive && setChecks(c)).catch(() => {});
    void load();
    const unsubscribe = subscribe(eventsUrl(), (event) => {
      if (event.type === "statusChecks" && event.statusChecks) {
        setChecks(event.statusChecks.checks);
      } else if (event.type === "caught_up" || event.type === "reset") {
        void load();
      }
    });
    return () => {
      alive = false;
      unsubscribe();
    };
  }, []);
  const opened = running ? [] : (checks?.opened ?? []);
  const mine = useMemo(() => new Map(jobs.map((j) => [j.id, j])), [jobs]);
  const attention = (checks?.attention ?? []).filter((a) => mine.has(a.jobId));

  // 要手动登录的也查（C026-fix）：用户在 Chrome 里登录后再点这里，Agent 自己开页再查一次
  const ids = filtered.filter((j) => checkable(j) && !j.checking).map((j) => j.id);

  async function start() {
    try {
      const result = await api.startStatusChecks(ids);
      setChecks(result);
      const skipped = result.skipped.length;
      toast(t(`已开始查 ${ids.length - skipped} 个申请的官网状态${skipped ? `，跳过 ${skipped} 个` : ""}`,
        `Checking portal status for ${plural(ids.length - skipped, "application")}${skipped ? `, ${skipped} skipped` : ""}`));
    } catch (e) {
      toast(errorText(e), "error");
    }
  }
  async function stop() {
    try {
      // 只停这个 Project 的（后端按 jobIds 移出 / 停下）；别的 Project 在查的不动。
      // 空列表在后端等于停整批，所以没有 Job 时不发（没有 Job 时也不会显示「停止」）
      const mine = jobs.map((j) => j.id);
      if (mine.length === 0) {
        return;
      }
      setChecks(await api.stopStatusChecks(mine));
      toast(t("已停止这个 Project 的查状态：排队的不再查", "Stopped status checks for this Project; queued ones won't run"));
    } catch (e) {
      toast(errorText(e), "error");
    }
  }

  const toggleStage = (stage: string) => onFilter({
    ...filter,
    stages: filter.stages.includes(stage) ? filter.stages.filter((s) => s !== stage) : [...filter.stages, stage],
  });

  return (
    <div className="panel checkbar">
      <div className="cbrow">
        <span className="cblabel">{t("阶段", "Stage")}</span>
        <button className="chip cbchip" aria-pressed={!filter.stages.some((s) => options.some(([key]) => key === s))}
          onClick={() => onFilter({ ...filter, stages: [] })}>{t("全部", "All")}</button>
        {options.map(([stage, name]) => (
          <button key={stage} className="chip cbchip" aria-pressed={filter.stages.includes(stage)}
            onClick={() => toggleStage(stage)}>{name}</button>
        ))}
        <label className="cbdue">
          <input type="checkbox" checked={filter.dueOnly} onChange={(e) => onFilter({ ...filter, dueOnly: e.target.checked })} />
          {t("只看到期的", "Due only")}
        </label>
      </div>
      <div className="cbrow">
        <span className="cblabel">{t("官网", "Portal")}</span>
        <div className="seg" role="group" aria-label={t("官网查到的结果", "Portal check result")}>
          {PORTAL_FILTERS.map(([p, name]) => (
            <button key={p} aria-pressed={filter.portal === p} onClick={() => onFilter({ ...filter, portal: p })}>{t(name)}</button>
          ))}
        </div>
        <span className="cbgap" />
        {running && (
          <>
            <span className="cbprog">
              {t(`查状态 ${progress.done}/${progress.total} · 已查到 ${progress.found} · 要手动登录 ${progress.needsLogin}`,
                `Checking ${progress.done}/${progress.total} · found ${progress.found} · sign-in needed ${progress.needsLogin}`)}
              {progress.notFound > 0 && t(` · 没找到 ${progress.notFound}`, ` · not found ${progress.notFound}`)}
            </span>
            <button className="linkbtn" onClick={() => void stop()}>{t("停止", "Stop")}</button>
          </>
        )}
        {opened.length > 0 && (
          <small className="muted" title={opened.join("\n")}>
            {t(`已在 Chrome 里打开 ${opened.length} 页给你登录 / 查看：${opened.map(hostOf).join("、")}`,
              `Opened ${plural(opened.length, "page")} in Chrome for you to sign in or view: ${opened.map(hostOf).join(", ")}`)}
          </small>
        )}
        <button className="primary" disabled={ids.length === 0}
          title={t("只查上面筛出来的、已投递还没结束的申请；Agent 不登录、不填密码，查完关掉自己的页。要登录、没找到状态页的门户在整批查完后一次在 Chrome 里打开（一个网站一页），下面列出入口，你登录后点「重查」",
            "Checks only the filtered applications that are submitted and still open. The Agent won't sign in or enter passwords, and closes its own pages when done. Portals that need sign-in or have no status page open in Chrome after the batch (one page per site) and are listed below. Sign in, then click “Recheck”.")}
          onClick={() => void start()}>{t(`查状态（${ids.length}）`, `Check status (${ids.length})`)}</button>
        <CheckDays projectId={projectId} onDays={onDays} />
      </div>
      {attention.length > 0 && (
        <ul className="cbattn">
          {attention.map((a) => <AttentionRow key={a.jobId} item={a} job={mine.get(a.jobId)} />)}
        </ul>
      )}
    </div>
  );
}

const ATTENTION: Record<StatusCheckAttention["result"], string> = texts({
  needs_login: { zh: "要你登录", en: "Sign-in needed" },
  not_found: { zh: "没找到状态页", en: "No status page found" },
  failed: { zh: "没查成", en: "Check failed" },
});

// 一份要你处理的查状态：点「去 Chrome 里看」切到那页（就是你的 Chrome，没开着就新开一页），登录好了点「重查」只查这一份
function AttentionRow({ item, job }: { item: StatusCheckAttention; job: JobView | undefined }) {
  const checking = !!job?.checking;
  async function show() {
    try {
      await api.showStatusCheck(item.jobId);
      toast(t(`已切到 ${hostOf(item.url ?? "")} 那页`, `Switched to the ${hostOf(item.url ?? "")} page`));
    } catch (e) {
      toast(errorText(e), "error");
    }
  }
  async function recheck() {
    try {
      await api.checkStatus(item.jobId);
      toast(t(`开始重查 ${item.company}`, `Rechecking ${item.company}`));
    } catch (e) {
      toast(errorText(e), "error");
    }
  }
  return (
    <li className="cbattnrow">
      <span className={`chip cbattnkind ${item.result}`}>{ATTENTION[item.result]}</span>
      <span className="cbattnname" title={item.reason ?? item.url ?? ""}>
        {item.company} · {item.title}
        {item.reason && <small className="muted">{t(`（${item.reason}）`, ` (${item.reason})`)}</small>}
      </span>
      <span className="cbgap" />
      {item.url && (
        <button className="linkbtn" title={item.url} onClick={() => void show()}>{t("去 Chrome 里看", "View in Chrome")}</button>
      )}
      <button className="linkbtn" disabled={checking} onClick={() => void recheck()}>
        {checking ? t("在查…", "Checking…") : t("重查", "Recheck")}
      </button>
    </li>
  );
}

// 「每 [N] 天查看一次」：改的是下拉框选中的 Project 的（可以回到全局）；全局默认值在设置页「运行」里改
function CheckDays({ projectId, onDays }: { projectId: string; onDays?: (days: number) => void }) {
  const [effective, setEffective] = useState<number | null>(null);
  const [override, setOverride] = useState<number | null>(null);
  const [global, setGlobal] = useState<number | null>(null);
  const [text, setText] = useState("");
  const report = useRef(onDays);
  report.current = onDays;

  function apply(days: number, own: number | null, all: number) {
    setEffective(days);
    setOverride(own);
    setGlobal(all);
    setText(String(days));
    report.current?.(days);
  }

  useEffect(() => {
    let alive = true;
    api.projectCheckDays(projectId).then((r) => alive && apply(r.effective, r.days, r.global))
      .catch((e) => toast(t(`读不到查看间隔：${errorText(e)}`, `Couldn't load the check interval: ${errorText(e)}`), "error"));
    return () => {
      alive = false;
    };
  }, [projectId]);

  async function save(days: number | null) {
    try {
      const r = await api.saveProjectCheckDays(projectId, days);
      apply(r.effective, r.days, r.global);
      toast(days === null
        ? t(`这个 Project 改用全局：每 ${r.effective} 天查看一次`, `This Project now uses the global setting: check every ${plural(r.effective, "day")}`)
        : t(`这个 Project 每 ${r.effective} 天查看一次`, `This Project: check every ${plural(r.effective, "day")}`));
    } catch (e) {
      toast(errorText(e), "error");
      setText(effective === null ? "" : String(effective));
    }
  }

  function commit() {
    const days = Number(text);
    if (effective !== null && days === effective) {
      return;
    }
    if (!Number.isInteger(days) || days < 1 || days > 90) {
      toast(t("查看间隔是 1–90 天", "The check interval must be 1–90 days"), "error");
      setText(effective === null ? "" : String(effective));
      return;
    }
    void save(days);
  }

  return (
    <span className="cbdays" title={t("这个 Project 的申请多久查看一次；不改就用全局的（设置页「运行」）",
      "How often to check this Project's applications. Uses the global setting (Settings → Runs) unless changed.")}>
      {t("每", "Check every")}
      <input type="number" min={1} max={90} value={text} disabled={effective === null}
        onChange={(e) => setText(e.target.value)} onBlur={commit}
        onKeyDown={(e) => {
          if (e.key === "Enter") {
            e.currentTarget.blur();
          }
        }} />
      {t("天查看一次", text === "1" ? "day" : "days")}
      {override !== null && (
        <button className="linkbtn" title={t(`回到全局的每 ${global} 天`, `Back to the global interval: every ${plural(global ?? 0, "day")}`)} onClick={() => void save(null)}>{t("用全局", "Use global")}</button>
      )}
    </span>
  );
}

function hostOf(url: string): string {
  try {
    return new URL(url).hostname;
  } catch {
    return url;
  }
}
