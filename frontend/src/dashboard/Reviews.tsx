import type { JobView, RoundView } from "../api";
import { plural, t } from "../i18n";
import { applications } from "./metrics";

const TOP = 8;

// ⑦ 复盘概览（tracking.md Dashboard ⑦，C014-A）：常考主题 Top N（复盘里每道题的主题计 1 次），
// 和挂在第几轮的分布（结果是「未通过」的轮次）。数据是 JobView 里的轮次，全局页和 Project 主页同一个口径
export function Reviews({ jobs }: { jobs: JobView[] }) {
  const rounds = applications(jobs).flatMap((j) => j.rounds ?? []);
  const topics = new Map<string, number>();
  for (const topic of rounds.flatMap((r) => r.topics)) {
    topics.set(topic, (topics.get(topic) ?? 0) + 1);
  }
  const top = [...topics.entries()].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0])).slice(0, TOP);
  const failed = new Map<number, RoundView[]>();
  for (const r of rounds.filter((r) => r.result === "failed")) {
    failed.set(r.seq, [...(failed.get(r.seq) ?? []), r]);
  }
  const fails = [...failed.entries()].sort((a, b) => a[0] - b[0]);
  const questions = rounds.reduce((n, r) => n + r.questionCount, 0);
  return (
    <div className="panel">
      <h2>{t("复盘概览", "Interview reviews")}</h2>
      <p className="sub">{t(`${rounds.length} 轮记录，复盘了 ${questions} 道题；题库在 storage/review/questions.md`,
        `${plural(rounds.length, "round")} recorded, ${plural(questions, "question")} reviewed. Question bank: storage/review/questions.md`)}</p>
      {rounds.length === 0 ? <p className="empty">{t("还没有记录过笔试或面试。在申请工作台的后续段里告诉 Agent 面试情况就会记下。",
        "No assessments or interviews recorded yet. Tell the Agent how they went in the follow-up part of the application workspace.")}</p> : (
        <>
          <strong className="small">{t("常考主题", "Common topics")}</strong>
          {top.length === 0 ? <p className="empty">{t("还没有写过复盘。", "No reviews yet.")}</p> : <Bars rows={top} unit={(n) => t(`${n} 题`, plural(n, "question"))} fill="--s1" />}
          <strong className="small">{t("挂在第几轮", "Rounds not passed")}</strong>
          {fails.length === 0 ? <p className="empty">{t("还没有挂掉的轮次。", "None so far.")}</p> : (
            <Bars rows={fails.map(([seq, list]) => [t(`第 ${seq} 轮`, `Round ${seq}`), list.length,
              [...new Set(list.map((r) => r.name))].join(t("、", ", "))])} unit={(n) => t(`${n} 次`, plural(n, "time"))} fill="--s2" />
          )}
        </>
      )}
    </div>
  );
}

// 横条：标签 | 条 | 数；第三项是悬停说明
function Bars({ rows, unit, fill }: { rows: [string, number, string?][]; unit: (n: number) => string; fill: string }) {
  const max = Math.max(1, ...rows.map((r) => r[1]));
  return (
    <div className="funnel">
      {rows.map(([label, value, tip]) => (
        <div key={label} className="frow" title={tip ? t(`${label}：${tip}`, `${label}: ${tip}`) : undefined}>
          <span className="lab">{label}</span>
          <div className="ftrack">
            <div className="fbar" style={{ width: `${(value / max) * 100}%`, background: `var(${fill})` }} />
          </div>
          <span className="val">{unit(value)}</span>
        </div>
      ))}
    </div>
  );
}
