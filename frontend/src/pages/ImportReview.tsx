import { useCallback, useEffect, useState } from "react";
import {
  api, errorText, type ClaimUse, type DecisionKind, type ImportCandidate, type ImportRun, type ImportRunSummary,
} from "../api";
import { useGlobalChanges } from "../chat/useLiveUpdates";
import { locale, t, texts, type Text } from "../i18n";

const RUNNING_SAFETY_MS = 15000;

const NOTICE = {
  zh: "整理时，扫描出的文字会发给你配置的模型；秘密文件按名字跳过，不会被读取。证件号、签证、薪资这类 C 级内容不提取、不写入。",
  en: "During extraction, the scanned text is sent to the model you configured. Secret files are skipped by name and never read. Class C data such as ID numbers, visa and salary details is never extracted or saved.",
};

export const GROUPS: [string, Text][] = [
  ["basic", { zh: "基础信息", en: "Basics" }],
  ["education", { zh: "教育", en: "Education" }],
  ["experience", { zh: "经历", en: "Experience" }],
  ["projects", { zh: "项目", en: "Projects" }],
  ["skills", { zh: "技能", en: "Skills" }],
  ["outcomes", { zh: "成果", en: "Outcomes" }],
  ["metrics", { zh: "指标", en: "Metrics" }],
];

const STATUS: Record<ImportRun["status"], string> = texts({
  estimated: { zh: "已估算", en: "Estimated" },
  running: { zh: "整理中", en: "Extracting" },
  reviewing: { zh: "待确认", en: "To confirm" },
  done: { zh: "已处理完", en: "Done" },
  failed: { zh: "失败", en: "Failed" },
});

const COMPARISON: Record<ImportCandidate["comparison"], string> = texts({
  new: { zh: "新增", en: "New" },
  different: { zh: "不同", en: "Different" },
  same: { zh: "相同", en: "Same" },
});

const DECISION: Record<string, string> = texts({
  accept: { zh: "已确认", en: "Confirmed" },
  edit: { zh: "改后确认", en: "Edited and confirmed" },
  reject: { zh: "已拒绝", en: "Rejected" },
  conflict: { zh: "放进冲突", en: "Marked as conflict" },
  same: { zh: "相同，沿用", en: "Same, kept" },
});

const USES: [ClaimUse, Text][] = [
  ["forms_and_resume", { zh: "填表和简历", en: "Forms and resume" }],
  ["interview_only", { zh: "只用于面试", en: "Interviews only" }],
  ["none", { zh: "不用", en: "Don't use" }],
];

// 「资料」页的「整理与确认」：开始整理 → 进度 → 按组确认候选（C004-A-2）
export default function ImportReview({ initialRun }: { initialRun: string | null }) {
  const [runs, setRuns] = useState<ImportRunSummary[]>([]);
  const [selected, setSelected] = useState<string | null>(initialRun);
  const [run, setRun] = useState<ImportRun | null>(null);
  const [error, setError] = useState<string | null>(null);

  const reloadRuns = useCallback(async () => {
    try {
      const list = (await api.importRuns()).runs;
      setRuns(list);
      setSelected((current) => current ?? list[0]?.id ?? null);
    } catch (e) {
      setError(errorText(e));
    }
  }, []);

  const reloadRun = useCallback(async (id: string) => {
    try {
      setRun(await api.importRun(id));
      setError(null);
    } catch (e) {
      setError(errorText(e));
    }
  }, []);

  useEffect(() => { void reloadRuns(); }, [reloadRuns]);
  useEffect(() => { if (initialRun) { setSelected(initialRun); } }, [initialRun]);
  useEffect(() => { if (selected) { void reloadRun(selected); } }, [selected, reloadRun]);

  // 整理在后台执行：后端每写一次进度就发 changed 事件（/api/events），收到就重读当前记录和列表
  const reloadSelected = useCallback(async () => {
    if (selected) {
      await reloadRun(selected);
    }
    await reloadRuns();
  }, [selected, reloadRun, reloadRuns]);
  useGlobalChanges(reloadSelected);

  // 推送断了也不会一直停在旧进度：整理中每 15 秒保底重读一次
  const runningId = run?.status === "running" ? run.id : null;
  useEffect(() => {
    if (!runningId) {
      return;
    }
    const timer = window.setInterval(() => { void reloadRun(runningId).then(reloadRuns); }, RUNNING_SAFETY_MS);
    return () => window.clearInterval(timer);
  }, [runningId, reloadRun, reloadRuns]);

  async function start() {
    if (!run) {
      return;
    }
    try {
      setRun(await api.startImport(run.id));
      setError(null);
      await reloadRuns();
    } catch (e) {
      setError(errorText(e));
    }
  }

  return (
    <>
      <section className="card">
        <h2>{t("导入记录", "Imports")}</h2>
        {runs.length === 0 ? (
          <p className="muted">{t("还没有导入记录。先在「来源」页签登记来源并估算。", "No imports yet. Add a source and run an estimate in the “Sources” tab first.")}</p>
        ) : (
          <div className="row">
            <select value={selected ?? ""} onChange={(e) => setSelected(e.target.value)}>
              {runs.map((r) => (
                <option key={r.id} value={r.id}>
                  {r.id} · {STATUS[r.status]} · {r.sources.join(t("、", ", "))}
                  {r.candidates > 0 ? ` · ${r.decided}/${r.candidates}` : ""}
                </option>
              ))}
            </select>
            <button onClick={() => { void reloadRuns(); if (selected) { void reloadRun(selected); } }}>{t("刷新", "Refresh")}</button>
          </div>
        )}
        <p className="privacy">{t(NOTICE)}</p>
        {error && <p className="error">{error}</p>}
      </section>
      {run && <RunView key={run.id} run={run} onStart={start} onChanged={setRun} />}
    </>
  );
}

function RunView({ run, onStart, onChanged }: {
  run: ImportRun; onStart: () => void; onChanged: (run: ImportRun) => void;
}) {
  const candidates = run.candidates ?? [];
  const decided = candidates.filter((c) => c.decision).length;
  return (
    <>
      <section className="card">
        <h2>{run.id} · {STATUS[run.status]}</h2>
        {run.estimate && (
          <div className="stats">
            <div><span className="muted small">{t("文字量", "Text")}</span><strong>{t(`${run.estimate.chars.toLocaleString(locale())} 字`, `${run.estimate.chars.toLocaleString(locale())} characters`)}</strong></div>
            <div><span className="muted small">{t("预计模型调用", "Estimated model calls")}</span><strong>{t(`${run.estimate.modelCalls} 次`, `${run.estimate.modelCalls}`)}</strong></div>
            {run.progress && (
              <div><span className="muted small">{t("已调用模型", "Model calls so far")}</span><strong>{t(`${run.progress.model_calls} 次`, `${run.progress.model_calls}`)}</strong></div>
            )}
            {candidates.length > 0 && (
              <div><span className="muted small">{t("已处理", "Handled")}</span><strong>{decided} / {candidates.length}</strong></div>
            )}
          </div>
        )}
        {run.status === "running" && run.progress && (
          <p>{t(`正在：${run.progress.message}（来源 ${run.progress.sources_done} / ${run.progress.sources_total}）`,
            `In progress: ${run.progress.message} (source ${run.progress.sources_done} / ${run.progress.sources_total})`)}</p>
        )}
        {run.error && <p className="error">{run.error}</p>}
        {(run.warnings ?? []).map((w, i) => <p key={i} className="warn">{w}</p>)}
        {(run.status === "estimated" || run.status === "failed") && (
          <div className="row">
            <button disabled={run.estimate?.overLimit} onClick={onStart}>
              {run.status === "failed" ? t("重新开始整理", "Restart extraction") : t("开始整理", "Start extraction")}
            </button>
            {run.estimate?.overLimit && <span className="warn">{t("有来源超过上限，请缩小目录后重新估算", "A source is over the limit. Pick a smaller folder and estimate again.")}</span>}
          </div>
        )}
      </section>
      {candidates.length > 0 && GROUPS.map(([group, label]) => {
        const items = candidates.filter((c) => c.group === group);
        return items.length === 0 ? null : (
          <section key={group} className="card">
            <h2>{t(label)}{t("（", " (")}{items.filter((c) => c.decision).length} / {items.length}{t("）", ")")}</h2>
            {items.map((candidate) => (
              // 各次导入都有 f-001 这样的编号：身份里带上导入记录 id，切换记录时草稿重新开始
              <CandidateView key={`${run.id}/${candidate.id}`} runId={run.id} candidate={candidate}
                editable={run.status === "reviewing"} onChanged={onChanged} />
            ))}
          </section>
        );
      })}
    </>
  );
}

function CandidateView({ runId, candidate, editable, onChanged }: {
  runId: string; candidate: ImportCandidate; editable: boolean; onChanged: (run: ImportRun) => void;
}) {
  const card = candidate.project;
  const original = initialValues(candidate);
  const [draft, setDraft] = useState<Record<string, string>>(original);
  const [use, setUse] = useState<ClaimUse>("forms_and_resume");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const changed = Object.keys(draft).some((k) => draft[k] !== original[k]);

  async function decide(decision: DecisionKind) {
    setBusy(true);
    try {
      const kind: DecisionKind = decision === "accept" && changed ? "edit" : decision;
      onChanged(await api.decide(runId, {
        candidate: candidate.id, decision: kind, use: candidate.claim ? use : undefined,
        value: kind === "edit" ? editedValue(candidate, draft) : undefined,
      }));
      setError(null);
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  const field = (name: string, label: string, multiline = false) => (
    <label key={name}>
      <span className="muted small">{label}</span>
      {multiline
        ? <textarea rows={3} value={draft[name] ?? ""} disabled={!editable || !!candidate.decision}
            onChange={(e) => setDraft({ ...draft, [name]: e.target.value })} />
        : <input value={draft[name] ?? ""} disabled={!editable || !!candidate.decision}
            onChange={(e) => setDraft({ ...draft, [name]: e.target.value })} />}
    </label>
  );

  return (
    <div className="provider">
      <div className="provider-head">
        <div>
          <strong className="mono">{candidate.key}</strong>
          {" "}<span className={candidate.comparison === "different" ? "warn small" : "muted small"}>
            {COMPARISON[candidate.comparison]}</span>
          {candidate.factClass === "B" && <span className="muted small"> · {t("个人信息（B 级）", "Personal info (class B)")}</span>}
          <div className="muted small">
            {t("出处：", "From: ")}{candidate.origins.map((o) => o.source + (o.locator ? ` ${o.locator}` : t("（无定位）", " (no location)"))).join(t("；", "; "))}
            {candidate.claim && t(` · 论断 ${candidate.claim}`, ` · claim ${candidate.claim}`)}
          </div>
          {candidate.evidence && <div className="small">{t("依据：", "Evidence: ")}{candidate.evidence}</div>}
        </div>
        {candidate.decision && <span className="ok small">{DECISION[candidate.decision.decision]}</span>}
      </div>
      {candidate.notes.map((note, i) => <p key={i} className="warn small">{note}</p>)}
      {candidate.existing && (
        <p className="small">{t("事实层现在：", "Current fact: ")}{[candidate.existing.value, candidate.existing.zh, candidate.existing.en]
          .filter(Boolean).join(" / ")}</p>
      )}
      {candidate.alternatives.map((a, i) => (
        <p key={i} className="small">{t(`另一种写法（${a.source}）：`, `Alternative (${a.source}): `)}{[a.value, a.zh, a.en].filter(Boolean).join(" / ")}</p>
      ))}
      {card ? (
        <div className="form-grid bilingual">
          {field("title.zh", t("中文名", "Chinese title"))}
          {field("title.en", "English title")}
          {(["zh", "en"] as const).map((lang) => (
            <div key={lang}>
              {card[lang].length === 0
                ? <p className="muted small">{lang === "zh" ? t("中文", "Chinese") : "English"}{t("：确认时由模型起草，标为未审阅", ": the model drafts it when you confirm, marked as not reviewed")}</p>
                : card[lang].map((s) => field(`${lang}.${s.id}`, `${lang} · ${s.heading}`, true))}
            </div>
          ))}
          <p className="muted small wide">
            {[card.kind, card.period && `${card.period.from ?? "?"} – ${card.period.to ?? "?"}`,
              card.teamSize && t(`${card.teamSize} 人`, `team of ${card.teamSize}`), card.stack.join(t("、", ", "))].filter(Boolean).join(" · ")}
          </p>
        </div>
      ) : candidate.value !== null ? (
        <div className="form-grid">{field("value", t("值（与语言无关）", "Value (same in both languages)"))}</div>
      ) : (
        <div className="form-grid bilingual">
          {field("zh", t("中文", "Chinese"))}
          {field("en", "English")}
          {(!candidate.zh || !candidate.en) && (
            <p className="muted small wide">{t("缺的那种语言在确认时由模型起草，标为未审阅", "The model drafts the missing language when you confirm, marked as not reviewed")}</p>
          )}
        </div>
      )}
      {editable && !candidate.decision && (
        <div className="row">
          {candidate.claim && (
            <select value={use} onChange={(e) => setUse(e.target.value as ClaimUse)}>
              {USES.map(([value, label]) => <option key={value} value={value}>{t(label)}</option>)}
            </select>
          )}
          <button disabled={busy} onClick={() => void decide("accept")}>{changed ? t("改后确认", "Confirm edited") : t("确认", "Confirm")}</button>
          <button disabled={busy} onClick={() => void decide("conflict")}>{t("放进冲突", "Mark as conflict")}</button>
          <button disabled={busy} className="danger" onClick={() => void decide("reject")}>{t("拒绝", "Reject")}</button>
        </div>
      )}
      {candidate.decision && candidate.decision.decision !== "same"
        && candidate.decision.warnings.map((w, i) => <p key={i} className="warn small">{w}</p>)}
      {error && <p className="error">{error}</p>}
    </div>
  );
}

/** 候选现在的值，按输入框的名字展开。 */
function initialValues(candidate: ImportCandidate): Record<string, string> {
  const card = candidate.project;
  if (card) {
    const values: Record<string, string> = { "title.zh": card.title?.zh ?? "", "title.en": card.title?.en ?? "" };
    for (const lang of ["zh", "en"] as const) {
      card[lang].forEach((s) => { values[`${lang}.${s.id}`] = s.text; });
    }
    return values;
  }
  if (candidate.value !== null) {
    return { value: candidate.value };
  }
  return { zh: candidate.zh ?? "", en: candidate.en ?? "" };
}

/** 改过以后发给后端的 value（edit）。 */
function editedValue(candidate: ImportCandidate, draft: Record<string, string>): Record<string, unknown> {
  if (!candidate.project) {
    return candidate.value !== null ? { value: draft.value } : { zh: draft.zh, en: draft.en };
  }
  const value: Record<string, unknown> = { title: { zh: draft["title.zh"], en: draft["title.en"] } };
  for (const lang of ["zh", "en"] as const) {
    if (candidate.project[lang].length > 0) {
      const sections: Record<string, string> = {};
      candidate.project[lang].forEach((s) => { sections[s.id] = draft[`${lang}.${s.id}`] ?? ""; });
      value[lang] = sections;
    }
  }
  return value;
}
