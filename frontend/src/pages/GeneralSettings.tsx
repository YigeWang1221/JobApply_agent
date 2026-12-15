import { useEffect, useState } from "react";
import { api, errorText } from "../api";
import { toast } from "../toast";

// 设置浮窗「通用」（P-004）：运行中发送消息的默认方式。
// 约定（输入框 Composer 读写同一个值）：localStorage 键 jobapply.interjectMode，取值 "steer" | "queue"，缺省 "steer"
export type InterjectMode = "steer" | "queue";

export const INTERJECT_KEY = "jobapply.interjectMode";

const MODES: [InterjectMode, string, string][] = [
  ["steer", "插话", "立刻送进这一轮，Agent 下一步就会看到"],
  ["queue", "排队", "等这一轮运行结束后，再作为新消息发出"],
];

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
      <div className="settings-row">
        <div className="settings-row-text">
          <b>运行中发送消息的默认方式</b>
          <span>Agent 正在运行时，在输入框里发出的消息怎么处理。输入框旁也能临时切换；「打断并发送」不受影响。</span>
        </div>
      </div>
      <div className="settings-choices" role="radiogroup" aria-label="运行中发送消息的默认方式">
        {MODES.map(([id, label, note]) => (
          <button key={id} role="radio" aria-checked={mode === id} className={mode === id ? "active" : ""}
            onClick={() => choose(id)}>
            <b>{label}</b>
            <span>{note}</span>
          </button>
        ))}
      </div>
      <ComputerUseSetting />
    </section>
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
      toast(saved.enabled ? "已开启 Computer Use，已断开 Playwright MCP" : "已切换到 Playwright MCP");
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
        <b id="computer-use-title">投递时使用 Computer Use</b>
        {enabled === null
          ? error ? <button className="btn-xs" onClick={() => setAttempt((n) => n + 1)}>重试</button> : <span>加载中…</span>
          : <button className="settings-switch" role="switch" aria-checked={enabled}
              aria-labelledby="computer-use-title" aria-describedby="computer-use-description"
              disabled={saving} onClick={toggle}>
              {saving ? "切换中…" : enabled ? "已开启" : "已关闭"}
              <i aria-hidden="true" />
            </button>}
      </div>
      <span id="computer-use-description">
        默认关闭，使用 Playwright MCP。开启后会自动断开 Playwright MCP，直连 Chrome，由视觉模型查看脱敏截图并操作页面。
      </span>
      <span>切换后，如需继续使用已有标签页，请在投递工作台的「把标签页交给 Agent」中重新选择。会话中的「本机操作」不受影响。</span>
      {error && <div className="error small" role="alert">{error}</div>}
    </div>
  );
}
