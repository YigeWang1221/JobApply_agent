import { useEffect, useState } from "react";
import {
  api, ApiError, type ApplicationStatus, type BrowserTab, type JobEventView, type JobView, type ResumeChoice,
  type RoundView,
} from "../../api";
import { Markdown } from "../../chat/Markdown";
import { eventsUrl, subscribe } from "../../chat/eventStream";
import { plural, t } from "../../i18n";
import { APPLICATION, phaseText, ROUND_CHIP, ROUND_RESULT, RoundProgress } from "../../status";
import { toast } from "../../toast";
import { Fold } from "./Fold";
import { describe, shortTime, WAITING } from "./shared";

export function StatusNote({ status, job }: { status: ApplicationStatus | null; job: JobView }) {
  if (!status) {
    return <p className="muted small">{t("还没有申请。点上面的「开始申请」，Agent 先在工作台里匹配简历并给出修改建议，你确认后再打开岗位页填表。",
      "No application yet. Click “Start application” above. The Agent first matches your resume and suggests edits here, then opens the job page and fills in the form once you confirm.")}</p>;
  }
  // done 是投递段结束（申请 Agent 不再接着填），不是申请结束：一并写出申请现在的阶段（C024-fix）
  return (
    <>
      <p className="muted small">
        {status.status === "done"
          ? t(`投递段已结束 · 申请现在是「${phaseText(job)}」`, `Application step finished · Now “${phaseText(job)}”`)
          : t("状态：", "Status: ") + (APPLICATION[status.status] ?? status.status)}
      </p>
      {status.status === "running" && <p className="muted small">{t("Agent 正在做。它要你做什么时，这里会显示。", "The Agent is working. Anything it needs from you will show up here.")}</p>}
      {status.message && <p className="message">{status.message}</p>}
      {status.error && <p className="error">{t("出错：", "Error: ")}{status.error}</p>}
      {status.disconnected && <p className="warn small">{t("浏览器连接断开了。准备好后回复，系统会先重新连接。", "The browser disconnected. Reply when you're ready and it will reconnect first.")}</p>}
      {WAITING.has(status.status) && <p className="muted small">{t("在下面的输入框回复；这里的回答和文件选择会一起发出。", "Reply in the box below. Your answers and file choices here are sent with it.")}</p>}
    </>
  );
}

// 轮次与复盘（C014-A）：后续段的 Agent 按你说的记下（C022）；写过复盘的点开看全文
export function Rounds({ jobId, rounds }: { jobId: string; rounds: RoundView[] }) {
  const [open, setOpen] = useState<number | null>(null);
  const [review, setReview] = useState<string | null>(null);
  const [reviewError, setReviewError] = useState<string | null>(null);
  if (rounds.length === 0) {
    return null;
  }
  async function toggle(seq: number) {
    if (open === seq) {
      setOpen(null);
      return;
    }
    setOpen(seq);
    setReview(null);
    setReviewError(null);
    try {
      // 页面上只看正文，frontmatter 不显示
      setReview((await api.roundReview(jobId, seq)).replace(/^---\n[\s\S]*?\n---\n/, ""));
    } catch (e) {
      setReviewError(describe(e));
    }
  }
  return (
    <Fold title={t("轮次", "Rounds")} open remember="rounds" meta={<RoundProgress rounds={rounds} />}>
      <ol className="questions">
        {rounds.map((r) => {
          const when = (r.happenedAt ?? r.scheduledAt)?.slice(0, 16).replace("T", " ");
          return (
            <li key={r.seq}>
              <span>
                <strong>{r.seq}. {r.name}</strong>{" "}
                <span className={`chip ${ROUND_CHIP[r.result] ?? ""}`}>{ROUND_RESULT[r.result] ?? r.result}</span>
                <br />
                <span className="muted small">{[r.type, when, r.format, r.interviewerRole].filter(Boolean).join(" · ")}</span>
                {r.review && (
                  <>
                    <br />
                    <button className="linkbtn" onClick={() => void toggle(r.seq)}>
                      {open === r.seq ? t("收起复盘", "Hide review")
                        : t(`复盘（${r.questionCount} 道题）`, `Review (${plural(r.questionCount, "question")})`)}
                    </button>
                  </>
                )}
                {open === r.seq && (reviewError
                  ? <p className="error small">{reviewError}</p>
                  : review === null ? <p className="muted small">{t("读取中…", "Loading…")}</p> : <Markdown text={review} />)}
              </span>
            </li>
          );
        })}
      </ol>
    </Fold>
  );
}

// 简历排名（C008）：对话 Agent 开始申请前按这个岗位排的名次、理由、缺口和修改建议
export function ResumeRank({ choice }: { choice: ResumeChoice | null }) {
  if (!choice) {
    return null;
  }
  const day = shortTime(choice.at);
  return (
    <Fold title={t("简历排名", "Resume ranking")} open={false} remember="resume"
      meta={choice.skipped ? `${t("没有排", "Not ranked")} · ${day}` : `${choice.file ? `${t("拟用", "Using")} ${choice.file} · ` : ""}${day}`}>
      {choice.skipped ? <p className="muted small">{t("没有排：", "Not ranked: ")}{choice.skipped}</p> : (
        <>
          <ol className="questions">
            {(choice.ranking ?? []).map((row) => (
              <li key={row.key}>
                <span>
                  <strong>{row.rank}. {row.file}</strong>{row.key === choice.asset && <span className="muted small">{t("（拟用）", " (using)")}</span>}
                  <br /><span className="small">{row.reason}</span>
                  {row.gap && <><br /><span className="muted small">{t("缺口：", "Gap: ")}{row.gap}</span></>}
                </span>
              </li>
            ))}
          </ol>
          {(choice.suggestions ?? []).length > 0 && (
            <>
              <strong className="small">{t("修改建议", "Suggested edits")}</strong>
              <ul className="questions">
                {choice.suggestions!.map((text, index) => <li key={index}><span className="small">{text}</span></li>)}
              </ul>
            </>
          )}
        </>
      )}
    </Fold>
  );
}

// 把一个标签页交给 Agent（C006-fix-browser 第 2 节）：Agent 只看得到自己的标签页；你自己开着的页面，在这里选了才交给它。
// 列表只在你点开时读一次，只给你看标题和网址，不发给模型
export function HandTab({ jobId }: { jobId: string }) {
  const [tabs, setTabs] = useState<BrowserTab[] | null>(null);
  const [picked, setPicked] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // 设置浮窗下面的工作台仍挂载着。切换驱动后，旧列表里的标签页编号已失效。
  useEffect(() => subscribe(eventsUrl(), (event) => {
    if (event.type === "browser" && event.browser?.state === "not_connected") {
      setTabs(null);
      setPicked("");
      setError(null);
    }
  }), []);

  const list = async () => {
    setBusy(true);
    try {
      const result = await api.freeTabs();
      setTabs(result.tabs);
      setPicked("");
      setError(null);
    } catch (e) {
      // 浏览器断开（503）：后端的原话就是要做什么（先点顶部的「重新连接」），不带状态码
      setTabs(null);
      setError(e instanceof ApiError && e.status === 503 ? e.message : describe(e));
    } finally {
      setBusy(false);
    }
  };

  const hand = async () => {
    const tab = tabs?.find((item) => String(item.index) === picked);
    if (!tab) {
      return;
    }
    setBusy(true);
    try {
      await api.handOverTab(jobId, tab);
      toast(t(`已把标签页「${tab.title || tab.url}」交给 Agent，回复后它会切过去`,
        `Handed the tab “${tab.title || tab.url}” to the Agent. It will switch to it after you reply.`));
      setTabs(null);
    } catch (e) {
      toast(describe(e), "error");
      void list();
    } finally {
      setBusy(false);
    }
  };

  return (
    <Fold title={t("把标签页交给 Agent", "Hand a tab to the Agent")} open={false} remember="handtab">
      <div className="row">
        <button className="btn-xs" disabled={busy} onClick={() => void (tabs ? setTabs(null) : list())}>{tabs ? t("收起列表", "Hide list") : t("选标签页", "Choose a tab")}</button>
      </div>
      {!tabs && <p className="muted small">{t("Agent 只碰它自己开的标签页。你自己开着的页面（比如已经填了一半的申请）想让它接着用，在这里交给它。",
        "The Agent only touches tabs it opened. To let it use a page you have open, such as a half-filled application, hand it over here.")}</p>}
      {error && <p className="error">{error}</p>}
      {tabs && (tabs.length === 0 ? <p className="empty">{t("Chrome 里没有可以交的标签页。", "No tabs in Chrome to hand over.")}</p> : (
        <>
          <select value={picked} onChange={(e) => setPicked(e.target.value)} aria-label={t("要交给 Agent 的标签页", "Tab to hand to the Agent")}>
            <option value="">{t("选一个标签页…", "Choose a tab…")}</option>
            {tabs.map((tab) => (
              <option key={tab.index} value={String(tab.index)}>{tab.title || t("（无标题）", "(untitled)")} · {tab.url}</option>
            ))}
          </select>
          <div className="row">
            <button className="primary" disabled={busy || picked === ""} onClick={() => void hand()}>{t("交给 Agent", "Hand to the Agent")}</button>
            <button disabled={busy} onClick={() => void list()}>{t("刷新", "Refresh")}</button>
          </div>
        </>
      ))}
    </Fold>
  );
}

export function Events({ events }: { events: JobEventView[] }) {
  return (
    <Fold title={t("事件", "Events")} open={false} remember="events"
      meta={events.length === 0 ? t("无", "None")
        : t(`${events.length} 条 · 最近 ${shortTime(events[events.length - 1].at)}`, `${events.length} · Latest ${shortTime(events[events.length - 1].at)}`)}>
      {events.length === 0 ? <p className="empty">{t("没有事件。", "No events.")}</p> : (
        <ul className="events">
          {events.map((event, index) => (
            <li key={index}>
              <time dateTime={event.at}>{shortTime(event.at)}</time>
              {event.from ? `${event.from} → ` : ""}{event.to}
              <span className="muted small"> · {event.actor}{event.reason ? ` · ${event.reason}` : ""}</span>
            </li>
          ))}
        </ul>
      )}
    </Fold>
  );
}
