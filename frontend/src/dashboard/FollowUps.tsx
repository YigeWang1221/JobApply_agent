import { localDay, type JobView } from "../api";
import { writeDraft } from "../chat/draft";
import { plural, t } from "../i18n";
import { go } from "../route";
import { labelText, PHASE, PORTAL } from "../status";
import { applications, dayOf, daysBetween, md } from "./metrics";

// 待追踪（C007「该查看了」）：已投递、到了下次查看日子的申请。「我看了」打开它的工作台，后续段的第一句已经填好（C022）
// C026：标题旁写查看间隔（每 N 天）；查过官网的行带上最近一次的结果
export function FollowUps({ jobs, everyDays }: { jobs: JobView[]; everyDays?: number | null }) {
  const today = localDay();
  const due = applications(jobs).filter((j) => j.due);
  const since = (job: JobView) => dayOf(job.lastCheckedAt) ?? dayOf(job.appliedAt);
  due.sort((a, b) => (since(a) ?? "").localeCompare(since(b) ?? ""));
  function open(job: JobView) {
    // 和 JobPage 后续段输入框的草稿同一个键。这句会作为用户消息发给 Agent，不翻译
    writeDraft(`followup.${job.id}`, `我看了 ${job.company} · ${job.title} 的状态：`);
    go({ kind: "job", id: job.id });
  }
  return (
    <div className="panel">
      <div className="ph">
        <h2>{t("待追踪", "To follow up")}</h2>
        <span className="chip wait">{t("到了下次查看的日子", "Check due")}</span>
        {everyDays ? <span className="chip">{t(`每 ${everyDays} 天`, `Every ${plural(everyDays, "day")}`)}</span> : null}
      </div>
      {due.length === 0
        ? <p className="empty">{t("没有该查看的申请。", "No applications due for a check.")}</p>
        : (
          <div className="list">
            {due.map((job) => {
              const from = since(job);
              return (
                <div key={job.id} className="li tm">
                  <time>{from ? t(`${daysBetween(from, today)} 天`, `${daysBetween(from, today)}d`) : "—"}</time>
                  <div className="t">
                    <div>{job.company} · {job.title}</div>
                    <small>
                      {[job.lastCheckedAt ? t(`上次查看 ${md(job.lastCheckedAt)}`, `Last checked ${md(job.lastCheckedAt)}`)
                        : t(`投递 ${md(job.appliedAt)} · 还没查看过`, `Applied ${md(job.appliedAt)} · not checked yet`),
                        PHASE[job.phase ?? ""] ?? labelText(job.label)].filter(Boolean).join(" · ")}
                    </small>
                    {job.portalCheck && (
                      <small className="cbquote" title={job.portalCheck.quote ?? undefined}>
                        {job.portalCheck.result === "needs_login"
                          ? t(`官网 ${md(job.portalCheck.checkedAt)}：要你自己登录后看`, `Portal ${md(job.portalCheck.checkedAt)}: sign in yourself to check`)
                          : [t(`官网 ${md(job.portalCheck.checkedAt)}：`, `Portal ${md(job.portalCheck.checkedAt)}: `) + (PORTAL[job.portalCheck.result] ?? job.portalCheck.result),
                            job.portalCheck.stage, job.portalCheck.quote ? t(`「${job.portalCheck.quote}」`, `“${job.portalCheck.quote}”`) : null]
                            .filter(Boolean).join(" · ")}
                      </small>
                    )}
                  </div>
                  <button className="linkbtn" title={t("去邮箱或官网看看，看完在它的工作台里告诉 Agent", "Check your email or the portal, then tell the Agent in this workspace")}
                    onClick={() => open(job)}>{t("我看了", "I checked")}</button>
                </div>
              );
            })}
          </div>
        )}
    </div>
  );
}
