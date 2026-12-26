import { localDay, type JobView } from "../api";
import { t } from "../i18n";
import { go } from "../route";
import { PHASE, PREP } from "../status";
import { addDays, applications, md } from "./metrics";

// 接下来 7 天：7 天内到「下次查看」的申请；下面是准备中、在等你的申请
export function Upcoming({ jobs }: { jobs: JobView[] }) {
  const today = localDay();
  const end = addDays(today, 7);
  const apps = applications(jobs);
  const soon = apps
    .filter((j) => j.bucket === "applied" && j.nextCheckAt)
    .filter((j) => {
      const day = j.nextCheckAt!.slice(0, 10);
      return day > today && day <= end;
    })
    .sort((a, b) => a.nextCheckAt!.localeCompare(b.nextCheckAt!));
  // 待你：准备中要你做事的，和停在提交前的（服务器的分组）
  const waiting = apps.filter((j) => j.bucket === "waiting" || j.bucket === "ready");
  return (
    <div className="panel">
      <h2>{t("接下来 7 天", "Next 7 days")}</h2>
      {soon.length === 0 && waiting.length === 0
        ? <p className="empty">{t("接下来 7 天没有安排。", "Nothing scheduled in the next 7 days.")}</p>
        : (
          <div className="list">
            {soon.map((job) => (
              <div key={job.id} className="li tm">
                <time>{md(job.nextCheckAt)}</time>
                <div className="t">
                  <div>{job.company} · {t("查看进展", "Check progress")}</div>
                  <small>{[job.title, PHASE[job.phase ?? ""]].filter(Boolean).join(" · ")}</small>
                </div>
                <button className="linkbtn" onClick={() => go({ kind: "job", id: job.id })}>{t("打开", "Open")}</button>
              </div>
            ))}
            {waiting.map((job) => (
              <div key={job.id} className="li tm">
                <time>{t("待你", "To do")}</time>
                <div className="t">
                  <div>{job.company} · {job.title}</div>
                  <small>{job.prepState ? PREP[job.prepState] : ""}</small>
                </div>
                <button className="linkbtn" onClick={() => go({ kind: "job", id: job.id })}>{t("工作台", "Workspace")}</button>
              </div>
            ))}
          </div>
        )}
    </div>
  );
}
