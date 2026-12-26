import { useState } from "react";
import type { JobView } from "../api";
import { t } from "../i18n";
import { go } from "../route";
import { LEAD, OUTCOME_KIND } from "../status";
import { closedAt, markedOutcome, md, skippedAt } from "./metrics";

// 先显示这么多行，多的折起「更早 N 条」
const SHOW = 8;

type Kind = "skipped" | "apply_failed" | "gave_up";

function kindName(kind: Kind): string {
  return kind === "skipped" ? LEAD.skipped : OUTCOME_KIND[kind].name;
}

interface Row {
  job: JobView;
  kind: Kind;
  reason: string | null;
  at: string | null;
}

// 一行属于哪一类：候选池里跳过的（lead_status skipped），用户记的投递失败、不投了（旧 not_submitted 也算不投了）
function rowOf(job: JobView): Row | null {
  if (job.leadStatus === "skipped") {
    return { job, kind: "skipped", reason: job.skipReason, at: skippedAt(job) };
  }
  const kind = markedOutcome(job);
  return kind ? { job, kind, reason: job.outcomeReason, at: job.closedAt ?? closedAt(job) } : null;
}

export function failureCount(jobs: JobView[]): number {
  return jobs.filter((j) => rowOf(j) !== null).length;
}

// Failures（C024-fix）：候选池里跳过的、投递失败、不投了放在一个池子里，chip 分三类，后面是原因原话和日期。
// 看板「已结束」列、时间线、每周节奏都不再有它们；存的值不变，只是显示的分组
export function Failures({ jobs, onReopen }: {
  jobs: JobView[];
  onReopen: (job: JobView) => void;
}) {
  const [all, setAll] = useState(false);
  const rows = jobs.map(rowOf).filter((r): r is Row => r !== null)
    .sort((a, b) => (b.at ?? "").localeCompare(a.at ?? ""));
  const count = (kind: Kind) => rows.filter((r) => r.kind === kind).length;
  const shown = all ? rows : rows.slice(0, SHOW);
  return (
    <div className="panel" id="failures">
      <div className="ph">
        <h2>Failures</h2>
        <span className="boardnote">
          {(["skipped", "apply_failed", "gave_up"] as const).map((k) => `${kindName(k)} ${count(k)}`).join(" · ")}
          {t("； 用户记的投递失败 / 不投了点错了可以撤销", ". You can undo Application failed / Gave up if marked by mistake.")}
        </span>
      </div>
      {rows.length === 0 ? <p className="empty">{t("没有跳过、投递失败或不投了的岗位。", "No jobs skipped, failed or given up.")}</p> : (
        <ul className="outcomes">
          {shown.map(({ job, kind, reason, at }) => (
            <li key={job.id}>
              <span className={`chip ${kind === "apply_failed" ? "bad" : kind === "gave_up" ? "wait" : ""}`}>{kindName(kind)}</span>
              <span className="who">
                <b>{job.company}</b> · {job.title}
              </span>
              <span className="reason" title={reason ?? undefined}>{reason ?? t("（没写原因）", "(no reason given)")}</span>
              <span className="muted num">{md(at)}</span>
              <span className="acts">
                <button className="linkbtn" onClick={() => go({ kind: "job", id: job.id })}>
                  {kind === "skipped" ? t("详情", "Details") : t("工作台", "Workspace")}
                </button>
                {kind === "skipped" && job.url && <a href={job.url} target="_blank" rel="noreferrer">{t("岗位", "Posting")}</a>}
                {job.canReopen && <button className="linkbtn" onClick={() => onReopen(job)}>{t("撤销", "Undo")}</button>}
              </span>
            </li>
          ))}
        </ul>
      )}
      {rows.length > SHOW && (
        <button className="linkbtn morebtn" onClick={() => setAll(!all)}>
          {all ? t("收起", "Show less") : t(`更早 ${rows.length - SHOW} 条`, `${rows.length - SHOW} earlier`)}
        </button>
      )}
    </div>
  );
}
