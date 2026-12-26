import { useEffect, useState } from "react";
import { createPortal } from "react-dom";
import {
  api, errorText, type JobView, type OutcomeKind, type PrepState, type RoundView, type StatusProposal,
} from "./api";
import { getLang, locale, t, texts } from "./i18n";
import { toast } from "./toast";

// 状态的说法和小标签，几个页面共用。对照表都用 texts() 建：读哪一项就是当前语言的字，不要在模块顶层先读出来（P-007 T01）。
// 三个领域各管各的（C024-fix，tracking.md「三个领域的状态」）：
// 运行状态（一个 Agent 循环在不在跑）只是附加的小 chip；主文字永远来自申请生命周期（phase / prep_state / outcome）；
// 候选状态只在候选池

export const LEAD: Record<string, string> = texts({
  new: { zh: "新发现", en: "New" },
  shortlisted: { zh: "想投", en: "Shortlisted" },
  skipped: { zh: "跳过", en: "Skipped" },
  closed: { zh: "已下线", en: "Closed" },
  converted: { zh: "已转申请", en: "Moved to application" },
});

// 投递段申请线程的运行状态。done 是「投递段结束、申请 Agent 不再接着做」，不是申请结束（C024-fix）
export const APPLICATION: Record<string, string> = texts({
  queued: { zh: "排队中", en: "Queued" },
  running: { zh: "Agent 正在做", en: "Agent working" },
  waiting_user: { zh: "等你", en: "Waiting for you" },
  ready: { zh: "填好了", en: "Filled in" },
  failed: { zh: "出错了", en: "Error" },
  interrupted: { zh: "中断了", en: "Interrupted" },
  done: { zh: "投递段已结束", en: "Application step finished" },
});

// 后续段（C022）的运行状态：idle 不显示
export const FOLLOWUP: Record<string, string> = texts({
  running: { zh: "后续 Agent 正在做", en: "Follow-up Agent working" },
  interrupted: { zh: "后续段中断了", en: "Follow-up interrupted" },
});

// prep 的子状态（C030 收敛为 5 个，旧值由后端读的时候映射掉）
export const PREP: Record<PrepState, string> = texts({
  preparing: { zh: "填写中", en: "Filling in" },
  needs_input: { zh: "等你处理", en: "Needs you" },
  awaiting_review: { zh: "等你审阅", en: "Ready for review" },
  paused: { zh: "暂停", en: "Paused" },
  failed: { zh: "出错了", en: "Error" },
});

export const PHASE: Record<string, string> = texts({
  prep: { zh: "准备中", en: "Preparing" },
  applied: { zh: "已投递", en: "Applied" },
  screening: { zh: "简历筛选", en: "Screening" },
  assessment: { zh: "笔试 / OA", en: "Assessment / OA" },
  interview: { zh: "面试中", en: "Interviewing" },
  offer: { zh: "Offer", en: "Offer" },
  closed: { zh: "已结束", en: "Closed" },
});

export const OUTCOME: Record<string, string> = texts({
  rejected: { zh: "被拒", en: "Rejected" },
  withdrawn: { zh: "主动撤回", en: "Withdrawn" },
  accepted: { zh: "接受 Offer", en: "Offer accepted" },
  declined: { zh: "拒绝 Offer", en: "Offer declined" },
  ghosted: { zh: "长期无回应", en: "No response" },
  not_submitted: { zh: "不投了", en: "Gave up" },
  posting_closed: { zh: "岗位下线", en: "Posting closed" },
  apply_failed: { zh: "投递失败", en: "Application failed" },
  gave_up: { zh: "不投了", en: "Gave up" },
});

// 用户在工作台里记的两种结果（C024）：按钮上的字和框里的提示
export const OUTCOME_KIND: Record<OutcomeKind, { name: string; hint: string; example: string }> = {
  apply_failed: texts({
    name: { zh: "投递失败", en: "Application failed" },
    hint: {
      zh: "想投、但投不成：站点拒收、重复投递、名额满、资格系统卡住、账号受限……",
      en: "You wanted to apply but couldn't: rejected by the site, duplicate application, quota reached, blocked by an eligibility check, restricted account…",
    },
    example: { zh: "例如：系统提示已投过同类岗位", en: "e.g. The site says I already applied to a similar job" },
  }),
  gave_up: texts({
    name: { zh: "不投了", en: "Gave up" },
    hint: { zh: "你决定不投 / 不再继续这份申请。", en: "You decided not to apply, or not to continue this application." },
    example: { zh: "例如：地点不合适", en: "e.g. The location doesn't work for me" },
  }),
};

// 记下「投递失败 / 不投了」的小框（C024）：原因手动写，必填。工作台「更多」和停在提交前的「不投了」共用
export function OutcomeDialog({ job, kind, onClose, onDone }: {
  job: JobView;
  kind: OutcomeKind;
  onClose: () => void;
  onDone: () => void | Promise<void>;
}) {
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const meta = OUTCOME_KIND[kind];
  const name = `${job.company} · ${job.title}`;

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        onClose();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  async function save() {
    if (!reason.trim()) {
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await api.recordOutcome(job.id, kind, reason.trim());
      toast(t(`${name}：记为${meta.name}`, `${name}: marked as “${meta.name}”`));
      onClose();
      await onDone();
    } catch (e) {
      setError(errorText(e));
      setBusy(false);
    }
  }

  return createPortal(
    <div className="dialogback" onClick={onClose}>
      <form className="dialog" role="dialog" aria-modal="true" aria-labelledby="outcome-title"
        onClick={(e) => e.stopPropagation()}
        onSubmit={(e) => {
          e.preventDefault();
          void save();
        }}>
        <h3 id="outcome-title">{t(`${meta.name}：${name}`, `${meta.name}: ${name}`)}</h3>
        <p className="dialog-sub">{meta.hint}</p>
        <label className="dialog-field">
          <span>{t("原因（手动写）", "Reason (in your own words)")}</span>
          <textarea autoFocus rows={3} value={reason} placeholder={meta.example}
            onChange={(e) => setReason(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
                e.preventDefault();
                void save();
              }
            }} />
        </label>
        <p className="dialog-note">
          {t("记下后这份申请结束，原因显示在工作台、Session、Dashboard 和台账里；点错了可以在工作台头部或 Dashboard 里撤销。",
            "This closes the application. The reason appears in the workspace, Session, Dashboard and tracker. You can undo it from the workspace header or the Dashboard.")}
        </p>
        {error && <p className="error small">{error}</p>}
        <div className="dialog-actions">
          <button type="button" onClick={onClose}>{t("取消", "Cancel")}</button>
          <button type="submit" className="primary" disabled={busy || !reason.trim()}>
            {busy ? t("记下中…", "Saving…") : t("确定", "Save")}
          </button>
        </div>
      </form>
    </div>,
    document.body,
  );
}

// 用户记的「没投成」（C024）：投递失败、不投了，旧记录的 not_submitted 也算不投了。它们不是「已结束」的正常结局
export const DROPPED_OUTCOMES = new Set(["apply_failed", "gave_up", "not_submitted"]);

// 阶段机器值（applied、prep:needs_input、closed:rejected、lead:skipped）→ 给人看的字（侧栏悬停、兜底）
export function labelText(label: string | null | undefined): string {
  if (!label) {
    return "";
  }
  const [head, tail] = label.split(":");
  if (tail === undefined) {
    return PHASE[head] ?? label;
  }
  if (head === "prep") {
    return PREP[tail as PrepState] ?? tail;
  }
  if (head === "lead") {
    return LEAD[tail] ?? tail;
  }
  if (head === "closed") {
    const name = OUTCOME[tail] ?? tail;
    return DROPPED_OUTCOMES.has(tail) ? name : t(`已结束 · ${name}`, `Closed · ${name}`);
  }
  return label;
}

// 阶段的说法：prep 显示子状态，closed 带上结局；投递失败 / 不投了直接写结局（不叫「已结束」）
export function phaseText(job: JobView): string {
  if (job.phase === "prep" && job.prepState) {
    return PREP[job.prepState] ?? job.prepState;
  }
  if (job.phase === "closed") {
    return job.label?.startsWith("closed:") ? labelText(job.label) : PHASE.closed;
  }
  return PHASE[job.phase ?? ""] ?? labelText(job.label);
}

// 官网状态检查（C026）：这次查的结果
export const PORTAL: Record<string, string> = texts({
  found: { zh: "已查到", en: "Found" },
  needs_login: { zh: "要手动登录", en: "Sign-in needed" },
  not_found: { zh: "没找到状态页", en: "No status page found" },
});

// 查看时间：本地时间，中文 MM-DD HH:mm，英文 Dec 26, 14:05
export function checkedTime(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) {
    return iso;
  }
  if (getLang() === "en") {
    return d.toLocaleString(locale(), { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  }
  const two = (n: number) => String(n).padStart(2, "0");
  return `${two(d.getMonth() + 1)}-${two(d.getDate())} ${two(d.getHours())}:${two(d.getMinutes())}`;
}

function checkedAtText(iso: string): string {
  return t(`查看于 ${checkedTime(iso)}`, `Checked ${checkedTime(iso)}`);
}

// 动态阶段（C026）：结束了写结局；有轮次写最新一轮的叫法（公司 / 官网自己的，例如「OA2」「一面」）；否则写阶段
export function stageText(job: JobView): string {
  if (job.phase === "closed") {
    return phaseText(job);
  }
  const rounds = job.rounds ?? [];
  if (job.phase !== "prep" && rounds.length > 0) {
    return rounds[rounds.length - 1].name;
  }
  return phaseText(job);
}

/** 动态阶段的固定标识：筛选、分组、存储用它，不用 stageText 的显示文字（会随语言变）。显示相同的阶段标识也相同。 */
export function stageKey(job: JobView): string {
  if (job.phase === "closed") {
    return job.label === "closed:not_submitted" ? "closed:gave_up" : job.label ?? "closed";
  }
  const rounds = job.rounds ?? [];
  if (job.phase !== "prep" && rounds.length > 0) {
    return `round:${rounds[rounds.length - 1].name}`;
  }
  return job.phase === "prep" && job.prepState ? `prep:${job.prepState}` : job.phase ?? job.label ?? "";
}

// 官网原话：引号跟着语言
function quoted(text: string): string {
  return t(`「${text}」`, `“${text}”`);
}

// 官网状态检查的小 chip（C026）：查状态中 → 待核准 → 要手动登录 → 没找到状态页 → 该查看了；都没有就不挂
export function CheckChip({ job }: { job: JobView }) {
  const check = job.portalCheck ?? null;
  const when = check ? `\n${checkedAtText(check.checkedAt)}` : "";
  if (job.checking) {
    return <span className="chip rev">{job.checking === "running" ? t("查状态中", "Checking status") : t("排队查状态", "Check queued")}</span>;
  }
  if (job.proposal) {
    const quote = job.proposal.quote ? `\n${quoted(job.proposal.quote)}` : "";
    return <span className="chip wait" title={`${proposalText(job.proposal)}${quote}`}>{t("待核准", "Needs approval")}</span>;
  }
  if (job.phase !== "closed" && check?.result === "needs_login") {
    return <span className="chip wait" title={t(
      `官网要登录，Agent 不替你登录；整批查完后会在 Chrome 里打开这家的页，你登录后再点查状态${when}`,
      `The portal needs you to sign in; the Agent won't do it for you. When the batch finishes, the page opens in Chrome. Sign in, then check the status again.${when}`)}>{PORTAL.needs_login}</span>;
  }
  if (job.phase !== "closed" && check?.result === "not_found") {
    return <span className="chip bad" title={t(`Agent 没找到这份申请的状态页${when}`,
      `The Agent couldn't find a status page for this application${when}`)}>{PORTAL.not_found}</span>;
  }
  if (job.due) {
    return <span className="chip wait">{t("该查看了", "Check due")}</span>;
  }
  return null;
}

// 官网上看到的阶段（C026）：悬停看原话和查看时间
export function portalTitle(job: JobView): string | undefined {
  const check = job.portalCheck;
  if (!check || check.result !== "found") {
    return undefined;
  }
  return [check.quote ? quoted(check.quote) : null, checkedAtText(check.checkedAt)]
    .filter(Boolean).join("\n");
}

const ROUND_TYPE: Record<string, string> = texts({
  "screen-call": { zh: "电话初筛", en: "Phone screen" },
  oa: { zh: "OA", en: "OA" },
  "written-test": { zh: "笔试", en: "Written test" },
  assessment: { zh: "测评", en: "Assessment" },
  technical: { zh: "技术面", en: "Technical interview" },
  coding: { zh: "编程面", en: "Coding interview" },
  "system-design": { zh: "系统设计面", en: "System design interview" },
  behavioral: { zh: "行为面", en: "Behavioral interview" },
  manager: { zh: "主管面", en: "Hiring manager interview" },
  hr: { zh: "HR 面", en: "HR interview" },
  final: { zh: "终面", en: "Final interview" },
  "offer-call": { zh: "Offer 沟通", en: "Offer call" },
  other: { zh: "其它", en: "Other" },
});

// 建议的改动（不带官网的叫法）：记一轮「笔试」/ 面试中 / 被拒
export function proposalAction(p: StatusProposal): string {
  if (p.outcome) {
    return OUTCOME[p.outcome] ?? p.outcome;
  }
  if (p.round) {
    const result = p.round.result && p.round.result !== "pending" ? ` · ${ROUND_RESULT[p.round.result] ?? p.round.result}` : "";
    const name = p.round.name || ROUND_TYPE[p.round.type] || p.round.type;
    return t(`记一轮「${name}」${result}`, `Add round “${name}”${result}`);
  }
  if (p.phase) {
    return PHASE[p.phase] ?? p.phase;
  }
  return t("不改阶段", "No stage change");
}

// 官网状态建议的一句话（C026）：「官网：笔试中 → 记一轮「笔试」」
export function proposalText(p: StatusProposal): string {
  return t(`官网：${p.stage ?? "—"} → ${proposalAction(p)}`, `Portal: ${p.stage ?? "—"} → ${proposalAction(p)}`);
}

const APPLICATION_CHIP: Record<string, string> = {
  queued: "rev",
  running: "rev",
  waiting_user: "wait",
  ready: "good",
  failed: "bad",
  interrupted: "wait",
  done: "",
};

// 轮次结果（C014-A）：unknown 是服务器算的「用户未同步」（约定时间过了 7 天还是待结果）
export const ROUND_RESULT: Record<string, string> = texts({
  pending: { zh: "待结果", en: "Pending" },
  passed: { zh: "通过", en: "Passed" },
  failed: { zh: "未通过", en: "Not passed" },
  cancelled: { zh: "取消", en: "Cancelled" },
  unknown: { zh: "未同步", en: "Not updated" },
});
const ROUND_DOT: Record<string, string> = { pending: "◐", passed: "●", failed: "✕", cancelled: "⊘", unknown: "◐" };
export const ROUND_CHIP: Record<string, string> = { pending: "rev", passed: "good", failed: "bad", unknown: "wait" };

// 申请的「进度」（tracking.md 表 1）：一轮一个圆点（● 通过、◐ 进行中或待结果、✕ 未通过、⊘ 取消），后面是最新一轮
export function RoundProgress({ rounds }: { rounds: RoundView[] }) {
  if (rounds.length === 0) {
    return <span className="muted">—</span>;
  }
  const latest = rounds[rounds.length - 1];
  return (
    <span className="rprog" title={rounds.map((r) => {
      const result = ROUND_RESULT[r.result] ?? r.result;
      return t(`${r.seq}. ${r.name}：${result}`, `${r.seq}. ${r.name}: ${result}`);
    }).join("\n")}>
      <span className="rdots" aria-hidden="true">
        {rounds.map((r) => <i key={r.seq} className={r.result}>{ROUND_DOT[r.result] ?? "○"}</i>)}
      </span>
      {latest.name} · {ROUND_RESULT[latest.result] ?? latest.result}
    </span>
  );
}

export function LeadChip({ status }: { status: string }) {
  const kind = status === "shortlisted" ? "rev" : status === "new" ? "inp" : status === "closed" ? "bad" : "";
  return <span className={`chip ${kind}`}>{LEAD[status] ?? status}</span>;
}

// 卡片、表格、Session 岗位卡上要不要挂运行状态的小 chip（C024-fix）：只在「在跑或要你做事」时挂；
// done（投递段结束）和 ready（和「等你审阅」重复）永远不挂；和 prep 子状态说的是同一件事时也不挂。
// 投递段没事时看后续段：在跑 / 中断了
const RUN_ON_CARD = new Set(["queued", "running", "waiting_user", "failed", "interrupted"]);
const SAME_AS_PREP: Record<string, PrepState[]> = {
  waiting_user: ["needs_input"],
  failed: ["failed"],
};

export function runChip(job: Pick<JobView, "application" | "prepState" | "followup">): { text: string; kind: string } | null {
  const app = job.application;
  if (app && RUN_ON_CARD.has(app) && !(job.prepState && (SAME_AS_PREP[app] ?? []).includes(job.prepState))) {
    return { text: APPLICATION[app] ?? app, kind: APPLICATION_CHIP[app] ?? "" };
  }
  const followup = job.followup;
  if (followup && FOLLOWUP[followup]) {
    return { text: FOLLOWUP[followup], kind: followup === "running" ? "rev" : "wait" };
  }
  return null;
}

export function RunChip({ job }: { job: Pick<JobView, "application" | "prepState" | "followup"> }) {
  const run = runChip(job);
  return run ? <span className={`chip ${run.kind}`}>{run.text}</span> : null;
}

export function VerifiedChip({ verified }: { verified: JobView["verified"] }) {
  if (verified === "verified") {
    return <span className="chip good">{t("官网已核验", "Verified")}</span>;
  }
  if (verified === "not_found") {
    return <span className="chip bad">{t("官网没找到", "Not on official site")}</span>;
  }
  return <span className="chip">{t("未核验", "Not verified")}</span>;
}

// 一个 Job 现在走到哪：候选状态，或者申请的阶段和 prep 状态。
// compact（右栏列表，C023-A）：只显示一个 chip，申请线程还在动时显示它的状态，否则显示阶段；另一个放进 title
// noCheck：调用方自己挂了 CheckChip（工作台头部），这里不再重复
export function JobState({ job, compact, noCheck }: { job: JobView; compact?: boolean; noCheck?: boolean }) {
  if (job.leadStatus !== "converted") {
    return <LeadChip status={job.leadStatus} />;
  }
  const phase = stageText(job);
  const check = noCheck ? null : <CheckChip job={job} />;
  if (compact) {
    const app = job.application && job.application !== "done" ? job.application : null;
    const both = app ? `${phase} · ${APPLICATION[app] ?? app}` : phase;
    return (
      <>
        {app
          ? <span className={`chip ${APPLICATION_CHIP[app] ?? ""}`} title={both}>{APPLICATION[app] ?? app}</span>
          : <span className="chip" title={both}>{phase}</span>}
        {check}
      </>
    );
  }
  return (
    <>
      <span className="chip">{phase}</span>
      <RunChip job={job} />
      {check}
    </>
  );
}

// 停在提交前的确认（C007）：用户在 Chrome 里亲自点了提交以后告诉 JobApply。工作台右栏和 Session 对话里共用
export function SubmitConfirm({ job, onDone }: { job: JobView; onDone: () => void | Promise<void> }) {
  const [busy, setBusy] = useState(false);
  const [notYet, setNotYet] = useState(false);
  const [givingUp, setGivingUp] = useState(false);
  async function act(action: () => Promise<unknown>, done: string) {
    setBusy(true);
    try {
      await action();
      toast(done);
      await onDone();
    } catch (e) {
      toast(errorText(e), "error");
    } finally {
      setBusy(false);
    }
  }
  const name = `${job.company} · ${job.title}`;
  return (
    <div className="submitcard" role="group" aria-label={t(`${name} 提交了吗`, `Did you submit ${name}?`)}>
      <p>
        {job.pageLooksSubmitted
          ? t(<>页面像是已经投递成功了，确认一下：<b>{name}</b> 提交了吗？</>,
            <>The page looks like the application went through. Did you submit <b>{name}</b>?</>)
          : t(<><b>{name}</b> 已经填好，提交了吗？</>,
            <><b>{name}</b> is filled in. Did you submit it?</>)}
      </p>
      {!notYet ? (
        <div className="row">
          <button className="primary" disabled={busy}
            onClick={() => void act(() => api.markSubmitted(job.id), t(`${name}：记为已投递`, `${name}: marked as applied`))}>
            {t("我已经在 Chrome 里提交了", "I submitted it in Chrome")}
          </button>
          <button disabled={busy} onClick={() => setNotYet(true)}>{t("还没提交 / 不投了", "Not yet / give up")}</button>
        </div>
      ) : (
        <div className="row">
          <button disabled={busy}
            onClick={() => void act(() => api.markNotSubmitted(job.id, false),
              t(`${name}：先暂停，之后可以接着申请`, `${name}: paused; you can pick it up later`))}>
            {t("还没提交，先放着", "Not yet, pause it")}
          </button>
          <button disabled={busy} onClick={() => setGivingUp(true)}>{t("不投了…", "Give up…")}</button>
          <button className="linkbtn" disabled={busy} onClick={() => setNotYet(false)}>{t("返回", "Back")}</button>
        </div>
      )}
      {givingUp && <OutcomeDialog job={job} kind="gave_up" onClose={() => setGivingUp(false)} onDone={onDone} />}
    </div>
  );
}
