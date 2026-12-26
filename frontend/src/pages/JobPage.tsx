import { useCallback, useEffect, useState } from "react";
import { api, awaitingSubmit, type JobDetail, type OutcomeKind, type ReplyBody } from "../api";
import { ChatSkeleton } from "../chat/ChatSkeleton";
import { ContextBar, contextOf, contextTitle, levelNote, levelOf, percentText, shortTokens, useCompactThreshold, useContextPanel } from "../chat/contextUse";
import { eventsUrl, subscribe } from "../chat/eventStream";
import { Composer } from "../chat/Composer";
import { Icon } from "../chat/icons";
import { MessageList } from "../chat/MessageList";
import { readDraft, writeDraft } from "../chat/draft";
import { SubRunsProvider, useSubRuns } from "../chat/SubRuns";
import { useAttachments } from "../chat/useAttachments";
import { useLiveUpdates } from "../chat/useLiveUpdates";
import { ResizablePanel } from "../ResizeHandle";
import { locale, plural, t } from "../i18n";
import { go } from "../route";
import { shell } from "../shell";
import { md } from "../dashboard/metrics";
import { CheckChip, JobState, OUTCOME, OutcomeDialog, phaseText, stageText, SubmitConfirm, VerifiedChip } from "../status";
import { toast } from "../toast";
import { Fold } from "./job/Fold";
import { checkSource, FillSegment, PortalCheckBar } from "./job/Followup";
import { Events, HandTab, ResumeRank, Rounds, StatusNote } from "./job/PanelBlocks";
import { Progress } from "./job/Progress";
import { Files, mergeAttachments, Questions, replyKey } from "./job/ReplyForm";
import { Report } from "./job/Report";
import { describe, shortTime, WAITING } from "./job/shared";

const RESUME_SLOT = /简历|履历|resume|cv/i;

interface ReplyForm {
  key: string;
  answers: Record<string, string>;
  picked: Record<string, string>;
}

// 申请工作台（C005-ui.md「页面」，C006-fix 改成整屏）：和 Session 页同一套布局。中间是 Agent 每一步做了什么，
// 底部输入框就是回复（文字 + 附件）；右栏是现在要你做的事：问题、上传位置、进度（申请状态，C019）、报告、用量、事件。
// Agent 停在最终提交前，不会替你点提交。新内容走 /api/events?job= 推送，断了浏览器自己重连。
// 投递以后（离开 prep，C022）工作台接着是「后续」段：投递段折起来只读，下面是另一段对话，输入框发给后续段的 Agent
export default function JobPage({ id, onChanged }: { id: string; onChanged?: () => Promise<void> }) {
  const [detail, setDetail] = useState<JobDetail | null>(null);
  const [pollError, setPollError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [text, setText] = useState("");
  const [form, setForm] = useState<ReplyForm>({ key: "", answers: {}, picked: {} });
  const [panelOpen, setPanelOpen] = useState(() => window.matchMedia("(min-width: 1100px)").matches);
  // 「更多 → 投递失败… / 不投了…」打开的小框（C024）
  const [outcomeKind, setOutcomeKind] = useState<OutcomeKind | null>(null);

  const load = useCallback(async () => {
    try {
      setDetail(await api.job(id));
      setPollError(null);
    } catch (e) {
      setPollError(describe(e));
    }
  }, [id]);

  useEffect(() => {
    void load();
  }, [load]);

  // 「浏览器连接断开了」从全局的连接状态推出来，而 browser 事件只在全局流里：收到就重读一次。
  // reset（后端重启）后工作台可能还留着旧的上传槽，也要重读（C006-fix-real-run 第 17 条）
  useEffect(() => subscribe(eventsUrl(), (event) => {
    if (event.type === "browser" || event.type === "reset") {
      void load();
    }
  }), [load]);

  const running = detail?.application?.status === "running" || detail?.application?.status === "queued";
  const followupRunning = detail?.followup?.status === "running";
  // 推送里的 activity 只按 Job 分：投递段和后续段不会同时在跑，哪段在跑就是哪段的
  const sse = useLiveUpdates({ job: id }, running || followupRunning, load);
  const subruns = useSubRuns({ job: id });
  const upload = useCallback((file: File) => api.jobAttachment(id, file), [id]);
  const attach = useAttachments(upload);
  const followupUpload = useCallback((file: File) => api.followupAttachment(id, file), [id]);
  const followupAttach = useAttachments(followupUpload);
  // 后续段的输入框草稿存在本地（「该查看了」的「我看了」会预先填好一句，C007）
  const draftId = `followup.${id}`;
  const [followupText, setFollowupTextState] = useState(() => readDraft(draftId));
  useEffect(() => {
    setFollowupTextState(readDraft(draftId));
  }, [draftId]);
  const setFollowupText = (value: string) => {
    setFollowupTextState(value);
    writeDraft(draftId, value);
  };

  useEffect(() => {
    document.title = detail ? `${detail.job.company} · ${detail.job.title} · JobApply` : "JobApply";
    return () => {
      document.title = "JobApply";
    };
  }, [detail?.job.company, detail?.job.title]);

  async function call(action: () => Promise<unknown>): Promise<boolean> {
    setBusy(true);
    try {
      await action();
      await load();
      return true;
    } catch (e) {
      toast(describe(e), "error");
      return false;
    } finally {
      setBusy(false);
    }
  }

  // 直接在这个工作台里启动申请线程（C021）：第一轮先做简历匹配和修改建议，用户在下面回复确认后才会打开页面填表。
  // 不再往 Session 发消息、也不再跳回 Session（和 ApplicationRunner.start 同一条路径）
  async function startWorkspace(job: JobDetail["job"], sessionId: string | null) {
    if (await call(async () => {
      let use = sessionId;
      if (!use) {
        // 记录里的 Session 都删掉了（C013）：新建一个挂在这个 Project 下
        use = (await api.createSession(job.project)).session.id;
      }
      await api.startApplication(job.id, { project: job.project, session: use });
    })) {
      await onChanged?.();
    }
  }

  // 上下文占用（P-004）与明细面板（T04）：hook 要在下面的提前返回之前
  const usage = detail?.application?.usage;
  const contextUse = contextOf(usage?.context, usage?.window, usage?.parts);
  const compactAt = useCompactThreshold();
  const contextPanel = useContextPanel(contextUse);

  if (!detail) {
    return pollError ? <p className="error pad">{pollError}</p> : <ChatSkeleton />;
  }
  const { job, application: status, steps, events } = detail;
  // 发消息用的 Session 由后端挑（记录里的 Session 删了时换成 Project 最新的一个，C013）
  const session = detail.session;
  const discoveredDeleted = !!job.discoveredIn && detail.deletedSessions.includes(job.discoveredIn);
  // 回复申请线程时记它自己的 Session：删掉了后端也接受（申请属于 Job，C013）
  const replyAs = status?.session ?? session;
  // 能不能开始由服务器判断（和后端 start 同一条规则：状态允许、有岗位链接、还没有申请线程）
  const canStart = !status && job.canStart;
  const waiting = !!status && WAITING.has(status.status);
  // 用户确认提交（或不投）以后申请不在 prep 了，就不能再「要求修改」
  const ready = status?.status === "ready" && job.phase === "prep";

  // 同一次等待算一份表单：轮询拿到同样的内容时不重置用户已经填的东西
  const formKey = status ? replyKey(status) : "";
  const questions = waiting ? status?.questions ?? [] : [];
  const slots = waiting ? status?.fileSlots ?? [] : [];
  // C008：简历的上传位置默认选中简历匹配选定的那份（只有一个上传位置时也选它），你仍可改选
  // C004-A-fix：选定的原件删了、或不属于这个 Project 时不预选（候选里没有它）
  const choiceKey = job.resumeChoice?.asset;
  const chosen = choiceKey && (status?.assets ?? []).some((a) => a.key === choiceKey) ? choiceKey : undefined;
  const fresh: ReplyForm = {
    key: formKey, answers: {},
    picked: chosen ? Object.fromEntries(slots.filter((slot) => slots.length === 1 || RESUME_SLOT.test(slot.label))
      .map((slot) => [slot.id, chosen])) : {},
  };
  const current: ReplyForm = form.key === formKey ? form : fresh;
  const answerable = questions.filter((q) => q.fieldClass !== "C");
  const missingAnswers = answerable.filter((q) => q.required && !current.answers[q.id]?.trim());
  const missingFiles = slots.filter((slot) => slot.required !== false && !current.picked[slot.id]);
  // 上传位置可以选的附件：这个申请已经存下的 + 输入框里刚传好的
  const attachable = mergeAttachments(status?.attachments ?? [], attach.ready.map((file) => ({ id: file.id, name: file.name })));

  const lockedReason = !status
    ? t("还没有开始申请", "The application hasn't started")
    : job.phase !== "prep"
      ? t(`这个申请现在是「${phaseText(job)}」，你已经定下了，不用再回复投递段`,
        `This application is now “${phaseText(job)}”. You've already decided, so no reply is needed here.`)
    : running || waiting ? null : t("现在不需要回复", "No reply needed right now");
  // 挡住发送的只有这一条；必填问题没答、上传位置空着都不挡，Agent 会再问（C006-fix 第 5 节、第 6 节）
  const hints = [
    ready && !text.trim() && t("要求修改时写明要改什么", "Say what to change when you ask for changes"),
  ].filter(Boolean) as string[];
  const softHints = [
    missingAnswers.length > 0 && t(`还有 ${missingAnswers.length} 个必填问题没答，Agent 会再问`,
      `${plural(missingAnswers.length, "required question")} unanswered; the Agent will ask again`),
    missingFiles.length > 0 && t(`还有 ${missingFiles.length} 个必填上传位置没选，Agent 会再问`,
      `${plural(missingFiles.length, "required upload")} not chosen; the Agent will ask again`),
  ].filter(Boolean) as string[];

  // queue（P-004）：运行中排队，本轮结束后发出；否则运行中是插话（C010）
  async function send(queue = false) {
    if (!status || !replyAs) {
      toast(t("这个申请没有 Session", "This application has no Session"), "error");
      return;
    }
    const filled = Object.fromEntries(
      answerable.filter((q) => current.answers[q.id]?.trim()).map((q) => [q.id, current.answers[q.id].trim()]),
    );
    if (running) {
      // 运行中插话（C010）/ 排队（P-004）：只发这一句，附件留在输入框里等它停下再发
      if (await call(() => api.reply(job.id, { session: replyAs, text: text.trim(), ...(queue ? { queue } : {}) }))) {
        setText("");
      }
      return;
    }
    const files = attach.ready.map((file) => file.id);
    const body: ReplyBody = {
      session: replyAs,
      ...(text.trim() ? { text: text.trim() } : {}),
      ...(Object.keys(filled).length > 0 ? { answers: filled } : {}),
      ...(status.status === "waiting_user" && slots.length > 0
        ? { files: slots.map((slot) => current.picked[slot.id] ?? "") }
        : {}),
      ...(files.length > 0 ? { attachments: files } : {}),
    };
    if (await call(() => api.reply(job.id, body))) {
      setText("");
      attach.clear();
    }
  }

  const followup = detail.followup ?? null;

  async function sendFollowup(queue = false) {
    const files = followupAttach.ready.map((file) => file.id);
    if (await call(() => api.followupMessage(job.id, followupText.trim(), files, queue))) {
      setFollowupText("");
      followupAttach.clear();
    }
  }

  return (
    <div className="chatpage">
      {outcomeKind && (
        <OutcomeDialog job={job} kind={outcomeKind} onClose={() => setOutcomeKind(null)}
          onDone={async () => {
            await load();
            await onChanged?.();
          }} />
      )}
      <SubRunsProvider runs={subruns}>
      <div className="chatmain">
        <header className="chathead" onMouseDown={(e) => {
          if (e.button === 0 && shell.available() && e.target === e.currentTarget) {
            shell.startDrag();
          }
        }}>
          <div className="chathead-t">
            <h1>{job.company} · {job.title}</h1>
            <span className="muted small headmeta">
              {[job.city.join(t("、", ", ")), job.type, job.site].filter(Boolean).join(" · ")}
              {followup && (
                <span title={t("投递以后，工作台接着是后续段", "After you apply, the workspace continues with follow-up")}>
                  {t("阶段：", "Stage: ")}{stageText(job)} <CheckChip job={job} />
                </span>
              )}
              {followup && job.phase !== "closed" && (job.lastCheckedAt || job.nextCheckAt) && (
                <span title={t("最近一次查看申请状态，和下次该查看的日子", "When the status was last checked, and when to check next")}>
                  {t("最近查看", "Last checked")} {md(job.lastCheckedAt)}{checkSource(job) && t(`（${checkSource(job)}）`, ` (${checkSource(job)})`)} · {t("下次", "Next")} {md(job.nextCheckAt)}
                </span>
              )}
              {job.resumeChoice?.file && <span title={t("按这个岗位排名选定的简历", "The resume chosen by ranking for this job")}>{t("拟用简历：", "Resume: ")}{job.resumeChoice.file}</span>}
              {job.url && <a href={job.url} target="_blank" rel="noreferrer">{t("岗位链接", "Job link")}</a>}
              {job.officialUrl && <a href={job.officialUrl} target="_blank" rel="noreferrer">{t("官方链接", "Official link")}</a>}
              {sse.reconnecting && <span className="reconnecting" title={t("和后端的推送断开了，正在自动重连", "Lost the live connection to the backend; reconnecting automatically")}>{t("重新连接中…", "Reconnecting…")}</span>}
              {/* 次要入口收进「更多」（C023-A）：头部只留一个实心主按钮 */}
              <details className="moremenu">
                <summary className="linkbtn ghost">{t("更多", "More")}</summary>
                <div className="menu" onClick={(e) => e.currentTarget.closest("details")?.removeAttribute("open")}>
                  <button className="ghost" onClick={() => go({ kind: "global", project: job.project })}>{t("回到 Project", "Back to Project")}</button>
                  {job.discoveredIn && !discoveredDeleted && (
                    <button className="ghost" onClick={() => go({ kind: "session", id: job.discoveredIn! })}>{t("发现它的 Session", "Session that found it")}</button>
                  )}
                  {discoveredDeleted && <span className="muted small" title={t(`发现它的 Session（${job.discoveredIn}）已经删除，岗位留着`,
                    `The Session that found it (${job.discoveredIn}) was deleted; the job is kept`)}>{t("会话已删除", "Chat deleted")}</span>}
                  {job.phase !== "closed" && job.leadStatus !== "closed" && job.leadStatus !== "skipped" && (
                    <>
                      <button className="ghost" title={t("想投、但投不成（站点拒收、重复投递、名额满……），手动写原因",
                        "You wanted to apply but couldn't (rejected by the site, duplicate, quota reached…). You write the reason.")}
                        onClick={() => setOutcomeKind("apply_failed")}>{t("投递失败…", "Application failed…")}</button>
                      <button className="ghost" title={t("你决定不投 / 不再继续，手动写原因", "You decided not to apply or continue. You write the reason.")}
                        onClick={() => setOutcomeKind("gave_up")}>{t("不投了…", "Give up…")}</button>
                      <button className="ghost" title={t("岗位已下线 / 停止招聘", "The posting is closed or no longer hiring")}
                        onClick={() => void call(() => api.postingClosed(job.id))}>{t("岗位下线了", "Posting closed")}</button>
                    </>
                  )}
                </div>
              </details>
            </span>
            {/* 结束了（C024）：结局、原因原话、时间；用户记的投递失败 / 不投了可以撤销 */}
            {job.phase === "closed" && (
              <p className="endnote">
                <b>{t("已结束", "Closed")} · {OUTCOME[job.label.split(":")[1] ?? ""] ?? job.label}</b>
                {job.outcomeReason && <span className="reason" title={job.outcomeReason}>{t("原因：", "Reason: ")}{job.outcomeReason}</span>}
                {job.closedAt && <span className="muted">{shortTime(job.closedAt)}</span>}
                {job.canReopen && (
                  <button className="linkbtn" disabled={busy} title={t("回到记之前的状态", "Go back to the previous state")}
                    onClick={() => void call(async () => {
                      await api.reopen(job.id);
                      toast(t(`${job.company} · ${job.title}：已撤销，回到之前的状态`,
                        `${job.company} · ${job.title}: undone, back to the previous state`));
                      await onChanged?.();
                    })}>{t("撤销", "Undo")}</button>
                )}
              </p>
            )}
          </div>
          <div className="row nowrap">
            <VerifiedChip verified={job.verified} />
            <JobState job={job} compact noCheck />
            {!status && (
              <button className="primary" disabled={busy || !canStart}
                title={!canStart ? t("这个岗位现在不能开始申请", "You can't start this application right now") : undefined}
                onClick={() => void startWorkspace(job, session)}>
                {t("开始申请", "Start application")}
              </button>
            )}
            <button className={`iconbtn labeled${waiting && !panelOpen ? " attn" : ""}`} aria-expanded={panelOpen}
              onClick={() => setPanelOpen(!panelOpen)} title={panelOpen ? t("收起右栏", "Hide right panel") : t("展开右栏", "Show right panel")}>
              <Icon name="panel" size={15} /> {t("要你做的事", "Your to-dos")}
            </button>
          </div>
        </header>
        {pollError && <p className="error small pad">{t("刷新失败：", "Couldn't refresh: ")}{pollError}</p>}
        {followup ? (
          <>
            <MessageList messages={followup.messages} running={followupRunning} jobs={[job]}
              inserted={followup.inserted ?? []} error={followup.error}
              queued={followup.queued ?? []}
              onUnqueue={(index) => void call(() => api.unqueueFollowup(job.id, index))}
              activity={sse.activity !== undefined ? sse.activity : followup.activity} streaming={sse.streaming}
              onStop={() => void call(() => api.stopFollowup(job.id))}
              before={<FillSegment steps={steps} job={job}
                check={<PortalCheckBar job={job} busy={busy} call={call}
                  latest={subruns.filter((r) => r.mode === "portal-check" && r.job === job.id).pop() ?? null} />} />}
              empty={
                <p className="muted small">{t(<>现在是「{phaseText(job)}」。在这里接着聊：收到的笔试 / OA 题、面试准备、面完的情况。
                  Agent 会把轮次和复盘记下来，题目进题库，别的工作台以后也用得上。</>,
                  <>Now at “{phaseText(job)}”. Continue here with assessment / OA questions, interview prep, or how an interview went.
                  The Agent records rounds and reviews, and adds questions to the question bank for other workspaces to use.</>)}</p>
              } />
            <div className="composerwrap">
              <Composer value={followupText} onChange={setFollowupText} running={followupRunning} disabled={busy}
                attach={followupAttach}
                onSend={(queue) => void sendFollowup(queue)}
                onStop={() => void call(() => api.stopFollowup(job.id))}
                onInterrupt={() => void call(async () => {
                  await api.stopFollowup(job.id);
                  await api.followupMessage(job.id, followupText.trim());
                  setFollowupText("");
                })}
                placeholder={followupRunning
                  ? t("Agent 正在做，可以随时插话，它下一步会看到", "The Agent is working. Interject any time; it sees your message at its next step.")
                  : t("说说进展（「收到 OA，周五截止」「一面问了…」），贴题目，或者让它帮你准备面试；可以附文件和截图",
                    "Share an update (“Got an OA, due Friday”, “First round asked…”), paste questions, or ask for interview prep. You can attach files and screenshots.")} />
            </div>
          </>
        ) : (
        <>
        <MessageList messages={steps} running={running} jobs={[job]} inserted={status?.inserted ?? []}
          queued={status?.queued ?? []}
          onUnqueue={(index) => void call(() => api.unqueueReply(job.id, index))}
          activity={sse.activity !== undefined ? sse.activity : detail.activity} streaming={sse.streaming}
          onStop={() => void call(() => api.stop(job.id))}
          empty={
            <div className="emptychat">
              <span className="brand-badge" aria-hidden="true">J</span>
              <h2>{t("还没有开始申请", "Application not started")}</h2>
              <p className="muted">{t("点上面的「开始申请」，Agent 先在这个工作台里匹配简历、给出修改建议，你确认后再打开岗位页填表，停在最终提交前。最终提交由你自己点。",
                "Click “Start application” above. The Agent first matches your resume and suggests edits here. Once you confirm, it opens the job page, fills in the form and stops before the final submit. You click submit yourself.")}</p>
              {!status && !canStart && <p className="muted small">{t("这个岗位现在不能开始申请", "You can't start this application right now")}</p>}
            </div>
          } />
        <div className="composerwrap">
          {waiting && hints.length + softHints.length > 0 && (
            <p className="composerhint">{[...hints, ...softHints].join(" · ")}</p>
          )}
          <Composer value={text} onChange={setText} running={running} disabled={busy}
            attach={attach} allowEmpty={!ready && !running} blocked={hints.length > 0} lockedReason={lockedReason}
            sendLabel={ready ? t("要求修改", "Request changes") : status?.status === "failed" ? t("重试", "Retry") : t("回复，继续", "Reply and continue")}
            onSend={(queue) => void send(queue)}
            onStop={() => void call(() => api.stop(job.id))}
            onInterrupt={replyAs ? () => void call(async () => {
              await api.stop(job.id);
              await api.reply(job.id, { session: replyAs, text: text.trim() });
              setText("");
            }) : undefined}
            placeholder={running
              ? t("Agent 正在做，可以随时插话（例如「先别填这个，改成…」），它下一步会看到",
                "The Agent is working. Interject any time (e.g. “Don't fill this in yet, change it to…”); it sees your message at its next step.")
              : ready ? t("要修改时写明要改什么", "To request changes, say what to change")
              : t("回复 Agent（可选，例如「登录好了」），可以附文件和截图", "Reply to the Agent (optional, e.g. “I'm signed in”). You can attach files and screenshots.")} />
          {ready && <p className="privacy composerhint">{t("修改说明原文会记进过程日志（run-log.jsonl），不要写个人信息。",
            "Your change request is saved as is in the run log (run-log.jsonl). Don't include personal information.")}</p>}
        </div>
        </>
        )}
      </div>
      </SubRunsProvider>
      {panelOpen && (
        <ResizablePanel storageKey="jobapply.jobPanel.width" label={t("现在要你做的事", "What you need to do now")}>
          <div className="ph">
            <h2>{ready ? t("停在提交前：请你审阅", "Stopped before submitting: please review")
              : status?.status === "failed" ? t("出错了", "Error") : t("现在要你做的事", "What you need to do now")}</h2>
            <button className="iconbtn" aria-label={t("收起", "Collapse")} title={t("收起", "Collapse")} onClick={() => setPanelOpen(false)}>
              <Icon name="cross" size={14} />
            </button>
          </div>
          <StatusNote status={status} job={job} />
          {awaitingSubmit(job) && !running && <SubmitConfirm job={job} onDone={load} />}
          {/* 下面每块同一种折叠头（C023-E）：要你现在做的默认展开，做完的、参考性的默认折起 */}
          {questions.length > 0 && (
            <Fold title={t("要你回答", "Questions for you")} open variant="action"
              meta={<>{t(`${questions.length} 个`, `${questions.length}`)}{missingAnswers.length > 0 && <span className="warn"> · {t("必填没答", "Required left:")} {missingAnswers.length}</span>}</>}>
              <Questions questions={questions} answers={current.answers}
                setAnswers={(answers) => setForm({ ...current, answers })} />
            </Fold>
          )}
          {slots.length > 0 && (
            <Fold title={t("上传位置", "Uploads")} open variant="action"
              meta={<>{t(`${slots.length} 个 · 已选`, `${slots.length} · Chosen:`)} {slots.filter((slot) => current.picked[slot.id]).length}</>}>
              <Files project={job.project} slots={slots} offered={status?.assets ?? null} attachments={attachable} picked={current.picked}
                setPicked={(update) => setForm((old) => {
                  const base = old.key === formKey ? old : fresh;
                  return { ...base, picked: update(base.picked) };
                })} />
            </Fold>
          )}
          <Rounds jobId={job.id} rounds={job.rounds ?? []} />
          <ResumeRank choice={job.resumeChoice ?? null} />
          <Progress state={status?.state ?? null} />
          {status && <HandTab jobId={job.id} />}
          {status && (ready || status.report) && (
            <Fold title={t("填写报告", "Fill-in report")} open={ready} meta={status.report === "final" ? t("定稿", "Final") : status.report === "draft" ? t("草稿", "Draft") : null}>
              <Report jobId={job.id} version={`${status.status}:${status.usage?.toolCalls ?? 0}:${status.round ?? 1}`} />
            </Fold>
          )}
          {status?.usage && (
            <Fold title={t("用量", "Usage")} remember="usage" open={false}
              meta={[
                contextUse && t(`上下文 ${percentText(contextUse)}`, `Context ${percentText(contextUse)}`),
                `${t("工具", "Tools")} ${status.usage.toolCalls.toLocaleString(locale())}`,
                `${t("模型", "Model")} ${status.usage.modelCalls.toLocaleString(locale())}`,
                t(`token ${status.usage.tokens.toLocaleString(locale())}`, `${shortTokens(status.usage.tokens)} tokens`),
              ].filter(Boolean).join(" · ")}>
              {/* 上下文占用（P-004）：最近一次调模型发出的上下文 / 模型窗口，到阈值自动压缩；还没调过模型时不显示。点开看明细（T04） */}
              {contextUse && (
                <button ref={contextPanel.anchor} type="button" className={`ctxcard ${levelOf(contextUse, compactAt)}`}
                  title={contextPanel.open ? undefined : contextTitle(contextUse, compactAt)} aria-expanded={contextPanel.open}
                  onClick={contextPanel.toggle}>
                  <div className="ctxcard-h">
                    <span className="muted small">{t("上下文", "Context")}</span>
                    <span><strong>{shortTokens(contextUse.tokens)}</strong> / {shortTokens(contextUse.window)} · {percentText(contextUse)}</span>
                  </div>
                  <ContextBar use={contextUse} />
                  <span className="muted small">{levelNote(contextUse, compactAt)}</span>
                </button>
              )}
              {contextPanel.panel}
              <div className="stats">
                <div><strong>{status.usage.toolCalls.toLocaleString(locale())}</strong><span className="muted small">{t("工具调用", "Tool calls")}</span></div>
                <div><strong>{status.usage.modelCalls.toLocaleString(locale())}</strong><span className="muted small">{t("模型调用", "Model calls")}</span></div>
                <div><strong>{status.usage.tokens.toLocaleString(locale())}</strong><span className="muted small">{t("token", "Tokens")}</span></div>
              </div>
            </Fold>
          )}
          <Events events={events} />
        </ResizablePanel>
      )}
    </div>
  );
}
