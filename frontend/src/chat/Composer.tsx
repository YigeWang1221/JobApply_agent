import { useEffect, useLayoutEffect, useRef, useState } from "react";
import type { ContextUse } from "../api";
import { t } from "../i18n";
import { ContextMeter } from "./contextUse";
import { Icon, Spinner } from "./icons";
import { INTERJECT_MODE_KEY, readInterjectMode, writeInterjectMode, type InterjectMode } from "./interjectMode";
import { formatSize, type AttachmentsState, type PendingFile } from "./useAttachments";

const MAX_HEIGHT = 8 * 25; // 约 8 行

// 底部输入框：随内容长高；Enter 发送，Shift+Enter 换行，输入法组字时 Enter 不发送。
// 运行中也能发（C010）：发出的话插进这次运行，Agent 下一步看到；旁边留着停止，给了 onInterrupt 时还有「打断并发送」。
// 运行中发送有两种方式（P-004），旁边的小切换选：插话（steer）或排队（queue：本轮结束后作为新消息发出）；
// 选择记在 localStorage（jobapply.interjectMode），onSend 收到 queue=true 表示这条要排队。
// 给了 context 时输入框旁显示上下文占用（P-004）。
// 给了 attach 才能附文件（C006-fix）：回形针选、拖进来、粘贴截图；上传中不能发送；只有附件没有文字也能发
export function Composer({
  value, onChange, onSend, onStop, onInterrupt, running, disabled, placeholder, attach, allowEmpty, blocked, lockedReason,
  sendLabel = t("发送（Enter）", "Send (Enter)"), context,
}: {
  value: string;
  onChange: (text: string) => void;
  // queue：运行中且选了「排队」时为 true
  onSend: (queue: boolean) => void;
  // 本机操作时，父页面把停止入口放在输入框上方的接管栏
  onStop?: () => void;
  // 先停下这次运行，再按这条消息开始（C010）
  onInterrupt?: () => void;
  running: boolean;
  disabled?: boolean;
  placeholder?: string;
  attach?: AttachmentsState;
  // 没有文字也没有附件时也能发（申请工作台的「回复，继续」）
  allowEmpty?: boolean;
  // 页面自己的条件没满足（例如必填问题没答），页面负责写原因
  blocked?: boolean;
  // 现在不能输入：输入框禁用，占位文字写原因
  lockedReason?: string | null;
  sendLabel?: string;
  // 当前上下文占用；没有数据时不显示
  context?: ContextUse | null;
}) {
  const box = useRef<HTMLTextAreaElement>(null);
  const picker = useRef<HTMLInputElement>(null);
  const [dragging, setDragging] = useState(false);
  const [mode, setModeState] = useState<InterjectMode>(readInterjectMode);
  // 设置「通用」页改默认值时（同窗口会手动派发 storage 事件）、开始一次运行时重新读一次
  useEffect(() => {
    setModeState(readInterjectMode());
    const sync = (e: StorageEvent) => {
      if (e.key === INTERJECT_MODE_KEY || e.key === null) {
        setModeState(readInterjectMode());
      }
    };
    window.addEventListener("storage", sync);
    return () => window.removeEventListener("storage", sync);
  }, [running]);
  const setMode = (next: InterjectMode) => {
    setModeState(next);
    writeInterjectMode(next);
  };
  const queue = running && mode === "queue";
  useLayoutEffect(() => {
    const el = box.current;
    if (el) {
      el.style.height = "auto";
      el.style.height = `${Math.min(el.scrollHeight, MAX_HEIGHT)}px`;
    }
  }, [value]);

  const locked = !!lockedReason;
  const hasContent = value.trim().length > 0 || (attach?.ready.length ?? 0) > 0;
  const canSend = !disabled && !locked && !blocked && !attach?.uploading && (allowEmpty || hasContent);
  const canAttach = !!attach && !locked;

  return (
    <div className={`composer${dragging ? " dragging" : ""}${locked ? " locked" : ""}`}
      onDragOver={(e) => {
        if (canAttach && e.dataTransfer.types.includes("Files")) {
          e.preventDefault();
          setDragging(true);
        }
      }}
      onDragLeave={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) {
          setDragging(false);
        }
      }}
      onDrop={(e) => {
        if (!canAttach) {
          return;
        }
        e.preventDefault();
        setDragging(false);
        attach.add(Array.from(e.dataTransfer.files));
      }}>
      {attach && attach.items.length > 0 && (
        <div className="attachrow">
          {attach.items.map((item) => <AttachChip key={item.key} item={item} onRemove={() => attach.remove(item.key)} />)}
        </div>
      )}
      <div className="composerrow">
        {attach && (
          <>
            <button className="iconbtn clipbtn" title={t("附文件或图片（也可以拖进来、粘贴截图）", "Attach files or images (or drag them in, or paste a screenshot)")}
              aria-label={t("附文件", "Attach files")}
              disabled={!canAttach} onClick={() => picker.current?.click()}>
              <Icon name="clip" size={17} />
            </button>
            <input ref={picker} type="file" multiple hidden
              onChange={(e) => {
                attach.add(Array.from(e.target.files ?? []));
                e.target.value = "";
              }} />
          </>
        )}
        <textarea ref={box} rows={1} value={value} placeholder={lockedReason ?? placeholder} disabled={locked}
          onChange={(e) => onChange(e.target.value)}
          onPaste={(e) => {
            const files = Array.from(e.clipboardData.files);
            if (canAttach && files.length > 0) {
              e.preventDefault();
              attach.add(files);
            }
          }}
          onKeyDown={(e) => {
            if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing && e.keyCode !== 229) {
              e.preventDefault();
              if (canSend) {
                onSend(queue);
              }
            }
          }} />
        {context && <ContextMeter use={context} />}
        {running && (
          <span className="interject" role="group" aria-label={t("运行中发送的方式", "How to send while the Agent is working")}>
            <button className={mode === "steer" ? "on" : ""} aria-pressed={mode === "steer"}
              title={t("插话：Agent 下一步就会看到", "Interject: the Agent sees it at its next step")} onClick={() => setMode("steer")}>{t("插话", "Interject")}</button>
            <button className={mode === "queue" ? "on" : ""} aria-pressed={mode === "queue"}
              title={t("排队：等这一轮做完，再作为新消息发出", "Queue: send it as a new message when this turn finishes")} onClick={() => setMode("queue")}>{t("排队", "Queue")}</button>
          </span>
        )}
        {running && onInterrupt && canSend && (
          <button className="textbtn" title={t("停下现在做的，马上按这条做", "Stop the current work and act on this message now")} onClick={onInterrupt}>{t("打断并发送", "Interrupt and send")}</button>
        )}
        {running && onStop && <button className="sendbtn stop" title={t("停止", "Stop")} aria-label={t("停止", "Stop")} onClick={onStop}><Icon name="stop" size={14} /></button>}
        <button className="sendbtn"
          title={attach?.uploading ? t("附件还在上传", "Attachments are still uploading") : !running ? sendLabel
            : queue ? t("排队（Enter）：这一轮做完后发出", "Queue (Enter): sent when this turn finishes")
              : t("插话（Enter）：Agent 下一步会看到", "Interject (Enter): the Agent sees it at its next step")}
          aria-label={!running ? sendLabel : queue ? t("排队", "Queue") : t("插话", "Interject")} disabled={!canSend} onClick={() => onSend(queue)}>
          <Icon name="send" size={16} />
        </button>
      </div>
    </div>
  );
}

function AttachChip({ item, onRemove }: { item: PendingFile; onRemove: () => void }) {
  return (
    <div className={`attchip ${item.status}`} title={item.error ? t(`${item.name}：${item.error}`, `${item.name}: ${item.error}`) : item.name}>
      {item.preview
        ? <img src={item.preview} alt={item.name} />
        : <span className="attchip-icon"><Icon name="file" size={16} /></span>}
      <span className="attchip-t">
        <span className="attchip-name">{item.name}</span>
        <span className="attchip-meta">
          {item.status === "uploading" ? <><Spinner /> {t("上传中", "Uploading")}</> : item.status === "error" ? item.error : formatSize(item.size)}
        </span>
      </span>
      <button className="iconbtn" aria-label={t(`移除 ${item.name}`, `Remove ${item.name}`)} title={t("移除", "Remove")} onClick={onRemove}>
        <Icon name="cross" size={12} />
      </button>
    </div>
  );
}
