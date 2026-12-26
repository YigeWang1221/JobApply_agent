import { useEffect, useState } from "react";
import { api, errorText, type WebSearchKeyState, type WebSearchSettings as Settings } from "../api";
import { t, texts } from "../i18n";
import { toast } from "../toast";

// 设置浮窗「Web Search」（P-004 T05）：Agent 找岗位、读岗位详情用的搜索 / 读取提供方，和各家的 key。
// key 只回「填了没有」，不回显明文；存进 storage/settings/.env

const NAMES: Record<string, string> = texts({
  auto: { zh: "自动（推荐）", en: "Automatic (recommended)" },
  deepseek: { zh: "DeepSeek", en: "DeepSeek" },
  exa: { zh: "Exa", en: "Exa" },
  parallel: { zh: "Parallel", en: "Parallel" },
  firecrawl: { zh: "Firecrawl", en: "Firecrawl" },
  tavily: { zh: "Tavily", en: "Tavily" },
  zhipu: { zh: "智谱", en: "Zhipu" },
  brave: { zh: "Brave", en: "Brave" },
  searxng: { zh: "SearXNG（本机）", en: "SearXNG (local)" },
  duckduckgo: { zh: "DuckDuckGo", en: "DuckDuckGo" },
  off: { zh: "关闭", en: "Off" },
});

// 每家 key 的说明：要不要填、在哪里申请
const KEY_NOTES: Record<string, string> = texts({
  deepseek: {
    zh: "必须单独填 DeepSeek 开放平台的官方 key（不复用模型设置里的 key），填了才会用，auto 时排第一。",
    en: "Needs its own official DeepSeek Platform key (the key in model settings is not reused). Used only when set; first in automatic mode.",
  },
  exa: { zh: "可不填：不填走免费额度，填了用你的额度。", en: "Optional: uses the free quota without a key, or your own quota with one." },
  parallel: { zh: "可不填：不填走免费额度，填了用你的额度。", en: "Optional: uses the free quota without a key, or your own quota with one." },
  firecrawl: { zh: "可不填：不填走免费额度，填了用你的额度。", en: "Optional: uses the free quota without a key, or your own quota with one." },
  tavily: { zh: "填了 key 才会用。", en: "Used only when a key is set." },
  zhipu: { zh: "填了智谱开放平台 key 才会用。", en: "Used only when a Zhipu open platform key is set." },
  brave: {
    zh: "填了 Brave Search API key 才会用（也可用环境变量 BRAVE_API_KEY）。",
    en: "Used only when a Brave Search API key is set (the BRAVE_API_KEY environment variable also works).",
  },
});

function KeyRow({ state, busy, onSave, onRemove }: {
  state: WebSearchKeyState;
  busy: boolean;
  onSave: (id: string, key: string) => Promise<boolean>;
  onRemove: (id: string) => void;
}) {
  const [key, setKey] = useState("");
  return (
    <div className="row">
      <span style={{ minWidth: 92 }}>
        <b>{NAMES[state.id] ?? state.id}</b>{" "}
        {state.keySet
          ? <span className="chip good">{state.stored ? t("已填", "Set") : t("来自环境变量", "From environment")}</span>
          : <span className="chip muted">{t("未填", "Not set")}</span>}
      </span>
      <input type="password" autoComplete="off" value={key} placeholder={t(`写进 storage/settings/.env 的 ${state.env}`, `Saved as ${state.env} in storage/settings/.env`)}
        onChange={(e) => setKey(e.target.value)} />
      <button className={key.trim() ? "primary" : undefined} disabled={busy || !key.trim()}
        onClick={async () => { if (await onSave(state.id, key)) setKey(""); }}>
        {t("保存", "Save")}
      </button>
      {state.stored && <button disabled={busy} onClick={() => onRemove(state.id)}>{t("清除", "Clear")}</button>}
      <span className="muted small" style={{ flexBasis: "100%" }}>{KEY_NOTES[state.id]}</span>
    </div>
  );
}

export default function WebSearchSettings() {
  const [current, setCurrent] = useState<Settings | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.webSearchSettings().then(setCurrent, (e) => setError(errorText(e)));
  }, []);

  async function run(action: () => Promise<Settings>, done: string): Promise<boolean> {
    setBusy(true);
    try {
      setCurrent(await action());
      setError(null);
      toast(done);
      return true;
    } catch (e) {
      setError(errorText(e));
      toast(errorText(e), "error");
      return false;
    } finally {
      setBusy(false);
    }
  }

  if (!current) {
    return (
      <section className="card">
        <h2>Web Search</h2>
        {error ? <p className="error">{error}</p> : <p>{t("加载中…", "Loading…")}</p>}
      </section>
    );
  }
  return (
    <>
      <section className="card">
        <h2>{t("搜索提供方", "Search provider")}</h2>
        <div className="row">
          <select value={current.provider} disabled={busy}
            onChange={(e) => run(() => api.saveWebSearchProvider(e.target.value), t("已保存，立即生效", "Saved, effective immediately"))}>
            {current.providers.map((id) => <option key={id} value={id}>{NAMES[id] ?? id}</option>)}
          </select>
        </div>
        <p className="muted small">
          {t("Agent 找岗位、读岗位详情用这里的搜索和读取服务；浏览器只留给官网核验、需要登录的网站和投递。",
            "The Agent uses these services to find jobs and read job details. The browser is reserved for checking official sites, sites that need sign-in, and applying.")}
        </p>
        <p className="muted small">
          {t("自动顺序：DeepSeek（填了官方 key 才用）→ Parallel / Exa（不用 key，每个对话固定用其中一家，失败才换）→ Firecrawl（不用 key）→ 填了 key 的 Tavily、智谱、Brave → DuckDuckGo → 本机 SearXNG（配了地址才有）。 被限流的那家先歇一会儿（按对方给的等待时间，没有就 60 秒），额度用完歇 15 分钟；key 无效时不换下一家，直接告诉你。 选了某一家就只用它，不自动换。",
            "Automatic order: DeepSeek (only with an official key) → Parallel / Exa (no key needed; each chat sticks to one and switches only on failure) → Firecrawl (no key needed) → Tavily, Zhipu and Brave if their keys are set → DuckDuckGo → local SearXNG (only if its address is configured). A rate-limited provider is paused for the time it asks for, or 60 seconds if it gives none; one that is out of quota is paused for 15 minutes. If a key is invalid, you are told right away instead of moving to the next provider. If you pick one provider, only that one is used.")}
        </p>
        <p className="muted small">
          {t("读岗位详情：后端先直接读；读不到时依次用 DeepSeek（填了 key）、Parallel、Firecrawl 的读取服务，最后才在 Chrome 里打开。 选「关闭」则不调用任何第三方搜索或读取服务。",
            "Reading job details: the backend reads the page directly first; if that fails, it tries the DeepSeek (with a key), Parallel and Firecrawl reading services in order, and opens the page in Chrome only as a last resort. “Off” means no third-party search or reading service is called.")}
        </p>
        {error && <p className="error">{error}</p>}
      </section>
      <section className="card">
        <h2>Key</h2>
        <p className="muted small">{t("key 只保存在本机 storage/settings/.env（权限 600），这里只显示填了没有。", "Keys are saved only on this computer in storage/settings/.env (permissions 600). This page only shows whether each one is set.")}</p>
        {current.keys.map((state) => (
          <KeyRow key={state.id} state={state} busy={busy}
            onSave={(id, key) => run(() => api.saveWebSearchKey(id, key), t("key 已保存", "Key saved"))}
            onRemove={(id) => run(() => api.removeWebSearchKey(id), t("key 已清除", "Key cleared"))} />
        ))}
      </section>
    </>
  );
}
