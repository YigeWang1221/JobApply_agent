import { useEffect, useState } from "react";
import { api, errorText, type WebSearchKeyState, type WebSearchSettings as Settings } from "../api";
import { toast } from "../toast";

// 设置浮窗「Web Search」（P-004 T05）：Agent 找岗位、读岗位详情用的搜索 / 读取提供方，和各家的 key。
// key 只回「填了没有」，不回显明文；存进 storage/settings/.env

const NAMES: Record<string, string> = {
  auto: "自动（推荐）",
  deepseek: "DeepSeek",
  exa: "Exa",
  parallel: "Parallel",
  firecrawl: "Firecrawl",
  tavily: "Tavily",
  zhipu: "智谱",
  brave: "Brave",
  searxng: "SearXNG（本机）",
  duckduckgo: "DuckDuckGo",
  off: "关闭",
};

// 每家 key 的说明：要不要填、在哪里申请
const KEY_NOTES: Record<string, string> = {
  deepseek: "必须单独填 DeepSeek 开放平台的官方 key（不复用模型设置里的 key），填了才会用，auto 时排第一。",
  exa: "可不填：不填走免费额度，填了用你的额度。",
  parallel: "可不填：不填走免费额度，填了用你的额度。",
  firecrawl: "可不填：不填走免费额度，填了用你的额度。",
  tavily: "填了 key 才会用。",
  zhipu: "填了智谱开放平台 key 才会用。",
  brave: "填了 Brave Search API key 才会用（也可用环境变量 BRAVE_API_KEY）。",
};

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
          ? <span className="chip good">{state.stored ? "已填" : "来自环境变量"}</span>
          : <span className="chip muted">未填</span>}
      </span>
      <input type="password" autoComplete="off" value={key} placeholder={`写进 storage/settings/.env 的 ${state.env}`}
        onChange={(e) => setKey(e.target.value)} />
      <button className={key.trim() ? "primary" : undefined} disabled={busy || !key.trim()}
        onClick={async () => { if (await onSave(state.id, key)) setKey(""); }}>
        保存
      </button>
      {state.stored && <button disabled={busy} onClick={() => onRemove(state.id)}>清除</button>}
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
        {error ? <p className="error">{error}</p> : <p>加载中…</p>}
      </section>
    );
  }
  return (
    <>
      <section className="card">
        <h2>搜索提供方</h2>
        <div className="row">
          <select value={current.provider} disabled={busy}
            onChange={(e) => run(() => api.saveWebSearchProvider(e.target.value), "已保存，立即生效")}>
            {current.providers.map((id) => <option key={id} value={id}>{NAMES[id] ?? id}</option>)}
          </select>
        </div>
        <p className="muted small">
          Agent 找岗位、读岗位详情用这里的搜索和读取服务；浏览器只留给官网核验、需要登录的网站和投递。
        </p>
        <p className="muted small">
          自动顺序：DeepSeek（填了官方 key 才用）→ Parallel / Exa（不用 key，每个对话固定用其中一家，失败才换）→
          Firecrawl（不用 key）→ 填了 key 的 Tavily、智谱、Brave → DuckDuckGo → 本机 SearXNG（配了地址才有）。
          被限流的那家先歇一会儿（按对方给的等待时间，没有就 60 秒），额度用完歇 15 分钟；key 无效时不换下一家，直接告诉你。
          选了某一家就只用它，不自动换。
        </p>
        <p className="muted small">
          读岗位详情：后端先直接读；读不到时依次用 DeepSeek（填了 key）、Parallel、Firecrawl 的读取服务，最后才在 Chrome 里打开。
          选「关闭」则不调用任何第三方搜索或读取服务。
        </p>
        {error && <p className="error">{error}</p>}
      </section>
      <section className="card">
        <h2>Key</h2>
        <p className="muted small">key 只保存在本机 storage/settings/.env（权限 600），这里只显示填了没有。</p>
        {current.keys.map((state) => (
          <KeyRow key={state.id} state={state} busy={busy}
            onSave={(id, key) => run(() => api.saveWebSearchKey(id, key), "key 已保存")}
            onRemove={(id) => run(() => api.removeWebSearchKey(id), "key 已清除")} />
        ))}
      </section>
    </>
  );
}
