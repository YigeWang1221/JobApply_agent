import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import type { Activity, ChatMessage, JobView, SentAttachment } from "../api";
import { getLang, locale, t } from "../i18n";
import { CopyButton } from "./CopyButton";
import { Icon, Spinner } from "./icons";
import { Markdown } from "./Markdown";
import { ProcessBlock, StreamingThinking } from "./ProcessBlock";
import { activityText, elapsed, fallbackActivity, shortUrl, sourcesOf, toTurns, type Turn } from "./process";
import type { StreamSegment } from "./useLiveUpdates";

// 消息流：Session 页和申请工作台共用。自己负责滚动：在底部时跟着新内容滚，往上翻时不打扰，出现「回到底部」
export interface MessageListProps {
  messages: ChatMessage[];
  running: boolean;
  // undefined：后端没给 activity，退回「最后一个还没结果的工具」
  activity?: Activity | null;
  jobs?: JobView[];
  // 刚发出、后端还没确认的那条用户消息
  pending?: { text: string; failed: boolean; attachments?: SentAttachment[] } | null;
  // 运行中插了、Agent 还没看到的话（C010）
  inserted?: string[];
  // 运行中排队、等本轮结束后发出的话（P-004）；给了 onUnqueue 时每条可以取消
  queued?: string[];
  onUnqueue?: (index: number) => void;
  onResend?: () => void;
  error?: string | null;
  onRetry?: () => void;
  onRegenerate?: () => void;
  onStop?: () => void;
  empty?: ReactNode;
  // 接在消息前面、一起滚动的内容（工作台后续段上面折起来的投递段，C022）
  before?: ReactNode;
  // 模型正在流式输出、还没落盘的回复（P002-T03）；只在 running 时显示
  streaming?: StreamSegment[];
}

export function MessageList(props: MessageListProps) {
  const { messages, running, activity, jobs = [], pending, error, empty, inserted = [], queued = [], before } = props;
  const streaming = running ? props.streaming ?? [] : [];
  const turns = toTurns(messages, running);
  const scroller = useRef<HTMLDivElement>(null);
  const [stick, setStick] = useState(true);
  const last = turns[turns.length - 1];
  const live = activity === undefined ? fallbackActivity(running ? last : undefined) : activity;

  // 内容变了（新消息、新步骤、状态）时，如果原本在底部就滚到底
  const signature = [messages.length, last?.blocks.length ?? 0, last?.steps.length ?? 0, last?.text.length ?? 0,
    pending?.text ?? "",
    pending?.failed ?? "", inserted.length, queued.length, running, error ?? "", activityText(live),
    streaming.reduce((n, s) => n + s.text.length + s.thinking.length, 0)].join("|");
  useLayoutEffect(() => {
    const el = scroller.current;
    if (el && stick) {
      el.scrollTop = el.scrollHeight;
    }
  }, [signature, stick]);

  function onScroll() {
    const el = scroller.current;
    if (el) {
      setStick(el.scrollHeight - el.scrollTop - el.clientHeight < 80);
    }
  }

  function toBottom() {
    const el = scroller.current;
    el?.scrollTo({ top: el.scrollHeight, behavior: "smooth" });
    setStick(true);
  }

  const nothing = turns.length === 0 && !pending && !running;
  // 出错的原因已经作为结束说明写在最后一轮里时（C006-fix-final-reply），下面只留「重试」
  const lastBlock = last?.blocks[last.blocks.length - 1];
  const errorInChat = !!error && lastBlock?.kind === "status";
  return (
    <div className="msgscroll" ref={scroller} onScroll={onScroll}>
      <div className="msgcol">
        {before}
        {nothing && empty}
        {turns.map((turn, i) => (
          <TurnView key={turn.key} turn={turn} jobs={jobs} live={running && i === turns.length - 1}
            last={i === turns.length - 1 && !pending}
            onRegenerate={!running && i === turns.length - 1 && !pending && turn.user ? props.onRegenerate : undefined} />
        ))}
        {streaming.map((segment) => (
          <div key={`stream-${segment.id}`} className="amsg streaming">
            {segment.thinking && <StreamingThinking text={segment.thinking} live={!segment.settled && !segment.text} />}
            {segment.text && <Markdown text={segment.text} />}
          </div>
        ))}
        {inserted.map((text, i) => (
          <div key={`inserted-${i}`} className="umsg inserted">
            <div className="bubble">{text}</div>
            <div className="muted small">{t("已插入，Agent 下一步会看到", "Added; the Agent will see it at its next step")}</div>
          </div>
        ))}
        {pending && (
          <div className={`umsg${pending.failed ? " failed" : ""}`}>
            {pending.text && <div className="bubble">{pending.text}</div>}
            <SentFiles files={pending.attachments ?? []} />
            {pending.failed && (
              <div className="msgerror">
                {t("没发出去。", "Not sent.")}
                {props.onResend && <button className="textbtn" onClick={props.onResend}><Icon name="retry" size={13} /> {t("重发", "Resend")}</button>}
              </div>
            )}
          </div>
        )}
        {(running || (pending && !pending.failed)) && (
          <LiveStatus activity={live} since={live?.since ?? lastUserAt(messages)} onStop={props.onStop} />
        )}
        {queued.map((text, i) => (
          <div key={`queued-${i}`} className="umsg queued">
            <div className="bubble">{text}</div>
            <div className="muted small queuedmeta">
              {running ? t("排队中，这一轮做完后发出", "Queued; sent when this turn finishes")
                : t("已保留，继续操作后再发出", "On hold; sent after you continue")}
              {props.onUnqueue && (
                <button className="textbtn" title={t("取消这条排队的消息", "Cancel this queued message")} onClick={() => props.onUnqueue?.(i)}>
                  <Icon name="cross" size={12} /> {t("取消", "Cancel")}
                </button>
              )}
            </div>
          </div>
        ))}
        {error && !running && (!errorInChat || props.onRetry) && (
          <div className="msgerror block">
            {!errorInChat && <span>{t("出错：", "Error: ")}{error}</span>}
            {props.onRetry && <button className="textbtn" onClick={props.onRetry}><Icon name="retry" size={13} /> {t("重试", "Retry")}</button>}
          </div>
        )}
      </div>
      {!stick && (
        <button className="tobottom" onClick={toBottom}><Icon name="down" size={14} /> {t("回到底部", "Back to bottom")}</button>
      )}
    </div>
  );
}

// 只读地列出一段对话（不滚动、不能重新生成）：工作台后续段上面的投递段（C022）、子任务的步骤（C030，running 时还在跑）
export function TranscriptTurns({ messages, jobs = [], running = false }: {
  messages: ChatMessage[];
  jobs?: JobView[];
  running?: boolean;
}) {
  const turns = toTurns(messages, running);
  return (
    <>
      {turns.map((turn, i) => (
        <TurnView key={turn.key} turn={turn} jobs={jobs} live={running && i === turns.length - 1} last={false} />
      ))}
    </>
  );
}

function TurnView({ turn, jobs, live, last, onRegenerate }: {
  turn: Turn;
  jobs: JobView[];
  live: boolean;
  last: boolean;
  onRegenerate?: () => void;
}) {
  if (turn.compaction) {
    return <CompactionDivider summary={turn.compaction.summary} />;
  }
  const sources = sourcesOf(turn);
  const lastSteps = turn.blocks.reduce((at, block, i) => block.kind === "steps" ? i : at, -1);
  return (
    <>
      {turn.user && (
        <div className="umsg">
          {turn.user.text && <div className="bubble">{turn.user.text}</div>}
          <SentFiles files={turn.user.attachments} />
          <div className="msgacts">
            <Time at={turn.user.at} />
            {turn.user.text && <CopyButton text={turn.user.text} />}
          </div>
        </div>
      )}
      {turn.blocks.length > 0 && (
        <div className={`amsg${last ? " last" : ""}`}>
          {turn.blocks.map((block, i) => {
            switch (block.kind) {
              case "steps":
                return <ProcessBlock key={i} steps={block.steps} live={live && i === lastSteps} jobs={jobs} />;
              case "ask":
                return (
                  <div key={i} className="askblock">
                    <div className="askblock-h"><Icon name="ask" size={14} /> {t("需要你回复", "Needs your reply")}</div>
                    <Markdown text={block.text} />
                  </div>
                );
              case "status":
                return <div key={i} className="runend"><Markdown text={block.text} /></div>;
              default:
                return <Markdown key={i} text={block.text} />;
            }
          })}
          {sources.length > 0 && !live && (
            <div className="sources">
              {sources.map((url) => (
                <a key={url} className="source" href={url} target="_blank" rel="noopener noreferrer" title={url}>
                  <Icon name="web" size={12} /> {shortUrl(url)}
                </a>
              ))}
            </div>
          )}
          {!live && turn.text && (
            <div className="msgacts">
              <CopyButton text={turn.text} />
              <Time at={turn.at} />
              {onRegenerate && (
                <>
                  <button className="textbtn" title={t("已经做过的操作不会撤销", "Actions already taken won't be undone")} onClick={onRegenerate}>
                    <Icon name="retry" size={13} /> {t("重新生成", "Regenerate")}
                  </button>
                  <span className="muted small">{t("已经做过的操作不会撤销", "Actions already taken won't be undone")}</span>
                </>
              )}
            </div>
          )}
        </div>
      )}
    </>
  );
}

// 上下文压缩断点（P-002）：上面是完整的原文，照常往上翻；点开看 Agent 从这里起带着的摘要
function CompactionDivider({ summary }: { summary: string }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="compaction">
      <button className="compaction-bar" onClick={() => setOpen(!open)} aria-expanded={open}>
        <span className="compaction-rule" />
        <span className="compaction-label">{t("已自动压缩早期上下文", "Earlier context compacted automatically")}</span>
        <span className={`compaction-chevron${open ? " open" : ""}`}><Icon name="chevron" size={12} /></span>
        <span className="compaction-rule" />
      </button>
      {open && (
        <div className="compaction-body">
          <div className="muted small">
            {t("上面的对话原文都还在；从这里起 Agent 只带着这份摘要和之后的消息继续。",
              "The full conversation above is still here. From this point the Agent continues with only this summary and later messages.")}
          </div>
          <Markdown text={summary} />
        </div>
      )}
    </div>
  );
}

// 用户消息下面的附件：图片是缩略图，其它是一行文件名；点开新标签页看原件
function SentFiles({ files }: { files: SentAttachment[] }) {
  if (files.length === 0) {
    return null;
  }
  return (
    <div className="msgfiles">
      {files.map((file) => file.image
        ? (
          <a key={file.id} className="msgimg" href={file.url} target="_blank" rel="noopener noreferrer" title={file.name}>
            <img src={file.url} alt={file.name} loading="lazy" />
          </a>
        )
        : (
          <a key={file.id} className="msgfile" href={file.url} target="_blank" rel="noopener noreferrer" title={file.name}>
            <Icon name="file" size={14} /> <span>{file.name}</span>
          </a>
        ))}
    </div>
  );
}

function LiveStatus({ activity, since, onStop }: { activity: Activity | null; since: string | null; onStop?: () => void }) {
  const now = useNow();
  const took = elapsed(since, now);
  return (
    <div className="livestatus">
      <Spinner />
      <span>{activityText(activity)}…</span>
      {took && <span className="muted">{took}</span>}
      {onStop && <button className="textbtn danger" onClick={onStop}><Icon name="stop" size={12} /> {t("停止", "Stop")}</button>}
    </div>
  );
}

function useNow(): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, []);
  return now;
}

function lastUserAt(messages: ChatMessage[]): string | null {
  for (let i = messages.length - 1; i >= 0; i--) {
    if (messages[i].role === "user") {
      return messages[i].at;
    }
  }
  return null;
}

function Time({ at }: { at: string | null }) {
  if (!at) {
    return null;
  }
  const date = new Date(at);
  if (Number.isNaN(date.getTime())) {
    return null;
  }
  const hm = date.toLocaleTimeString(locale(), { hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  const today = date.toDateString() === new Date().toDateString();
  const day = getLang() === "en" ? `${date.toLocaleDateString(locale(), { month: "short", day: "numeric" })},`
    : `${date.getMonth() + 1}月${date.getDate()}日`;
  return <time className="muted small" dateTime={at}>{today ? hm : `${day} ${hm}`}</time>;
}
