import { useState, type ReactNode } from "react";
import { api, type JobDetail, type JobView, type SubRunView } from "../../api";
import { Icon } from "../../chat/icons";
import { TranscriptTurns } from "../../chat/MessageList";
import { SubRunCard } from "../../chat/SubRuns";
import { dayOf } from "../../dashboard/metrics";
import { PORTAL, proposalAction } from "../../status";
import { toast } from "../../toast";
import { shortTime } from "./shared";

// 后续段上面的投递段（C022）：只读，默认折起来；下面一条分隔线「已投递 · 后续」
export function FillSegment({ steps, job, check }: { steps: JobDetail["steps"]; job: JobDetail["job"]; check?: ReactNode }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      {steps.length > 0 && (
        <section className={`fillsegment${open ? " open" : ""}`}>
          <button className="textbtn" aria-expanded={open} onClick={() => setOpen(!open)}>
            <Icon name="down" size={13} /> {open ? "收起投递过程" : `投递过程（${steps.length} 条，只读）`}
          </button>
          {open && <TranscriptTurns messages={steps} jobs={[job]} />}
        </section>
      )}
      <div className="segdivider"><span>已投递 · 后续</span></div>
      {check}
    </>
  );
}

// 最近查看的来源（C026）：官网查到的那天就是最近查看的那天写「官网」，否则是你说的
export function checkSource(job: JobView): string | null {
  if (!job.lastCheckedAt) {
    return null;
  }
  const check = job.portalCheck;
  return check?.result === "found" && dayOf(check.checkedAt) === dayOf(job.lastCheckedAt) ? "官网" : "你说的";
}

// 后续段头部的「查状态」（C026，C030）：起一个 portal-check 子任务去官网看一眼，只记建议；它不进下面的对话，
// 也不占着后续段（后续 Agent 在做时照样能查）。在查时可以停；最近一次查的过程折在这里。有建议时你在这里核准 / 驳回
export function PortalCheckBar({ job, busy, call, latest }: {
  job: JobView;
  busy: boolean;
  call: (action: () => Promise<unknown>) => Promise<boolean>;
  latest: SubRunView | null;
}) {
  const open = job.phase !== "prep" && job.phase !== "closed";
  const proposal = job.proposal ?? null;
  if (!open && !proposal) {
    return null;
  }
  return (
    <div className="portalbar">
      {open && (
        <div className="row">
          <button disabled={busy || !!job.checking}
            title="让 Agent 打开官网的申请状态页看一眼；它不替你登录，看到变化只记成建议，等你核准"
            onClick={() => void call(() => api.checkStatus(job.id))}>
            {job.checking === "running" ? "查状态中…" : job.checking === "queued" ? "排队查状态…" : "查状态"}
          </button>
          {job.checking && (
            <button className="textbtn danger" disabled={busy} title="停下这一次查状态"
              onClick={() => void call(() => api.stopStatusChecks([job.id]))}>
              <Icon name="stop" size={12} /> 停止
            </button>
          )}
          {job.portalCheck && (
            <span className="muted small">
              上次：{job.portalCheck.result === "found" ? `官网显示「${job.portalCheck.stage ?? "—"}」` : PORTAL[job.portalCheck.result]}
              {" · "}{shortTime(job.portalCheck.checkedAt)}
            </span>
          )}
        </div>
      )}
      {latest && (
        <SubRunCard run={latest} mode={latest.mode} task={latest.task} status={latest.status} result={latest.result}
          startedAt={latest.startedAt} endedAt={latest.endedAt} />
      )}
      {proposal && (
        <div className="proposalcard" role="group" aria-label="官网状态建议">
          <p>
            官网显示：<b>{proposal.stage ?? "—"}</b>
            {proposal.quote && <span className="muted">「{proposal.quote}」</span>}
            {" → "}建议 <b>{proposalAction(proposal)}</b>
            {proposal.url && <> · <a href={proposal.url} target="_blank" rel="noreferrer">状态页</a></>}
          </p>
          <div className="row">
            <button className="primary" disabled={busy}
              onClick={() => void call(async () => {
                const result = await api.approveProposals([job.id]);
                if (result.failed.length > 0) {
                  throw new Error(result.failed[0].reason);
                }
                toast(`${job.company} · ${job.title}：已按官网更新`);
              })}>核准</button>
            <button disabled={busy}
              onClick={() => void call(async () => {
                const result = await api.rejectProposals([job.id]);
                if (result.failed.length > 0) {
                  throw new Error(result.failed[0].reason);
                }
                toast(`${job.company} · ${job.title}：已驳回这条建议`);
              })}>驳回</button>
          </div>
        </div>
      )}
    </div>
  );
}
