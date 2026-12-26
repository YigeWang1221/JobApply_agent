import { useEffect, useState } from "react";
import { api, errorText } from "../api";
import { t } from "../i18n";
import { toast } from "../toast";

// 设置页「查看间隔」（C026）：多少天查看一次投递状态（全局）。Project 主页 Dashboard 上可以单独设；到期只提醒，不自动查
export default function CheckSettings() {
  const [current, setCurrent] = useState<{ days: number; defaultDays: number } | null>(null);
  const [text, setText] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  function show(settings: { days: number; defaultDays: number }) {
    setCurrent(settings);
    setText(String(settings.days));
  }

  useEffect(() => {
    api.checkSettings().then(show, (e) => setError(errorText(e)));
  }, []);

  async function save(days: number) {
    setBusy(true);
    try {
      show(await api.saveCheckSettings(days));
      setError(null);
      toast(t("已保存，「该查看了」按新天数算", "Saved. “Check due” now uses the new interval"));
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
        <h2>{t("查看间隔", "Check interval")}</h2>
        {error ? <p className="error">{error}</p> : <p>{t("加载中…", "Loading…")}</p>}
      </section>
    );
  }
  const value = /^\d+$/.test(text.trim()) ? Number(text.trim()) : null;
  const invalid = value === null || value < 1 || value > 90;
  return (
    <section className="card">
      <h2>{t("查看间隔", "Check interval")}</h2>
      <div className="form-grid">
        <label>
          {t(`每几天查看一次投递状态（默认 ${current.defaultDays}）`, `Days between application status checks (default ${current.defaultDays})`)}
          <input type="number" min={1} max={90} inputMode="numeric" value={text}
            onChange={(e) => setText(e.target.value)} />
        </label>
      </div>
      <p className="muted small">
        {t("最近一次查看（没查看过就从投递那天）过了这么多天，申请就显示「该查看了」。只是提醒：查状态要你在 Dashboard 点按钮。 Project 主页的 Dashboard 上可以给一个 Project 单独设。",
          "An application shows “Check due” this many days after its last check, or after you applied if it has never been checked. This is only a reminder: start checks yourself from the Dashboard. You can set a different interval for a Project on its Dashboard.")}
      </p>
      <button className="primary" disabled={busy || invalid || value === current.days} onClick={() => save(value ?? current.days)}>
        {t("保存", "Save")}
      </button>{" "}
      <button disabled={busy || current.days === current.defaultDays} onClick={() => save(current.defaultDays)}>{t("恢复默认", "Restore default")}</button>
      {invalid && <p className="error">{t("填 1 到 90 的整数", "Enter a whole number from 1 to 90")}</p>}
      {error && <p className="error">{error}</p>}
    </section>
  );
}
