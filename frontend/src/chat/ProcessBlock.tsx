import { useEffect, useState } from "react";
import type { JobView } from "../api";
import { t, texts } from "../i18n";
import { go } from "../route";
import { JobState } from "../status";
import { Icon, Spinner } from "./icons";
import { Markdown } from "./Markdown";
import { describeTool, fetchPreview, isVisualTool, leadOf, searchResults, summarize, type Step } from "./process";
import { DelegateCard } from "./SubRuns";

// 一轮里相邻的思考和工具调用（C006-fix-final-reply：Agent 的文字不进这里，常显在外面）：默认折叠成一句摘要；
// 运行中最后一块展开、实时追加。展开后按时间列出思考和每一步工具调用
export function ProcessBlock({ steps, live, jobs }: { steps: Step[]; live: boolean; jobs: JobView[] }) {
  const [open, setOpen] = useState(live);
  useEffect(() => setOpen(live), [live]);
  if (steps.length === 0) {
    return null;
  }
  return (
    <div className={`process${open ? " open" : ""}`}>
      <button className="process-head" aria-expanded={open} onClick={() => setOpen(!open)}>
        {live ? <Spinner /> : <Icon name="chevron" size={14} />}
        <span>{summarize(steps, live)}</span>
      </button>
      {open && (
        <ol className="process-list">
          {steps.map((step, i) => (
            <li key={i}>
              {step.kind === "thinking"
                ? <Thinking text={step.text ?? ""} />
                : step.name === "delegate"
                  ? <DelegateCard step={step} />
                  : <ToolCard step={step} jobs={jobs} />}
            </li>
          ))}
        </ol>
      )}
    </div>
  );
}

// 流式回复里的思考（P002-T03）：和过程块同样的折叠样式；还在想时展开、实时追加，正文开始后自动折起（可再点开）
export function StreamingThinking({ text, live }: { text: string; live: boolean }) {
  const [open, setOpen] = useState(live);
  useEffect(() => setOpen(live), [live]);
  return (
    <div className={`process${open ? " open" : ""}`}>
      <button className="process-head" aria-expanded={open} onClick={() => setOpen(!open)}>
        {live ? <Spinner /> : <Icon name="chevron" size={14} />}
        <span>{live ? t("思考中", "Thinking") : t("思考", "Thoughts")}</span>
      </button>
      {open && (
        <ol className="process-list">
          <li>
            <div className="thought">
              <Icon name="think" size={14} />
              <div><p>{text}</p></div>
            </div>
          </li>
        </ol>
      )}
    </div>
  );
}

function Thinking({ text }: { text: string }) {
  const [full, setFull] = useState(false);
  const long = text.length > 240 || text.split("\n").length > 3;
  return (
    <div className="thought">
      <Icon name="think" size={14} />
      <div>
        <p className={full ? "" : "clamp"}>{text}</p>
        {long && <button className="textbtn" onClick={() => setFull(!full)}>{full ? t("收起", "Show less") : t("展开", "Show more")}</button>}
      </div>
    </div>
  );
}

const STATUS_LABEL = texts<Step["status"]>({
  running: { zh: "进行中", en: "In progress" },
  done: { zh: "完成", en: "Done" },
  failed: { zh: "失败", en: "Failed" },
  rejected: { zh: "被拒绝", en: "Rejected" },
  unknown: { zh: "结果未知", en: "Result unknown" },
});

function StatusMark({ status }: { status: Step["status"] }) {
  if (status === "running") {
    return <Spinner />;
  }
  const icon = status === "done" ? "check" : status === "failed" ? "cross" : status === "unknown" ? "help" : "ban";
  return <span className={`stepstatus ${status}`} title={STATUS_LABEL[status]}><Icon name={icon} size={13} /></span>;
}

function ToolCard({ step, jobs }: { step: Step; jobs: JobView[] }) {
  const [open, setOpen] = useState(false);
  const { icon, label } = describeTool(step);
  // 先显示动作回执和观察结果，展开后查看完整的脱敏文字。
  const receipt = isVisualTool(step.name) ? step.result?.split("\n", 1)[0] : null;
  const lead = step.name === "add_lead" || step.name === "update_lead" ? leadOf(step) : null;
  return (
    <div className={`toolcard ${step.status}`}>
      <button className="toolcard-head" aria-expanded={open} onClick={() => setOpen(!open)}>
        <Icon name={icon} size={14} />
        <span className="toolcard-label">{label}{receipt && ` · ${receipt}`}</span>
        <StatusMark status={step.status} />
      </button>
      {lead && <LeadCard lead={lead} jobs={jobs} />}
      {open && <ToolDetail step={step} />}
    </div>
  );
}

function LeadCard({ lead, jobs }: { lead: ReturnType<typeof leadOf>; jobs: JobView[] }) {
  const job = jobs.find((j) => j.id === lead.job)
    ?? jobs.find((j) => lead.company && j.company === lead.company && j.title === lead.title);
  const company = job?.company ?? lead.company;
  const title = job?.title ?? lead.title;
  if (!company && !title && !lead.job) {
    return null;
  }
  const id = job?.id ?? lead.job;
  return (
    <button className="leadcard" disabled={!id} onClick={() => id && go({ kind: "job", id })}>
      <span className="leadcard-t">{[company, title].filter(Boolean).join(" · ") || id}</span>
      <small>{job ? job.city.join(t("、", ", ")) : lead.city}</small>
      {job && <span className="leadcard-s"><JobState job={job} /></span>}
    </button>
  );
}

function ToolDetail({ step }: { step: Step }) {
  const args = Object.entries(step.args ?? {}).filter(([key]) =>
    !isVisualTool(step.name) || (key !== "text" && key !== "value"));
  const result = step.result ?? null;
  return (
    <div className="toolcard-body">
      {args.length > 0 && (
        <dl className="toolargs">
          {args.map(([key, value]) => (
            <div key={key}>
              <dt>{key}</dt>
              <dd>{typeof value === "string" ? value : JSON.stringify(value)}</dd>
            </div>
          ))}
        </dl>
      )}
      {result === null
        ? <p className="muted small">{step.status === "running" ? t("等结果…", "Waiting for the result…") : t("没有结果。", "No result.")}</p>
        : step.status === "rejected"
          ? <p className="warn small">{t("原因：", "Reason: ")}{result.replace(/^被拒绝：?/, "")}</p>
          : <ToolResult name={step.name ?? ""} result={result} />}
    </div>
  );
}

function ToolResult({ name, result }: { name: string; result: string }) {
  if (name === "web_search") {
    const items = searchResults(result);
    if (items.length > 0) {
      return (
        <ol className="searchresults">
          {items.map((item, i) => (
            <li key={i}>
              <a href={item.url} target="_blank" rel="noopener noreferrer">{item.title}</a>
              <small className="mono">{item.url}</small>
              {item.text && <p>{item.text}</p>}
            </li>
          ))}
        </ol>
      );
    }
  }
  if (name === "web_fetch") {
    const page = fetchPreview(result);
    return (
      <div className="fetchpreview">
        <p className="muted small">{page.head}</p>
        {page.paragraphs.map((p, i) => <p key={i}>{p}</p>)}
        {(page.more || page.savedTo) && (
          <p className="muted small">{page.savedTo ? t(`全文在 ${page.savedTo}`, `Full text saved at ${page.savedTo}`) : t("……", "…")}</p>
        )}
      </div>
    );
  }
  if (name === "read_skill") {
    const body = result.split("\n\n").slice(1).join("\n\n");
    if (body) {
      return <div className="skillbody"><Markdown text={body} /></div>;
    }
  }
  return <pre className="toolresult">{result}</pre>;
}
