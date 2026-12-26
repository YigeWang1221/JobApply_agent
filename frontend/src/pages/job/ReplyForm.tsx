import { useCallback, useEffect, useRef, useState } from "react";
import {
  api, errorText, type ApplicationQuestion, type ApplicationStatus, type Asset, type FileSlot, type SentAttachment,
} from "../../api";
import { t } from "../../i18n";

// 同一次等待的问题和上传位置算一份表单；轮询拿到同样的内容时不重置用户已经填的东西
export function replyKey(status: ApplicationStatus): string {
  return [
    status.status,
    status.message ?? "",
    (status.questions ?? []).map((q) => q.id).join(","),
    (status.fileSlots ?? []).map((s) => s.id).join(","),
    status.round ?? "",
  ].join("|");
}

export function Questions({ questions, answers, setAnswers }: {
  questions: ApplicationQuestion[];
  answers: Record<string, string>;
  setAnswers: (answers: Record<string, string>) => void;
}) {
  return (
    <>
      <p className="muted small">
        {t("问题保留页面原文和选项。答案只用于这一次申请（写进 job.md「本次答案」）。C 级的项目不能在这里回答，请在浏览器里亲自填。",
          "Questions and options are shown as they appear on the page. Answers are used only for this application (saved in job.md). Class C items can't be answered here; fill them in yourself in the browser.")}
      </p>
      <ol className="questions">
        {questions.map((q) => (
          <li key={q.id}>
            <div>
              {q.page && <span className="muted small">{q.page} · </span>}
              {q.text}
              {q.required && <span className="error"> *</span>}
            </div>
            {q.fieldClass === "C" ? (
              <p className="warn small">{t("C 级：只能由你在浏览器里亲自填，系统不读取、不记录它的值。",
                "Class C: only you can fill this in, in the browser. Its value is never read or recorded.")}</p>
            ) : q.options && q.options.length > 0 ? (
              <select value={answers[q.id] ?? ""} onChange={(e) => setAnswers({ ...answers, [q.id]: e.target.value })}>
                <option value="">{t("（选一项）", "(Choose one)")}</option>
                {q.options.map((option) => <option key={option} value={option}>{option}</option>)}
              </select>
            ) : (
              <input value={answers[q.id] ?? ""} onChange={(e) => setAnswers({ ...answers, [q.id]: e.target.value })} />
            )}
          </li>
        ))}
      </ol>
    </>
  );
}

export type SlotAttachment = Pick<SentAttachment, "id" | "name">;

export function mergeAttachments(...lists: SlotAttachment[][]): SlotAttachment[] {
  const seen = new Set<string>();
  return lists.flat().filter((file) => !seen.has(file.id) && !!seen.add(file.id));
}

export function Files({ project, slots, offered, attachments, picked, setPicked }: {
  project: string;
  slots: FileSlot[];
  offered: Asset[] | null;
  attachments: SlotAttachment[];
  picked: Record<string, string>;
  setPicked: (update: (current: Record<string, string>) => Record<string, string>) => void;
}) {
  const [assets, setAssets] = useState<Asset[]>(offered ?? []);
  const [notice, setNotice] = useState<{ kind: "ok" | "warn" | "error"; text: string } | null>(null);

  const reload = useCallback(async () => {
    try {
      // 只列这个 Project 能用的：本 Project 的简历 + 通用资料（C004-A-fix）
      setAssets((await api.assets()).assets.filter((a) => a.category !== "简历" || a.project === project));
    } catch (e) {
      setNotice({ kind: "error", text: errorText(e) });
    }
  }, [project]);

  useEffect(() => {
    if (offered && offered.length > 0) {
      setAssets(offered);
    } else {
      void reload();
    }
  }, [offered, reload]);

  async function upload(slot: FileSlot, file: File) {
    setNotice(null);
    try {
      // 拖进上传位置的文件登记进资料：像简历的归这个 Project，其余是通用资料
      const result = await api.upload(file, "", project);
      await reload();
      setPicked((current) => ({ ...current, [slot.id]: result.asset.key }));
      setNotice(result.duplicate
        ? { kind: "warn", text: t(`${file.name}：已登记过（${result.asset.key}），已选中`, `${file.name}: already registered (${result.asset.key}), selected`) }
        : { kind: "ok", text: t(`${file.name}：登记为 ${result.asset.key}，已选中`, `${file.name}: registered as ${result.asset.key}, selected`) });
    } catch (e) {
      setNotice({ kind: "error", text: t(`${file.name}：${errorText(e)}`, `${file.name}: ${errorText(e)}`) });
    }
  }

  return (
    <>
      <p className="muted small">
        {t(<>每个上传位置可以选一个已登记的原件、这次附的文件，或者把新文件拖到那一格；也可以不选，直接在下面附文件。
        系统复制一份等字节副本去上传，Agent 只看到文件编号和文件名。</>,
        <>For each upload, choose a registered original or a file attached here, or drag in a new file. You can also leave it empty and attach files below.
        An exact copy is uploaded; the Agent only sees the file ID and name.</>)}
      </p>
      {slots.map((slot) => (
        <SlotPicker key={slot.id} slot={slot} assets={assets} attachments={attachments} value={picked[slot.id] ?? ""}
          onPick={(key) => setPicked((current) => ({ ...current, [slot.id]: key }))}
          onUpload={(file) => void upload(slot, file)} />
      ))}
      {notice && <p className={notice.kind}>{notice.text}</p>}
    </>
  );
}

function SlotPicker({ slot, assets, attachments, value, onPick, onUpload }: {
  slot: FileSlot;
  assets: Asset[];
  attachments: SlotAttachment[];
  value: string;
  onPick: (key: string) => void;
  onUpload: (file: File) => void;
}) {
  const [dragging, setDragging] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  return (
    <div className={`dropzone slot${dragging ? " dragging" : ""}`}
      onDragOver={(e) => { e.preventDefault(); setDragging(true); }}
      onDragLeave={() => setDragging(false)}
      onDrop={(e) => {
        e.preventDefault();
        setDragging(false);
        const file = e.dataTransfer.files[0];
        if (file) {
          onUpload(file);
        }
      }}>
      <div>
        <strong>{slot.label}</strong>
        {slot.accept && <span className="muted small">{t(`（${slot.accept}）`, ` (${slot.accept})`)}</span>}
        {slot.note && <div className="muted small">{slot.note}</div>}
      </div>
      <div className="row">
        <select value={value} onChange={(e) => onPick(e.target.value)}>
          <option value="">{t("（不选）", "(None)")}</option>
          {attachments.length > 0 && (
            <optgroup label={t("这次附的文件", "Files attached here")}>
              {attachments.map((file) => (
                <option key={file.id} value={`attachment:${file.id}`}>{file.name}</option>
              ))}
            </optgroup>
          )}
          <optgroup label={t("资料库原件", "Originals in your library")}>
            {assets.map((asset) => (
              <option key={asset.key} value={asset.key}>
                {asset.key} · {asset.fileName}{asset.description ? ` · ${asset.description}` : ""}
              </option>
            ))}
          </optgroup>
        </select>
        <button onClick={() => input.current?.click()}>{t("拖入或选择新文件", "Drop or choose a new file")}</button>
        <input ref={input} type="file" hidden accept={slot.accept ?? undefined}
          onChange={(e) => { const file = e.target.files?.[0]; if (file) { onUpload(file); } e.target.value = ""; }} />
      </div>
    </div>
  );
}
