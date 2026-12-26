import { useCallback, useEffect, useState } from "react";
import { api, ApiError, awaitingSubmit, errorText, type Attachment, type ChatMessage, type JobView, type SentAttachment, type SessionView } from "../api";
import { ChatSkeleton } from "../chat/ChatSkeleton";
import { Composer } from "../chat/Composer";
import { readDraft, writeDraft } from "../chat/draft";
import { Icon } from "../chat/icons";
import { MessageList } from "../chat/MessageList";
import { SubRunsProvider, useSubRuns } from "../chat/SubRuns";
import { useAttachments } from "../chat/useAttachments";
import { useLiveUpdates } from "../chat/useLiveUpdates";
import { go } from "../route";
import { t } from "../i18n";
import { RenameTitle } from "../RenameTitle";
import { ResizablePanel } from "../ResizeHandle";
import { shell } from "../shell";
import { JobState, SubmitConfirm } from "../status";
import { toast } from "../toast";

const RESUME_DESKTOP = "请先重新观察当前窗口，保留我的改动，只完成剩下的任务。";

// 对话视图（C006-front）：整屏高度，中间是消息流，底部固定输入框，右侧是这个 Session 涉及的岗位（可收起）
export default function SessionPage({ id, onChanged }: { id: string; onChanged?: () => Promise<void> }) {
  const [view, setView] = useState<SessionView | null>(null);
  const [error, setError] = useState<string | null>(null);
  // 这个 Session 删掉了（或者从来没有）：404（C013）
  const [gone, setGone] = useState(false);
  const [text, setText] = useState(() => readDraft(id));
  const [pending, setPending] = useState<{
    text: string; failed: boolean; attachments: SentAttachment[]; desktop: boolean; queue: boolean;
  } | null>(null);
  // 只在发送前临时改模式。运行中和刷新后以这个 Session 的后端记录为准。
  const [desktopChoice, setDesktopChoice] = useState<boolean>();
  const [jobsOpen, setJobsOpen] = useState(() => window.matchMedia("(min-width: 1100px)").matches);

  const load = useCallback(async () => {
    try {
      setView(await api.session(id));
      setError(null);
    } catch (e) {
      if (e instanceof ApiError && e.status === 404) {
        setGone(true);
      }
      setError(errorText(e));
    }
  }, [id]);

  useEffect(() => {
    void load();
  }, [load]);

  const running = view?.status === "running";
  const sending = !!pending && !pending.failed;
  const heldQueue = !!view?.desktopPaused && !!view.queued?.length;
  const desktop = running || heldQueue ? !!view?.desktop : !!view?.desktopAvailable && (desktopChoice ?? view.desktop);
  const stopping = running && !!view?.desktopPaused;
  const sse = useLiveUpdates({ session: id }, running, load);
  const subruns = useSubRuns({ session: id });
  const upload = useCallback((file: File) => api.sessionAttachment(id, file), [id]);
  const attach = useAttachments(upload);

  useEffect(() => {
    document.title = view ? `${view.session.title} · JobApply` : "JobApply";
    return () => {
      document.title = "JobApply";
    };
  }, [view?.session.title]);

  function edit(next: string) {
    setText(next);
    writeDraft(id, next);
  }

  // 附件已经上传好，这里只带编号；重发、重试时沿用那一条的附件
  // queue（P-004）：运行中排队，本轮结束后发出；否则运行中是插话（C010）
  async function send(message: string, files: SentAttachment[], fromComposer: boolean, queue = false) {
    const body = message.trim();
    if (!body && files.length === 0) {
      return;
    }
    const attempt = { text: body, failed: false, attachments: files, desktop, queue };
    setPending(attempt);
    if (fromComposer) {
      edit("");
      attach.clear();
    }
    try {
      setView(await api.sendMessage(id, body, files.map((f) => f.id), queue, desktop));
      setDesktopChoice(undefined);
      setPending(null);
    } catch (e) {
      // 请求可能已经送到，不给本机操作提供原样重放的入口。
      if (desktop && (!(e instanceof ApiError) || e.status >= 500)) {
        setPending(null);
        toast(t(`发送结果未知，请先核对对话和窗口。（${describe(e)}）`,
          `Not sure if this was sent. Check the chat and the window first. (${describe(e)})`), "error");
        void load();
        return;
      }
      setPending({ ...attempt, failed: true });
      toast(describe(e), "error");
    }
  }

  // 打断并发送（C010）：先请这次运行停下，再发；后端跑完时把还没看到的这条接着跑
  async function interrupt() {
    try {
      await api.stopSession(id);
    } catch (e) {
      toast(describe(e), "error");
      return;
    }
    await send(text, attach.ready.map(sent), true);
  }

  const sent = (file: Attachment): SentAttachment => ({
    id: file.id, name: file.name, contentType: file.contentType, image: file.image,
    url: api.sessionAttachmentUrl(id, file.id),
  });

  async function act(action: () => Promise<SessionView>) {
    try {
      setView(await action());
    } catch (e) {
      toast(describe(e), "error");
    }
  }

  if (gone) {
    return (
      <div className="pad">
        <h2>{t("会话已删除", "Chat deleted")}</h2>
        <p className="muted">{t("这个 Session 已经删除（挪进了 storage/.trash/），或者不存在。它发现的岗位还在 Project 里。",
          "This Session was deleted (moved to storage/.trash/) or doesn't exist. The jobs it found are still in the Project.")}</p>
        <button className="linkbtn" onClick={() => go({ kind: "global" })}>{t("回到全局", "Back to all Projects")}</button>
      </div>
    );
  }
  if (!view) {
    return error ? <p className="error pad">{error}</p> : <ChatSkeleton />;
  }
  const lastUser = [...view.messages].reverse()
    .find((m): m is Extract<ChatMessage, { role: "user" }> => m.role === "user") ?? null;
  const failure = view.status === "interrupted" ? view.error ?? t("上一轮没跑完就中断了。", "The last turn was interrupted before it finished.") : view.error;
  const resume = desktop && !running && (view.desktopPaused || (view.desktop && !!failure));
  const canReplay = !desktop && !view.desktop;
  const stop = () => void act(() => api.stopSession(id));
  const placeholder = !desktop ? t("例如：按我的简历找上海的后端校招 / 核验一下第一个 / 投这两个",
      "e.g. Find new-grad backend jobs in Shanghai that fit my resume / verify the first one / apply to these two")
    : resume ? t("说明改动或新的要求，发送后继续", "Describe what changed or what you need, then send to continue")
    : running ? t("补充要求或纠正操作", "Add a request or correct the Agent")
    : t("例如：在文本编辑中新建一份面试清单，先别保存", "e.g. Create an interview checklist in TextEdit, but don't save it yet");

  return (
    <div className="chatpage">
      <div className="chatmain">
        <header className="chathead" onMouseDown={(e) => {
          if (e.button === 0 && shell.available() && e.target === e.currentTarget) {
            shell.startDrag();
          }
        }}>
          <div className="chathead-t">
            <RenameTitle value={view.session.title}
              onSave={async (title) => setView(await api.renameSession(id, title))} />
            <span className="muted small">
              {view.session.project}
              {view.session.tags.map((tag) => <span key={tag} className={`chip tagc ${tag}`}>{tag}</span>)}
              {sse.reconnecting && <span className="reconnecting" title={t("和后端的推送断开了，正在自动重连", "Lost the live connection to the backend; reconnecting automatically")}>{t("重新连接中…", "Reconnecting…")}</span>}
            </span>
          </div>
          <button className="iconbtn labeled" aria-expanded={jobsOpen} onClick={() => setJobsOpen(!jobsOpen)}
            title={jobsOpen ? t("收起岗位面板", "Hide jobs panel") : t("展开岗位面板", "Show jobs panel")}>
            <Icon name="panel" size={15} /> {t("岗位", "Jobs")} {view.jobs.length}
          </button>
        </header>
        {error && <p className="error small pad">{t("刷新失败：", "Couldn't refresh: ")}{error}</p>}
        <SubRunsProvider runs={subruns}>
        <MessageList messages={view.messages} running={running} jobs={view.jobs}
          activity={sse.activity !== undefined ? sse.activity : view.activity} streaming={sse.streaming}
          pending={pending}
          inserted={view.inserted ?? []}
          queued={view.queued ?? []}
          onUnqueue={(index) => void act(() => api.unqueueSession(id, index))}
          onResend={pending && pending.desktop === desktop && !stopping
            ? () => void send(pending.text, pending.attachments, false, pending.queue) : undefined}
          error={failure}
          onRetry={lastUser && canReplay ? () => void send(lastUser.text, lastUser.attachments ?? [], false) : undefined}
          onRegenerate={canReplay ? () => void act(() => api.regenerate(id)) : undefined}
          empty={
            // 新建的 Session 是空白对话（C005-fix 开场）：一行固定提示，项目状态看 Project 主页
            <div className="emptychat">
              <span className="brand-badge" aria-hidden="true">J</span>
              <h2>{desktop ? t("想在哪个应用里做什么？", "What should I do, and in which app?")
                : t("准备开始这一轮调研与投递", "Ready to research and apply")}</h2>
              <p className="muted">{desktop ? t("说出应用名称和任务。你可以随时停止操作，接管鼠标和键盘。",
                "Name the app and the task. You can stop at any time and take back the mouse and keyboard.")
                : t("说说想找什么岗位、投哪几个，或者更新一下面试情况。",
                  "Tell me what jobs you want, which ones to apply to, or how your interviews are going.")}</p>
            </div>
          } />
        </SubRunsProvider>
        <div className="composerwrap">
          {view.jobs.filter(awaitingSubmit).map((job) => <SubmitConfirm key={job.id} job={job} onDone={load} />)}
          {view.desktopAvailable && !running && (
            <div className="composerhint desktopbar">
              <span className="interject" role="group" aria-label={t("任务类型", "Task type")}>
                <button className={!desktop ? "on" : ""} aria-pressed={!desktop} disabled={sending || heldQueue}
                  title={heldQueue ? t("先取消排队的消息，或继续本机操作", "Cancel the queued messages first, or continue desktop control")
                    : t("调研与投递", "Research and applications")}
                  onClick={() => setDesktopChoice(false)}>{t("调研", "Research")}</button>
                <button className={desktop ? "on" : ""} aria-pressed={desktop} disabled={sending}
                  onClick={() => setDesktopChoice(true)}><Icon name="monitor" size={14} /> {t("本机操作", "Desktop control")}</button>
              </span>
              {resume ? (
                <>
                  <span role="status">{view.desktopPaused ? t("已交还控制。", "You have control again. ") : ""}{t("继续前会先查看当前窗口。", "The Agent will look at the current window before continuing.")}</span>
                  <button className="btn-xs primary" disabled={sending || attach.uploading}
                    onClick={() => void send(text.trim() || RESUME_DESKTOP, attach.ready.map(sent), true)}>
                    {text.trim() || attach.ready.length ? t("发送并继续", "Send and continue") : t("继续操作", "Continue")}
                  </button>
                </>
              ) : desktop && <span>{t("模型将查看目标窗口，并操作鼠标和键盘。", "The model will see the target window and control the mouse and keyboard.")}</span>}
            </div>
          )}
          {desktop && running && (
            <div className="composerhint desktopbar">
              <Icon name="monitor" size={15} />
              <span role="status">{stopping ? t("正在交还控制，请稍候…", "Handing back control, please wait…")
                : t("本机操作进行中", "Desktop control in progress")}</span>
              <button className="btn-xs danger" disabled={stopping} onClick={stop}>
                <Icon name="stop" size={14} /> {t("停止并接管", "Stop and take over")}
              </button>
            </div>
          )}
          <Composer value={text} onChange={edit} running={running} disabled={sending || stopping}
            attach={attach}
            onSend={(queue) => void send(text, attach.ready.map(sent), true, queue)}
            context={view.context ?? null}
            onStop={desktop ? undefined : stop}
            onInterrupt={() => void interrupt()}
            sendLabel={resume ? t("发送并继续（Enter）", "Send and continue (Enter)") : undefined}
            placeholder={placeholder} />
        </div>
      </div>
      {jobsOpen && <JobsPanel jobs={view.jobs} session={id} onClose={() => setJobsOpen(false)} onChanged={onChanged} />}
    </div>
  );
}

function JobsPanel({ jobs, session, onClose, onChanged }: {
  jobs: JobView[];
  session: string;
  onClose: () => void;
  onChanged?: () => Promise<void>;
}) {
  // 正在启动工作台的岗位（C021）：按钮显示「启动中…」，避免点两下
  const [starting, setStarting] = useState<string | null>(null);

  // 直接在这个岗位自己的工作台里启动 Agent（C021）：第一轮先做简历匹配与修改建议，不会再往 Session 发消息
  async function startWorkspace(job: JobView) {
    setStarting(job.id);
    try {
      await api.startApplication(job.id, { project: job.project, session });
      await onChanged?.();
      go({ kind: "job", id: job.id });
    } catch (e) {
      // 400 / 409（已经有申请线程、没有岗位链接等）照后端原话显示
      toast(describe(e), "error");
    } finally {
      setStarting(null);
    }
  }

  return (
    <ResizablePanel storageKey="jobapply.sessionPanel.width" label={t("这个 Session 涉及的岗位", "Jobs in this Session")}>
      <div className="ph">
        <h2>{t("这个 Session 涉及的岗位", "Jobs in this Session")}</h2>
        <button className="iconbtn" aria-label={t("收起", "Collapse")} title={t("收起", "Collapse")} onClick={onClose}><Icon name="cross" size={14} /></button>
      </div>
      {jobs.length === 0
        ? <p className="empty">{t("还没有涉及任何岗位。", "No jobs yet.")}</p>
        : (
          <div className="list">
            {jobs.map((job) => (
              <div key={job.id} className="li">
                <div className="t">
                  <div>{job.company} · {job.title}</div>
                  <small>{job.city.join(t("、", ", "))}</small>
                </div>
                <div className="acts">
                  <JobState job={job} compact />
                  {job.application != null || job.leadStatus === "converted"
                    ? (
                      <button className="btn-xs" onClick={() => go({ kind: "job", id: job.id })}>{t("打开工作台", "Open workspace")}</button>
                    )
                    : (
                      <>
                        {/* 计划要求保留「详情」入口：还没开始投递、或者这个岗位现在不能开始（没有链接等）时也能打开它的页面 */}
                        <button className="btn-xs ghost" onClick={() => go({ kind: "job", id: job.id })}>{t("详情", "Details")}</button>
                        {job.canStart && (
                          <button className="btn-xs primary" disabled={starting === job.id}
                            onClick={() => void startWorkspace(job)}>
                            {starting === job.id ? t("启动中…", "Starting…") : t("开始投递", "Start applying")}
                          </button>
                        )}
                      </>
                    )}
                </div>
              </div>
            ))}
          </div>
        )}
    </ResizablePanel>
  );
}

function describe(error: unknown): string {
  return error instanceof ApiError ? t(`${error.status}：${error.message}`, `${error.status}: ${error.message}`) : errorText(error);
}
