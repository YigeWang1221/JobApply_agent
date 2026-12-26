import { useEffect, useState } from "react";
import { api, errorText } from "../api";
import { setLang, t, useLang, type Lang, type Text } from "../i18n";
import { toast } from "../toast";

// 设置浮窗「通用」：界面语言（P-007 T01）、运行中发送消息的默认方式（P-004）、投递 Computer Use 开关（P-005）。
// 约定（输入框 Composer 读写同一个值）：localStorage 键 jobapply.interjectMode，取值 "steer" | "queue"，缺省 "steer"
export type InterjectMode = "steer" | "queue";

export const INTERJECT_KEY = "jobapply.interjectMode";

const MODES: [InterjectMode, Text, Text][] = [
  ["steer", { zh: "插话", en: "Interject" },
    { zh: "立刻送进这一轮，Agent 下一步就会看到", en: "Send into the current run now; the Agent sees it at its next step" }],
  ["queue", { zh: "排队", en: "Queue" },
    { zh: "等这一轮运行结束后，再作为新消息发出", en: "Send as a new message after the current run finishes" }],
];

// 语言名用它自己的写法，两种界面里都认得出来
const LANGS: [Lang, string][] = [["zh", "中文"], ["en", "English"]];

function storedMode(): InterjectMode {
  try {
    return localStorage.getItem(INTERJECT_KEY) === "queue" ? "queue" : "steer";
  } catch {
    return "steer";
  }
}

export default function GeneralSettings() {
  const [mode, setMode] = useState<InterjectMode>(storedMode);

  function choose(next: InterjectMode) {
    setMode(next);
    try {
      localStorage.setItem(INTERJECT_KEY, next);
      // 同一窗口里不会收到 storage 事件：手动发一个，已经打开的输入框（在浮窗下面）可以跟着更新
      window.dispatchEvent(new StorageEvent("storage", { key: INTERJECT_KEY, newValue: next }));
    } catch {
      // 记不住也照常切换
    }
  }

  return (
    <section className="settings-group">
      <LanguageSetting />
      <div className="settings-row">
        <div className="settings-row-text">
          <b>{t("运行中发送消息的默认方式", "Default for messages sent during a run")}</b>
          <span>{t("Agent 正在运行时，在输入框里发出的消息怎么处理。输入框旁也能临时切换；「打断并发送」不受影响。",
            "What happens to messages you send while the Agent is running. You can also switch next to the input box. “Interrupt and send” is not affected.")}</span>
        </div>
      </div>
      <div className="settings-choices" role="radiogroup" aria-label={t("运行中发送消息的默认方式", "Default for messages sent during a run")}>
        {MODES.map(([id, label, note]) => (
          <button key={id} role="radio" aria-checked={mode === id} className={mode === id ? "active" : ""}
            onClick={() => choose(id)}>
            <b>{t(label)}</b>
            <span>{t(note)}</span>
          </button>
        ))}
      </div>
      <ComputerUseSetting />
    </section>
  );
}

function LanguageSetting() {
  const lang = useLang();
  return (
    <div className="row spread language-setting">
      <div className="settings-row-text"><b>语言 / Language</b></div>
      <div className="seg ms-seg" role="group" aria-label="语言 / Language">
        {LANGS.map(([id, label]) => (
          <button key={id} type="button" lang={id === "zh" ? "zh-CN" : "en"} aria-pressed={lang === id} onClick={() => setLang(id)}>
            {label}
          </button>
        ))}
      </div>
    </div>
  );
}

// 浏览器驱动由后端统一选择。只显示后端已确认的设置，切换失败时保留原值。
function ComputerUseSetting() {
  const [enabled, setEnabled] = useState<boolean | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let active = true;
    setError(null);
    api.computerUseSettings().then(
      (settings) => { if (active) setEnabled(settings.enabled); },
      (e) => { if (active) setError(errorText(e)); },
    );
    return () => { active = false; };
  }, [attempt]);

  async function toggle() {
    if (enabled === null || saving) return;
    setSaving(true);
    setError(null);
    try {
      const saved = await api.saveComputerUseSettings(!enabled);
      setEnabled(saved.enabled);
      toast(saved.enabled
        ? t("已开启 Computer Use，已断开 Playwright MCP", "Computer Use is on; Playwright MCP disconnected")
        : t("已切换到 Playwright MCP", "Switched to Playwright MCP"));
    } catch (e) {
      // 409 时后端会提示先停止或等投递、浏览器操作完成。
      const message = errorText(e);
      setError(message);
      toast(message, "error");
    } finally {
      setSaving(false);
    }
  }

  return (
    <div className="settings-row-text computer-use-setting">
      <div className="row spread">
        <b id="computer-use-title">{t("投递时使用 Computer Use", "Use Computer Use when applying")}</b>
        {enabled === null
          ? error ? <button className="btn-xs" onClick={() => setAttempt((n) => n + 1)}>{t("重试", "Retry")}</button> : <span>{t("加载中…", "Loading…")}</span>
          : <button className="settings-switch" role="switch" aria-checked={enabled}
              aria-labelledby="computer-use-title" aria-describedby="computer-use-description"
              disabled={saving} onClick={toggle}>
              {saving ? t("切换中…", "Switching…") : enabled ? t("已开启", "On") : t("已关闭", "Off")}
              <i aria-hidden="true" />
            </button>}
      </div>
      <span id="computer-use-description">
        {t("默认关闭，使用 Playwright MCP。开启后会自动断开 Playwright MCP，直连 Chrome，由视觉模型查看脱敏截图并操作页面。",
          "Off by default, using Playwright MCP. When on, Playwright MCP is disconnected and JobApply connects to Chrome directly; a vision model reads redacted screenshots and operates the page.")}
      </span>
      <span>{t("切换后，如需继续使用已有标签页，请在投递工作台的「把标签页交给 Agent」中重新选择。会话中的「本机操作」不受影响。",
        "After switching, to keep using an open tab, select it again under “Hand a tab to the Agent” in the application workspace. “Desktop control” in Sessions is not affected.")}</span>
      {error && <div className="error small" role="alert">{error}</div>}
    </div>
  );
}
