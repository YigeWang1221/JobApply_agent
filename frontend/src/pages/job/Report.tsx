import { useCallback, useEffect, useState } from "react";
import { api } from "../../api";
import { Markdown } from "../../chat/Markdown";
import { plural, t } from "../../i18n";
import { Fold } from "./Fold";
import { describe } from "./shared";

export function Report({ jobId, version }: { jobId: string; version: string }) {
  const [report, setReport] = useState<string | null>(null);
  const [reportError, setReportError] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [raw, setRaw] = useState(false);

  const loadReport = useCallback(async () => {
    try {
      setReport(await api.report(jobId));
      setReportError(null);
    } catch (e) {
      setReportError(describe(e));
    } finally {
      setLoaded(true);
    }
  }, [jobId]);

  useEffect(() => {
    void loadReport();
  }, [loadReport, version]);

  const parts = report && !raw ? splitReport(report) : null;
  return (
    <>
      <div className="row reporttools">
        <button className="btn-xs" onClick={() => void loadReport()}>{t("重新读取", "Reload")}</button>
        {report && (
          <button className="btn-xs" onClick={() => setRaw((on) => !on)}>{raw ? t("分节视图", "Section view") : t("查看原文", "View source")}</button>
        )}
      </div>
      {reportError && <p className="error">{reportError}</p>}
      {loaded && !reportError && (report === null
        ? <p className="muted">{t("还没有报告。", "No report yet.")}</p>
        : raw ? <pre className="report">{report}</pre>
        : parts && parts.sections.length > 0 ? (
          <>
            {parts.head && <p className="muted small reporthead">{parts.head}</p>}
            {parts.intro.trim() && <Markdown text={parts.intro} />}
            {parts.sections.map((section) => {
              const count = countItems(section.body);
              return (
                <Fold key={section.title} level={2} title={section.title}
                  open={count.n > 0 && (section.title === "未解决" || section.title === "字段")}
                  meta={count.n === 0 ? t("无", "None") : count.text}>
                  <Markdown text={section.body} />
                </Fold>
              );
            })}
          </>
        ) : <Markdown text={report} />)}
    </>
  );
}

// 报告按自己的 Markdown 标题拆开（C023-E）：「# 」那一行当说明，每个「## 」一节；格式见后端 FillReportWriter
function splitReport(text: string): { head: string | null; intro: string; sections: { title: string; body: string }[] } {
  let head: string | null = null;
  let intro = "";
  const sections: { title: string; body: string }[] = [];
  for (const line of text.split("\n")) {
    if (line.startsWith("## ")) {
      sections.push({ title: line.slice(3).trim(), body: "" });
    } else if (line.startsWith("# ") && head === null && sections.length === 0) {
      head = line.slice(2).trim();
    } else if (sections.length > 0) {
      sections[sections.length - 1].body += line + "\n";
    } else {
      intro += line + "\n";
    }
  }
  return { head, intro, sections };
}

// 一节里有几行表格 / 几条列表（「- 无」不算）
function countItems(body: string): { n: number; text: string } {
  const lines = body.split("\n").map((line) => line.trim());
  const rows = lines.filter((line) => line.startsWith("|")).length;
  if (rows >= 2) {
    const n = rows - 2;
    return { n, text: t(`${n} 行`, plural(n, "row")) };
  }
  const n = lines.filter((line) => /^[-*] /.test(line) && line !== "- 无").length;
  return { n, text: t(`${n} 条`, plural(n, "item")) };
}
