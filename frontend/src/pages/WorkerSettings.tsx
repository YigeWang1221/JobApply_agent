import { useEffect, useState } from "react";
import { api, errorText, type WorkerSettings as Settings } from "../api";
import { t } from "../i18n";
import { toast } from "../toast";

// 1…n，给下拉用
function range(n: number): number[] {
  return Array.from({ length: Math.max(1, n) }, (_, i) => i + 1);
}

// 设置页「同时申请」（C012）：同时跑几个申请、同一个网站最多几个。保存后马上生效
export default function WorkerSettings() {
  const [current, setCurrent] = useState<Settings | null>(null);
  const [workers, setWorkers] = useState(3);
  const [perSite, setPerSite] = useState(2);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  function show(settings: Settings) {
    setCurrent(settings);
    setWorkers(settings.workers);
    setPerSite(settings.perSite);
  }

  useEffect(() => {
    api.workerSettings().then(show, (e) => setError(errorText(e)));
  }, []);

  async function save() {
    setBusy(true);
    try {
      show(await api.saveWorkerSettings(workers, perSite));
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
        <h2>{t("同时申请", "Parallel applications")}</h2>
        {error ? <p className="error">{error}</p> : <p>{t("加载中…", "Loading…")}</p>}
      </section>
    );
  }
  const dirty = workers !== current.workers || perSite !== current.perSite;
  return (
    <section className="card">
      <h2>{t("同时申请", "Parallel applications")}</h2>
      <div className="form-grid">
        <label>
          {t(`同时跑几个申请（1–${current.maxWorkers}）`, `Applications running at once (1–${current.maxWorkers})`)}
          <select value={workers} onChange={(e) => {
            const next = Number(e.target.value);
            setWorkers(next);
            if (perSite > next) setPerSite(next);
          }}>
            {range(current.maxWorkers).map((n) => <option key={n} value={n}>{n}</option>)}
          </select>
        </label>
        <label>
          {t(`同一个网站最多几个（1–${Math.max(1, workers)}）`, `Maximum per website (1–${Math.max(1, workers)})`)}
          <select value={perSite} onChange={(e) => setPerSite(Number(e.target.value))}>
            {range(Math.max(1, workers)).map((n) => <option key={n} value={n}>{n}</option>)}
          </select>
        </label>
      </div>
      <p className="muted small">
        {t("多开一个，就多一个 Chrome 标签页同时在填表，模型的 token 也用得更快。调小不会停掉正在跑的申请，只是先不开始新的， 等在跑的少于新数字再放排队的。",
          "Each extra application fills forms in one more Chrome tab and uses model tokens faster. Lowering this does not stop running applications; queued ones wait until fewer than the new limit are running.")}
      </p>
      <p className="muted">{t(`现在：${current.running} 个在跑，${current.queued} 个排队`, `Now: ${current.running} running, ${current.queued} queued`)}</p>
      <button className="primary" disabled={busy || !dirty} onClick={save}>{t("保存", "Save")}</button>
      {error && <p className="error">{error}</p>}
    </section>
  );
}
