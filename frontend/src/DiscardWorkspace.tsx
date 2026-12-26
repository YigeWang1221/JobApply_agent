import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { api, errorText, type WorkspaceSummary } from "./api";
import { t } from "./i18n";
import { toast } from "./toast";

/** 关闭工作台请求超时保护（20 秒） */
const TIMEOUT_MS = 20_000;

function withTimeout<T>(promise: Promise<T>): Promise<T> {
  return Promise.race([
    promise,
    new Promise<T>((_, reject) =>
      setTimeout(() => reject(new Error(t("20 秒没有回应，可能未完成：刷新页面看看，再试一次",
        "No response after 20 seconds, so it may not have finished. Refresh the page, then try again."))), TIMEOUT_MS)),
  ]);
}

export function DiscardWorkspace({
  workspace,
  onClose,
  onDiscarded,
}: {
  workspace: WorkspaceSummary;
  onClose: () => void;
  onDiscarded: () => Promise<void> | void;
}) {
  const [busy, setBusy] = useState(false);
  const [busyAction, setBusyAction] = useState<"workspace" | "job" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const closed = useRef(false);
  const name = `${workspace.company} · ${workspace.title}`;

  const close = useCallback(() => {
    closed.current = true;
    onClose();
  }, [onClose]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        close();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [close]);

  async function handleDiscard(deleteJob: boolean) {
    setBusy(true);
    setBusyAction(deleteJob ? "job" : "workspace");
    setError(null);
    try {
      await withTimeout(api.discardWorkspace(workspace.id, deleteJob));
      toast(deleteJob
        ? t(`已将岗位「${name}」挪进回收站`, `Moved job “${name}” to the trash`)
        : t(`已关闭工作台「${name}」`, `Closed workspace “${name}”`));
      if (!closed.current) {
        onClose();
      }
      await onDiscarded();
    } catch (e) {
      if (closed.current) {
        toast(t(`操作未完成：${errorText(e)}`, `Couldn't finish: ${errorText(e)}`), "error");
        return;
      }
      setError(errorText(e));
      setBusy(false);
      setBusyAction(null);
    }
  }

  const isRunning = workspace.application === "running" || workspace.application === "queued";

  return createPortal(
    <div className="dialogback" onClick={close}>
      <div
        className="dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="discard-title"
        onClick={(e) => e.stopPropagation()}
      >
        <h3 id="discard-title">{t(`关闭工作台「${name}」？`, `Close workspace “${name}”?`)}</h3>
        {isRunning && (
          <p className="dialog-warn">
            {t("申请正在运行中：删除前会先强制停下。", "This application is running. It will be stopped first.")}
          </p>
        )}
        <ul>
          <li>
            {t(<><strong>只关工作台：</strong>清掉填写进度和运行记录、岗位回候选池可重新投递、台账保留</>,
              <><strong>Close workspace only:</strong> clears form progress and run records. The job returns to the lead pool so you can apply again; the tracker is kept.</>)}
          </li>
          <li>
            {t(<><strong>连岗位一起删：</strong>整个岗位进回收站（挪进 storage/.trash/）</>,
              <><strong>Delete the job too:</strong> moves the whole job to the trash (storage/.trash/).</>)}
          </li>
        </ul>
        {error && <p className="error small">{error}</p>}
        <div className="dialog-actions">
          <button onClick={close} autoFocus disabled={busy}>
            {t("取消", "Cancel")}
          </button>
          <button
            className="primary"
            disabled={busy}
            onClick={() => void handleDiscard(false)}
          >
            {busyAction === "workspace" ? t("处理中…", "Working…") : t("只关工作台", "Close workspace only")}
          </button>
          <button
            className="danger-outline"
            disabled={busy}
            onClick={() => void handleDiscard(true)}
          >
            {busyAction === "job" ? t("处理中…", "Working…") : t("连岗位一起删", "Delete the job too")}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

export default DiscardWorkspace;
