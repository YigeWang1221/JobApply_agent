import { useEffect, useState } from "react";
import {
  api, ApiError, type ApplicationStatus, type BrowserTab, type JobEventView, type JobView, type ResumeChoice,
  type RoundView,
} from "../../api";
import { Markdown } from "../../chat/Markdown";
import { eventsUrl, subscribe } from "../../chat/eventStream";
import { APPLICATION, phaseText, ROUND_CHIP, ROUND_RESULT, RoundProgress } from "../../status";
import { toast } from "../../toast";
import { Fold } from "./Fold";
import { describe, shortTime, WAITING } from "./shared";

export function StatusNote({ status, job }: { status: ApplicationStatus | null; job: JobView }) {
  if (!status) {
    return <p className="muted small">还没有申请。点上面的「开始申请」，Agent 先在工作台里匹配简历并给出修改建议，你确认后再打开岗位页填表。</p>;
  }
  // done 是投递段结束（申请 Agent 不再接着填），不是申请结束：一并写出申请现在的阶段（C024-fix）
  return (
    <>
      <p className="muted small">
        {status.status === "done"
          ? `投递段已结束 · 申请现在是「${phaseText(job)}」`
          : `状态：${APPLICATION[status.status] ?? status.status}`}
      </p>
      {status.status === "running" && <p className="muted small">Agent 正在做。它要你做什么时，这里会显示。</p>}
      {status.message && <p className="message">{status.message}</p>}
      {status.error && <p className="error">出错：{status.error}</p>}
      {status.disconnected && <p className="warn small">浏览器连接断开了。准备好后回复，系统会先重新连接。</p>}
      {WAITING.has(status.status) && <p className="muted small">在下面的输入框回复；这里的回答和文件选择会一起发出。</p>}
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
    <Fold title="轮次" open remember="rounds" meta={<RoundProgress rounds={rounds} />}>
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
                      {open === r.seq ? "收起复盘" : `复盘（${r.questionCount} 道题）`}
                    </button>
                  </>
                )}
                {open === r.seq && (reviewError
                  ? <p className="error small">{reviewError}</p>
                  : review === null ? <p className="muted small">读取中…</p> : <Markdown text={review} />)}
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
    <Fold title="简历排名" open={false} remember="resume"
      meta={choice.skipped ? `没有排 · ${day}` : `${choice.file ? `拟用 ${choice.file} · ` : ""}${day}`}>
      {choice.skipped ? <p className="muted small">没有排：{choice.skipped}</p> : (
        <>
          <ol className="questions">
            {(choice.ranking ?? []).map((row) => (
              <li key={row.key}>
                <span>
                  <strong>{row.rank}. {row.file}</strong>{row.key === choice.asset && <span className="muted small">（拟用）</span>}
                  <br /><span className="small">{row.reason}</span>
                  {row.gap && <><br /><span className="muted small">缺口：{row.gap}</span></>}
                </span>
              </li>
            ))}
          </ol>
          {(choice.suggestions ?? []).length > 0 && (
            <>
              <strong className="small">修改建议</strong>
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
    const tab = tabs?.find((t) => String(t.index) === picked);
    if (!tab) {
      return;
    }
    setBusy(true);
    try {
      await api.handOverTab(jobId, tab);
      toast(`已把标签页「${tab.title || tab.url}」交给 Agent，回复后它会切过去`);
      setTabs(null);
    } catch (e) {
      toast(describe(e), "error");
      void list();
    } finally {
      setBusy(false);
    }
  };

  return (
    <Fold title="把标签页交给 Agent" open={false} remember="handtab">
      <div className="row">
        <button className="btn-xs" disabled={busy} onClick={() => void (tabs ? setTabs(null) : list())}>{tabs ? "收起列表" : "选标签页"}</button>
      </div>
      {!tabs && <p className="muted small">Agent 只碰它自己开的标签页。你自己开着的页面（比如已经填了一半的申请）想让它接着用，在这里交给它。</p>}
      {error && <p className="error">{error}</p>}
      {tabs && (tabs.length === 0 ? <p className="empty">Chrome 里没有可以交的标签页。</p> : (
        <>
          <select value={picked} onChange={(e) => setPicked(e.target.value)} aria-label="要交给 Agent 的标签页">
            <option value="">选一个标签页…</option>
            {tabs.map((tab) => (
              <option key={tab.index} value={String(tab.index)}>{tab.title || "（无标题）"} · {tab.url}</option>
            ))}
          </select>
          <div className="row">
            <button className="primary" disabled={busy || picked === ""} onClick={() => void hand()}>交给 Agent</button>
            <button disabled={busy} onClick={() => void list()}>刷新</button>
          </div>
        </>
      ))}
    </Fold>
  );
}

export function Events({ events }: { events: JobEventView[] }) {
  return (
    <Fold title="事件" open={false} remember="events"
      meta={events.length === 0 ? "无" : `${events.length} 条 · 最近 ${shortTime(events[events.length - 1].at)}`}>
      {events.length === 0 ? <p className="empty">没有事件。</p> : (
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
