import { useEffect, useState } from "react";
import { api, errorText, type ToolCallSettings as Settings } from "../api";
import { t } from "../i18n";
import { toast } from "../toast";

// 组合框的建议项：可选也可手填整数
function Suggestions({ id, defaultValue }: { id: string; defaultValue: number }) {
  return (
    <datalist id={id}>
      <option value={t("不限", "Unlimited")} />
      <option value="50" />
      <option value="100" />
      <option value="200" />
      <option value={t(`默认（${defaultValue}）`, `Default (${defaultValue})`)} />
    </datalist>
  );
}

// 设置页「工具调用上限」（C018）：申请每次运行、对话每条消息最多几次工具调用。留空或 0 = 不限。保存后马上生效
export default function ToolCallSettings() {
  const [current, setCurrent] = useState<Settings | null>(null);
  const [perRun, setPerRun] = useState("");
  const [perMessage, setPerMessage] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  function show(settings: Settings) {
    setCurrent(settings);
    setPerRun(settings.perRun > 0 ? String(settings.perRun) : "");
    setPerMessage(settings.perMessage > 0 ? String(settings.perMessage) : "");
  }

  useEffect(() => {
    api.toolCallSettings().then(show, (e) => setError(errorText(e)));
  }, []);

  // 留空 / 0 /「不限」/ Unlimited = 0 = 不限；「默认（N）」/ Default (N) = N；不是非负整数时为 null。
  // 两种语言的写法都认，和当前界面语言无关：框里留着切换前选的文字也能照常解析
  function parse(text: string): number | null {
    const value = text.trim();
    if (value === "" || value === "不限" || value.toLowerCase() === "unlimited") return 0;
    const preset = /^(?:默认|default)\s*[（(]\s*(\d+)\s*[）)]$/i.exec(value);
    if (preset) return Number(preset[1]);
    return /^\d+$/.test(value) ? Number(value) : null;
  }

  async function save(run: number, message: number) {
    setBusy(true);
    try {
      show(await api.saveToolCallSettings(run, message));
      setError(null);
      toast(t("已保存，立即生效", "Saved, effective immediately"));
    } catch (e) {
      setError(errorText(e));
      toast(errorText(e), "error");
    } finally {
      setBusy(false);
    }
  }

  if (!current) {
    return (
      <section className="card">
        <h2>{t("工具调用上限", "Tool call limits")}</h2>
        {error ? <p className="error">{error}</p> : <p>{t("加载中…", "Loading…")}</p>}
      </section>
    );
  }
  const run = parse(perRun);
  const message = parse(perMessage);
  const invalid = run === null || message === null;
  const dirty = !invalid && (run !== current.perRun || message !== current.perMessage);
  const label = (value: number) => (value > 0 ? t(`${value} 次`, String(value)) : t("不限", "unlimited"));
  return (
    <section className="card">
      <h2>{t("工具调用上限", "Tool call limits")}</h2>
      <div className="form-grid">
        <label>
          {t(`申请：每次运行最多几次（默认 ${current.defaultPerRun}）`, `Applications: max per run (default ${current.defaultPerRun})`)}
          <input type="text" inputMode="numeric" placeholder={t("不限", "Unlimited")} value={perRun} list="tool-call-run-options"
            onChange={(e) => setPerRun(e.target.value)} />
          <Suggestions id="tool-call-run-options" defaultValue={current.defaultPerRun} />
        </label>
        <label>
          {t(`对话：每条消息最多几次（默认 ${current.defaultPerMessage}）`, `Chats: max per message (default ${current.defaultPerMessage})`)}
          <input type="text" inputMode="numeric" placeholder={t("不限", "Unlimited")} value={perMessage} list="tool-call-message-options"
            onChange={(e) => setPerMessage(e.target.value)} />
          <Suggestions id="tool-call-message-options" defaultValue={current.defaultPerMessage} />
        </label>
      </div>
      <p className="muted small">
        {t("Agent 每点一下、读一次页面、搜一次都算一次工具调用。到了上限，Agent 停下来总结做到哪了，回复「继续」接着做。 留空、填 0 或选「不限」就是不限。改了马上生效，正在跑的下一步就按新数字算。",
          "Every click, page read and search counts as one tool call. At the limit, the Agent stops and summarizes its progress; reply “continue” to carry on. Leave blank, enter 0 or choose “Unlimited” for no limit. Changes take effect immediately, from the next step of any current run.")}
      </p>
      <p className="muted">{t(`现在：申请 ${label(current.perRun)}，对话 ${label(current.perMessage)}`, `Now: applications ${label(current.perRun)}, chats ${label(current.perMessage)}`)}</p>
      <button className="primary" disabled={busy || !dirty} onClick={() => save(run ?? 0, message ?? 0)}>{t("保存", "Save")}</button>{" "}
      <button disabled={busy || (current.perRun === current.defaultPerRun && current.perMessage === current.defaultPerMessage)}
        onClick={() => save(current.defaultPerRun, current.defaultPerMessage)}>
        {t("恢复默认", "Restore defaults")}
      </button>
      {invalid && <p className="error">{t("填正整数，或者留空 / 0 表示不限", "Enter a positive whole number, or leave blank / 0 for unlimited")}</p>}
      {error && <p className="error">{error}</p>}
    </section>
  );
}
