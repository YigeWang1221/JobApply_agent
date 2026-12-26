import type { JobView } from "../api";
import { t } from "../i18n";
import { applications, markedOutcome, submitted } from "./metrics";

// 10 格 KPI（示意页）：投递、公司、各阶段个数、待追踪、候选池待投（C005-fix 开场：项目状态看主页，不在对话里）
export function Kpis({ jobs }: { jobs: JobView[] }) {
  const apps = applications(jobs);
  const sent = apps.filter(submitted);
  const count = (...phases: string[]) => apps.filter((j) => phases.includes(j.phase ?? "")).length;
  const due = apps.filter((j) => j.due).length;
  // 候选池里还没决定或想投、还没转为申请的
  const leads = jobs.filter((j) => j.leadStatus === "new" || j.leadStatus === "shortlisted").length;
  const items: [string, number, "warn" | "good" | null][] = [
    [t("投递", "Applied"), sent.length, null],
    [t("公司", "Companies"), new Set(sent.map((j) => j.company)).size, null],
    [t("准备中", "Preparing"), count("prep"), null],
    [t("筛选中", "In screening"), count("applied", "screening"), null],
    [t("笔试 / OA", "Assessment / OA"), count("assessment"), null],
    [t("面试中", "Interviewing"), count("interview"), null],
    ["Offer", count("offer"), count("offer") > 0 ? "good" : null],
    [t("待追踪", "To follow up"), due, due > 0 ? "warn" : null],
    [t("候选池待投", "Open leads"), leads, null],
    // C024：投递失败和不投了放在一格，明细在「没投成 / 不投了」面板
    [t("没投成 / 不投了", "Failed / gave up"), apps.filter((j) => markedOutcome(j) !== null).length, null],
  ];
  return (
    <div className="kpis">
      {items.map(([label, value, tone], i) => (
        <div key={i} className={`kpi${tone ? ` ${tone}` : ""}`}><b>{value}</b><span>{label}</span></div>
      ))}
    </div>
  );
}
