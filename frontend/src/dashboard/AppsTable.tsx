import type { JobView } from "../api";
import { t } from "../i18n";
import { go } from "../route";
import { CheckChip, PHASE, portalTitle, RoundProgress, RunChip, stageText } from "../status";
import { applications, dayOf, lane, md } from "./metrics";

// 申请总表按阶段分组的顺序（示意页：在做的在上，结束的在下）；最后一组是 Failures 里的投递失败 / 不投了（C024-fix）
const ORDER = ["prep", "interview", "assessment", "screening", "applied", "offer", "closed", "dropped"];

function groupName(group: string): string {
  return group === "dropped" ? t("Failures · 投递失败 / 不投了", "Failures · Application failed / Gave up") : PHASE[group];
}

// 最近查看的来源：官网查到的那天就是最近查看的那天写「官网」，否则是用户自己说的
function checkSource(job: JobView): string | null {
  if (!job.lastCheckedAt) {
    return null;
  }
  const check = job.portalCheck;
  return check?.result === "found" && dayOf(check.checkedAt) === dayOf(job.lastCheckedAt) ? t("官网", "Portal") : t("你说的", "You said");
}

function groupOf(job: JobView): string {
  return lane(job) === "dropped" ? "dropped" : job.phase ?? "";
}

// 申请总表：每个转为申请的岗位一行
export function AppsTable({ jobs, onPostingClosed }: {
  jobs: JobView[];
  onPostingClosed: (job: JobView) => void;
}) {
  const apps = applications(jobs);
  if (apps.length === 0) {
    return <div className="panel"><p className="empty">{t("还没有转为申请的岗位。在候选池里点「开始申请」。", "No applications yet. Click “Start application” in the lead pool.")}</p></div>;
  }
  const cols = ["#", t("公司", "Company"), t("岗位", "Job"), t("城市", "City"), t("类型", "Type"), t("投递日", "Applied"),
    t("阶段", "Stage"), t("进度", "Progress"), t("最近查看", "Last checked"), t("下次查看", "Next check"), t("链接", "Links"), ""];
  let n = 0;
  return (
    <div className="tbl">
      <table className="apps">
        <thead><tr>{cols.map((c, i) => <th key={i}>{c}</th>)}</tr></thead>
        <tbody>
          {ORDER.map((phase) => {
            const rows = apps.filter((j) => groupOf(j) === phase);
            if (rows.length === 0) {
              return null;
            }
            return [
              <tr key={`g-${phase}`} className="grp"><td colSpan={cols.length}>{groupName(phase)} · {rows.length}</td></tr>,
              ...rows.map((job) => {
                n++;
                return (
                  <tr key={job.id}>
                    <td className="num">{n}</td>
                    <td>{job.company}</td>
                    <td><button className="linkbtn" onClick={() => go({ kind: "job", id: job.id })}>{job.title}</button></td>
                    <td>{job.city.join(t("、", ", ")) || "—"}</td>
                    <td>{job.type || "—"}</td>
                    <td className="num">{md(job.appliedAt)}</td>
                    <td>
                      {stageText(job)}{" "}
                      {job.phase === "closed" && job.outcomeReason && (
                        <span className="endreason" title={job.outcomeReason}>· {job.outcomeReason}</span>
                      )}{" "}
                      {job.portalCheck?.result === "found" && job.portalCheck.stage && (
                        <span className="portalstage" title={portalTitle(job)}>· {t("官网：", "Portal: ")}{job.portalCheck.stage}</span>
                      )}{" "}
                      <CheckChip job={job} />{" "}
                      <RunChip job={job} />
                    </td>
                    <td><RoundProgress rounds={job.rounds ?? []} /></td>
                    <td className="num">
                      {md(job.lastCheckedAt)}
                      {checkSource(job) && <span className="checksrc">{checkSource(job)}</span>}
                    </td>
                    <td className="num">{job.phase === "closed" ? "—" : md(job.nextCheckAt)}</td>
                    <td>
                      {job.url ? <a href={job.url} target="_blank" rel="noreferrer">{t("岗位", "Posting")}</a> : "—"}
                      {job.officialUrl && job.officialUrl !== job.url
                        && <> · <a href={job.officialUrl} target="_blank" rel="noreferrer">{t("官方", "Official")}</a></>}
                    </td>
                    <td className="acts">
                      <button className="linkbtn" onClick={() => go({ kind: "job", id: job.id })}>{t("工作台", "Workspace")}</button>
                      {job.phase !== "closed" && (
                        <button className="linkbtn" title={t("岗位已下线，结束这个申请", "The posting is closed; end this application")} onClick={() => onPostingClosed(job)}>
                          {t("岗位下线", "Posting closed")}
                        </button>
                      )}
                    </td>
                  </tr>
                );
              }),
            ];
          })}
        </tbody>
      </table>
    </div>
  );
}
