import type { SessionSummary } from "../api";
import { t } from "../i18n";
import { go } from "../route";
import { md } from "./metrics";

// 最近的 Session（示意页的行样式）：日期、标题、标签、交接摘要
export function RecentSessions({ sessions }: { sessions: SessionSummary[] }) {
  return (
    <div className="panel">
      <div className="ph">
        <h2>{t("最近的 Session", "Recent Sessions")}</h2>
        <span className="boardnote">{t("标签根据 Session 里实际发生的事自动生成", "Tags come from what happened in each Session")}</span>
      </div>
      {sessions.length === 0
        ? <p className="empty">{t("还没有 Session。点左边「新对话」，或在 Project 主页点「＋ 新建 Session」，让 Agent 去调研。",
          "No Sessions yet. Click “New chat” on the left or “+ New Session” on the Project page to have the Agent start researching.")}</p>
        : (
          <div className="list">
            {sessions.slice(0, 4).map((s) => (
              <div key={s.id} className="li tm">
                <time>{md(s.createdAt)}</time>
                <div className="t">
                  <div>
                    {s.title}
                    {s.tags.map((tag) => <span key={tag} className={`chip tagc ${tag}`}>{tag}</span>)}
                  </div>
                  <small>{s.handoff || t("还没有交接摘要", "No handoff summary yet")}</small>
                </div>
                <button className="linkbtn" onClick={() => go({ kind: "session", id: s.id })}>{t("打开", "Open")}</button>
              </div>
            ))}
          </div>
        )}
    </div>
  );
}
