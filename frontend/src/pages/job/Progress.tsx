import { useState } from "react";
import { type ApplicationState, type StateField } from "../../api";
import { Icon } from "../../chat/icons";
import { plural, t, texts } from "../../i18n";
import { Fold } from "./Fold";

const PLAN: Record<string, string> = texts({
  todo: { zh: "待做", en: "To do" },
  doing: { zh: "进行中", en: "In progress" },
  done: { zh: "完成", en: "Done" },
  blocked: { zh: "卡住", en: "Blocked" },
});
// 申请状态里字段的状态（C019）：小标记的文字
const FIELD: Record<string, string> = texts({
  todo: { zh: "待填", en: "To fill" },
  filled: { zh: "已填", en: "Filled" },
  verified: { zh: "已核对", en: "Verified" },
  needs_user: { zh: "要问你", en: "Needs you" },
  skipped: { zh: "跳过", en: "Skipped" },
});
// 没写区域的字段归这一组；这个值是分组标识，显示时再翻译
const OTHER_SECTION = "其它";
const FIELD_DONE = new Set(["filled", "verified", "skipped"]);

// 字段状态的小标记：已核对 / 已填是勾（核对过的绿色），待填是空心圈，要问你是黄点，跳过是一道横线
function FieldMark({ status }: { status: string }) {
  const text = FIELD[status] ?? status;
  return (
    <span className={`frmark fm-${status}`} title={text} aria-label={text} role="img">
      {(status === "verified" || status === "filled") && <Icon name="check" size={11} />}
    </span>
  );
}

// 说明一行截断，点一下看全文
function FieldNote({ text }: { text: string }) {
  const [full, setFull] = useState(false);
  return (
    <button type="button" className={`frnote${full ? " full" : ""}`} title={full ? undefined : text}
      onClick={() => setFull(!full)}>{text}</button>
  );
}

// 进度（C019，C023-E 分层）：当前阶段一行；计划是带状态点的步骤；字段按区域成第二层折叠；决定和站点规律折起。
// 每轮存盘后推送 changed，跟着刷新。不显示值
export function Progress({ state }: { state: ApplicationState | null }) {
  const steps = state?.steps ?? [];
  const fields = state?.fields ?? [];
  const notes = state?.notes ?? [];
  if (!state?.stage && steps.length === 0 && fields.length === 0) {
    return null;
  }
  const done = fields.filter((f) => FIELD_DONE.has(f.status ?? "")).length;
  const asking = fields.filter((f) => f.status === "needs_user").length;
  const stepsDone = steps.filter((item) => item.status === "done").length;
  const sections = new Map<string, StateField[]>();
  for (const field of fields) {
    const name = field.section || OTHER_SECTION;
    sections.set(name, [...(sections.get(name) ?? []), field]);
  }
  const unfinished = done < fields.length || stepsDone < steps.length;
  const meta = (
    <>
      {fields.length > 0 ? `${t("字段", "Fields")} ${done}/${fields.length}` : `${t("计划", "Plan")} ${stepsDone}/${steps.length}`}
      {asking > 0 && <span className="warn"> · {FIELD.needs_user} {asking}</span>}
    </>
  );
  return (
    <Fold title={t("进度", "Progress")} meta={meta} open={unfinished} remember="progress">
      {state?.stage && (
        <div className="stagehead"><span className="muted small">{t("当前阶段", "Current stage")}</span><strong>{state.stage}</strong></div>
      )}
      {steps.length > 0 && (
        <>
          <div className="subhead">{t("计划", "Plan")} <span className="muted">{stepsDone}/{steps.length}</span></div>
          <ol className="plansteps">
            {steps.map((item, index) => (
              <li key={index} className={`ps-${item.status}`}>
                <span className="psmark" role="img" aria-label={PLAN[item.status] ?? item.status} title={PLAN[item.status] ?? item.status}>
                  {item.status === "done" && <Icon name="check" size={11} />}
                </span>
                <span className="pstext">{item.text}</span>
                {item.status === "blocked" && <span className="chip bad">{PLAN.blocked}</span>}
              </li>
            ))}
          </ol>
        </>
      )}
      {fields.length > 0 && (
        <>
          <div className="subhead">
            {t("字段", "Fields")} <span className="muted">{done}/{fields.length}</span>
            <span className="legend muted">
              <FieldMark status="verified" />{FIELD.verified} <FieldMark status="filled" />{FIELD.filled} <FieldMark status="todo" />{FIELD.todo} <FieldMark status="skipped" />{FIELD.skipped}
            </span>
          </div>
          {[...sections.entries()].map(([name, list]) => {
            const left = list.filter((f) => !FIELD_DONE.has(f.status ?? "")).length;
            const ask = list.filter((f) => f.status === "needs_user").length;
            return (
              <Fold key={name} level={2} title={name === OTHER_SECTION ? t("其它", "Other") : name} open={left > 0}
                meta={<>{list.length - left}/{list.length}{ask > 0 && <span className="warn"> · {FIELD.needs_user} {ask}</span>}</>}>
                <ul className="fieldrows">
                  {list.map((field) => {
                    const status = field.status ?? "todo";
                    return (
                      <li key={field.id} className={`fr-${status}`}>
                        <FieldMark status={status} />
                        <span className="frlabel">{field.label}</span>
                        {status === "needs_user" && <span className="chip wait">{FIELD.needs_user}</span>}
                        {field.note && <FieldNote text={field.note} />}
                      </li>
                    );
                  })}
                </ul>
              </Fold>
            );
          })}
        </>
      )}
      {notes.length > 0 && (
        <Fold level={2} title={t("决定和站点规律", "Decisions and site notes")} meta={t(`${notes.length} 条`, plural(notes.length, "note"))} open={false} remember="notes">
          <ul className="noterows">{notes.map((note, index) => <li key={index}>{note}</li>)}</ul>
        </Fold>
      )}
    </Fold>
  );
}
