import { useCallback, useEffect, useRef, useState } from "react";
import { api, errorText, type Assignment, type ModelFormat as Format, type ModelSettings as Settings, type Preset,
  type Provider, type ProviderHeader, type TestResult, type Thinking, type Usage } from "../api";
import { plural, t, texts, type Text } from "../i18n";
import { toast } from "../toast";

const USAGES: { usage: Usage; label: Text; hint: Text }[] = [
  { usage: "main", label: { zh: "主模型", en: "Main model" },
    hint: { zh: "对话、规划、填表循环；必须通过工具调用测试", en: "Chat, planning and form filling; must pass the tool call test" } },
  { usage: "auxiliary", label: { zh: "辅助模型", en: "Auxiliary model" },
    hint: { zh: "长页面摘要、资料的一句说明等；便宜、快的模型", en: "Long page summaries, one-line file descriptions, etc.; pick a cheap, fast model" } },
  { usage: "cross_check", label: { zh: "交叉核验（可选）", en: "Cross-check (optional)" },
    hint: { zh: "复核匹配评分；最好和主模型不是同一家", en: "Reviews match scores; ideally from a different provider than the main model" } },
];

const PRIVACY: Text = {
  zh: "填表与对话时，A / B 级信息（简历内容、联系方式等）会发送给所选的模型供应商；C 级信息（证件、工作授权、薪资等）永不发送。",
  en: "While filling forms and chatting, level A / B information (resume content, contact details, etc.) is sent to the selected model provider. Level C information (IDs, work authorization, salary, etc.) is never sent.",
};

const USAGE_LABEL: Record<Usage, string> = texts({
  main: { zh: "主模型", en: "Main model" },
  auxiliary: { zh: "辅助模型", en: "Auxiliary model" },
  cross_check: { zh: "交叉核验", en: "Cross-check" },
});
const usageNames = (usages: Usage[]) => usages.map((u) => USAGE_LABEL[u] ?? u).join(t("、", ", "));

// 思考强度（C027 / C027-fix）：值为空 = 默认，不发参数。按模型给档位，没有档位的模型不显示下拉
type ThinkingOption = { value: Thinking | ""; label: Text };
const DEEPSEEK_THINKING: ThinkingOption[] = [
  { value: "", label: { zh: "默认（模型自己的，现在是高）", en: "Default (model's own, currently high)" } },
  { value: "off", label: { zh: "关（最快）", en: "Off (fastest)" } },
  { value: "low", label: { zh: "低", en: "Low" } },
  { value: "high", label: { zh: "高", en: "High" } },
  { value: "max", label: { zh: "最高", en: "Max" } },
];
// Gemini 2.5 Flash / Flash-Lite 能关（reasoning_effort=none）；3.x 和 2.5 Pro 关不掉，低就是最快
const GEMINI_25_FLASH_THINKING: ThinkingOption[] = [
  { value: "", label: { zh: "默认（模型自己的）", en: "Default (model's own)" } },
  { value: "off", label: { zh: "关（最快）", en: "Off (fastest)" } },
  { value: "low", label: { zh: "低", en: "Low" } },
  { value: "medium", label: { zh: "中", en: "Medium" } },
  { value: "high", label: { zh: "高", en: "High" } },
];
const GEMINI_THINKING: ThinkingOption[] = [
  { value: "", label: { zh: "默认（模型自己的）", en: "Default (model's own)" } },
  { value: "low", label: { zh: "低（最快）", en: "Low (fastest)" } },
  { value: "medium", label: { zh: "中", en: "Medium" } },
  { value: "high", label: { zh: "高", en: "High" } },
];
// GPT（ChatGPT 套餐，C028）：映射成 Responses 的 reasoning.effort；默认不发
const GPT_THINKING: ThinkingOption[] = [
  { value: "", label: { zh: "默认（模型自己的）", en: "Default (model's own)" } },
  { value: "low", label: { zh: "低", en: "Low" } },
  { value: "medium", label: { zh: "中", en: "Medium" } },
  { value: "high", label: { zh: "高", en: "High" } },
];
const FORMAT_LABEL: Record<Format, string> = texts({
  openai: { zh: "OpenAI 兼容", en: "OpenAI-compatible" },
  anthropic: { zh: "Anthropic", en: "Anthropic" },
  chatgpt: { zh: "ChatGPT 套餐（Responses）", en: "ChatGPT plan (Responses)" },
});

// ChatGPT 登录（C028）：等浏览器里完成登录时每 1.5 秒查一次状态，最多等 5 分钟
const SIGNIN_POLL_MS = 1500;
const SIGNIN_TIMEOUT_MS = 5 * 60 * 1000;
const CHATGPT_USAGE_URL = "https://chatgpt.com/settings/usage";
type SignIn = { state: "pending"; url: string } | { state: "error"; error: string };

export default function ModelSettings() {
  const [settings, setSettings] = useState<Settings | null>(null);
  const [error, setError] = useState<string | null>(null);
  // 刚因删除提供方 / 模型而清掉的用途（C025-fix）：用途分配里提示重新选
  const [cleared, setCleared] = useState<Usage[]>([]);

  const reload = useCallback(async () => {
    try {
      setSettings(await api.modelSettings());
      setError(null);
    } catch (e) {
      setError(errorText(e));
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  if (!settings) {
    return <section className="card">{error ? <p className="error">{error}</p> : <p>{t("加载中…", "Loading…")}</p>}</section>;
  }
  return (
    <>
      {error && <p className="error">{error}</p>}
      <section className="card">
        <h2>{t("模型提供方", "Model providers")}</h2>
        {settings.providers.length === 0 && <p className="muted">{t("还没有提供方。先在下面添加一个。", "No providers yet. Add one below.")}</p>}
        {settings.providers.map((provider) => (
          <ProviderCard key={provider.id} provider={provider} presets={settings.presets}
            assignments={settings.assignments} onChanged={reload}
            onCleared={(usages) => setCleared((old) => [...new Set([...old, ...usages])])} />
        ))}
      </section>
      <AddProvider presets={settings.presets} existing={settings.providers.map((p) => p.id)}
        hasChatGpt={settings.providers.some((p) => p.format === "chatgpt")} onAdded={reload} />
      <Assignments settings={settings} cleared={cleared}
        onSaved={() => { setCleared([]); void reload(); }} />
    </>
  );
}

function AddProvider({ presets, existing, hasChatGpt, onAdded }: {
  presets: Preset[];
  existing: string[];
  hasChatGpt: boolean; // 只允许一个 ChatGPT 套餐提供方（C028）
  onAdded: () => void;
}) {
  const [presetId, setPresetId] = useState(presets[0]?.id ?? "custom");
  const preset = presets.find((p) => p.id === presetId);
  const [id, setId] = useState(presets[0] && presets[0].id !== "custom" ? `${presets[0].id}-main` : "");
  const [format, setFormat] = useState<Format>("openai");
  const [baseUrl, setBaseUrl] = useState(preset?.baseUrl ?? "");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const fixedFormat = preset?.format ?? null;
  const isChatGpt = fixedFormat === "chatgpt";
  const blocked = isChatGpt && hasChatGpt;

  function choose(next: string) {
    setPresetId(next);
    const chosen = presets.find((p) => p.id === next);
    setBaseUrl(chosen?.baseUrl ?? "");
    if (chosen?.format) {
      setFormat(chosen.format);
    }
    if (!id || presets.some((p) => `${p.id}-main` === id)) {
      setId(next === "custom" ? "" : `${next}-main`);
    }
  }

  async function add() {
    setBusy(true);
    try {
      await api.saveProvider(id.trim(), {
        preset: presetId,
        format: fixedFormat ?? format,
        baseUrl: baseUrl.trim(),
        models: [],
      });
      setError(null);
      toast(t(`已添加 ${id.trim()}`, `Added ${id.trim()}`));
      setId(presetId === "custom" ? "" : `${presetId}-main`);
      onAdded();
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="card">
      <h2>{t("添加提供方", "Add provider")}</h2>
      <div className="form-grid">
        <label>
          {t("预设", "Preset")}
          <select value={presetId} onChange={(e) => choose(e.target.value)}>
            {presets.map((p) => {
              const taken = p.format === "chatgpt" && hasChatGpt;
              return (
                <option key={p.id} value={p.id} disabled={taken}>{p.label}{taken ? t("（已添加 ChatGPT 套餐）", " (ChatGPT plan already added)") : ""}</option>
              );
            })}
          </select>
        </label>
        <div className="ms-field">
          <span>{t("接口格式", "API format")}</span>
          {fixedFormat ? (
            <span><span className="chip">{FORMAT_LABEL[fixedFormat]}</span></span>
          ) : (
            <div className="seg ms-seg" role="group" aria-label={t("接口格式", "API format")}>
              {(["openai", "anthropic"] as Format[]).map((f) => (
                <button key={f} type="button" aria-pressed={format === f} onClick={() => setFormat(f)}>
                  {FORMAT_LABEL[f]}
                </button>
              ))}
            </div>
          )}
        </div>
        {!isChatGpt && (
          <label className="wide">
            {t("Base URL（也可以写占位符 ${变量名}）", "Base URL (placeholders like ${VARIABLE} also work)")}
            <input value={baseUrl} onChange={(e) => setBaseUrl(e.target.value)} />
          </label>
        )}
      </div>
      {preset?.note && <p className="muted small">{preset.note}</p>}
      <details className="ms-advanced">
        <summary>{t("高级 · id：", "Advanced · id: ")}<span className="mono">{id.trim() || t("（未填）", "(not set)")}</span></summary>
        <label>
          {t("id（小写字母、数字、-；按预设自动生成）", "id (lowercase letters, digits, -; generated from the preset)")}
          <input value={id} placeholder={t("例如 deepseek-main", "e.g. deepseek-main")} onChange={(e) => setId(e.target.value)} />
        </label>
        {existing.includes(id.trim()) && <p className="muted small">{t("这个 id 已经存在，会修改它的设置。", "This id already exists; its settings will be changed.")}</p>}
      </details>
      <div className="ms-actions">
        <button className="primary" disabled={busy || !id.trim() || blocked} onClick={add}>{t("添加", "Add")}</button>
        <span className="muted small">
          {blocked ? t("已添加 ChatGPT 套餐", "ChatGPT plan already added")
            : isChatGpt ? t("添加后在卡片上用 ChatGPT 登录，登录后自动拉取模型列表。", "After adding, sign in with ChatGPT on its card; the model list then loads automatically.")
              : t("添加后再填 Key、拉取模型列表。", "After adding, enter a key and load the model list.")}
        </span>
      </div>
      {error && <p className="error">{error}</p>}
    </section>
  );
}

function ProviderCard({ provider, presets, assignments, onChanged, onCleared }: {
  provider: Provider;
  presets: Preset[];
  assignments: Settings["assignments"];
  onChanged: () => void;
  onCleared: (usages: Usage[]) => void;
}) {
  const preset = presets.find((p) => p.id === provider.preset);
  const [key, setKey] = useState("");
  const [catalog, setCatalog] = useState<string[] | null>(null);
  const [labels, setLabels] = useState<Record<string, string>>({}); // C028：ChatGPT 目录的 display_name
  const [selected, setSelected] = useState<string[]>(provider.models);
  const [search, setSearch] = useState("");
  const [tests, setTests] = useState<Record<string, TestResult>>({});
  const [testing, setTesting] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const isChatGpt = provider.format === "chatgpt";
  const signedIn = isChatGpt && !!provider.account?.signedIn;
  const [signin, setSignin] = useState<SignIn | null>(null);

  useEffect(() => setSelected(provider.models), [provider.models]);

  async function run(action: () => Promise<void>) {
    setBusy(true);
    try {
      await action();
      setError(null);
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  const saveKey = () =>
    run(async () => {
      await api.saveKey(provider.id, key);
      setKey(""); // 保存后清空，页面上只显示末四位
      toast(t("Key 已保存", "Key saved"));
      onChanged();
    });

  const loadCatalog = () =>
    run(async () => {
      const result = await api.catalog(provider.id);
      const models = result.models;
      setCatalog(models);
      setLabels(result.labels ?? {});
      toast(t(`拉到 ${models.length} 个模型`, `Loaded ${plural(models.length, "model")}`));
    });

  // 轮询里要用最新的 loadCatalog / onChanged
  const latest = useRef({ loadCatalog, onChanged });
  latest.current = { loadCatalog, onChanged };

  // ChatGPT 登录（C028）：拿到授权 URL 后在系统浏览器里打开（macOS App 里 window.open 会交给默认浏览器），然后轮询状态
  const startSignin = () =>
    run(async () => {
      const { authorizeUrl } = await api.chatgptSignin(provider.id);
      window.open(authorizeUrl, "_blank", "noopener");
      setSignin({ state: "pending", url: authorizeUrl });
    });

  const pending = signin?.state === "pending";
  useEffect(() => {
    if (!pending) {
      return;
    }
    let stopped = false;
    let timer: number | undefined;
    const deadline = Date.now() + SIGNIN_TIMEOUT_MS;
    const tick = async () => {
      if (stopped) {
        return;
      }
      if (Date.now() > deadline) {
        setSignin({ state: "error", error: t("等了 5 分钟还没完成登录，请重试", "Sign-in was not completed within 5 minutes. Try again.") });
        return;
      }
      try {
        const status = await api.chatgptStatus(provider.id);
        if (stopped) {
          return;
        }
        if (status.state === "signed_in") {
          setSignin(null);
          toast(status.email ? t(`已登录 ChatGPT · ${status.email}`, `Signed in to ChatGPT · ${status.email}`) : t("已登录 ChatGPT", "Signed in to ChatGPT"));
          latest.current.onChanged();
          latest.current.loadCatalog(); // 登录后自动拉一次模型列表
          return;
        }
        if (status.state === "error") {
          setSignin({ state: "error", error: status.error || t("登录失败", "Sign-in failed") });
          return;
        }
        if (status.state === "idle") {
          setSignin({ state: "error", error: t("登录没有完成，请重试", "Sign-in was not completed. Try again.") });
          return;
        }
      } catch (e) {
        if (stopped) {
          return;
        }
        setSignin({ state: "error", error: errorText(e) });
        return;
      }
      timer = window.setTimeout(tick, SIGNIN_POLL_MS);
    };
    timer = window.setTimeout(tick, SIGNIN_POLL_MS);
    return () => {
      stopped = true;
      window.clearTimeout(timer);
    };
  }, [pending, provider.id]);

  const signOut = () =>
    run(async () => {
      if (!window.confirm(t("退出 ChatGPT 登录？之后要重新登录才能用这个提供方。", "Sign out of ChatGPT? You will need to sign in again to use this provider."))) {
        return;
      }
      await api.chatgptSignout(provider.id);
      setCatalog(null);
      toast(t("已退出 ChatGPT", "Signed out of ChatGPT"));
      onChanged();
    });

  // 指向这个提供方、某个模型的用途
  const usagesOf = (model: string) =>
    (Object.keys(USAGE_LABEL) as Usage[]).filter((u) => assignments[u]?.provider === provider.id && assignments[u]?.model === model);
  const providerUsages = provider.usedBy as Usage[];

  // 保存模型选择；去掉的模型正被用途使用时，后端会清掉那条分配（C025-fix），这里先说一声
  const persistModels = (models: string[], message: string) =>
    run(async () => {
      const lost = provider.models.filter((m) => !models.includes(m)).flatMap(usagesOf);
      if (lost.length > 0 && !window.confirm(t(`会一起清掉用途分配里的${usageNames(lost)}，之后要重新分配。继续？`,
        `This also clears these model assignments: ${usageNames(lost)}. You will need to assign them again. Continue?`))) {
        setSelected(provider.models);
        return;
      }
      await api.saveProvider(provider.id, {
        preset: provider.preset,
        format: provider.format,
        baseUrl: provider.baseUrl,
        models,
      });
      if (lost.length > 0) {
        onCleared(lost);
      }
      toast(message);
      onChanged();
    });

  const saveModels = () => persistModels(selected, t("模型选择已保存", "Model selection saved"));

  // 已保存的模型点 ×：立即保存，免得只在页面上消失、刷新后又回来
  function removeModel(model: string) {
    const next = selected.filter((m) => m !== model);
    if (provider.models.includes(model)) {
      void persistModels(next, t(`已移除 ${model}`, `Removed ${model}`)); // 成功后重新加载；失败时模型留在列表里，错误显示在删除按钮旁
    } else {
      setSelected(next);
    }
  }

  const remove = () =>
    run(async () => {
      const also = providerUsages.length > 0 ? t(`\n用途分配里的${usageNames(providerUsages)}也会清空，之后要重新分配。`,
        `\nThis also clears these model assignments: ${usageNames(providerUsages)}. You will need to assign them again.`) : "";
      const what = isChatGpt ? "" : t("它在 .env 里的 Key 也会一起删掉。", " Its key in .env is deleted too.");
      if (window.confirm(t(`删除提供方 ${provider.id}？${what}${also}`, `Delete provider ${provider.id}?${what}${also}`))) {
        await api.deleteProvider(provider.id);
        onCleared(providerUsages);
        toast(t(`已删除 ${provider.id}`, `Deleted ${provider.id}`));
        onChanged();
      }
    });

  async function test(model: string) {
    setTesting(model);
    try {
      const result = await api.test(provider.id, model);
      setTests((old) => ({ ...old, [model]: result }));
      setError(null);
      onChanged();
    } catch (e) {
      setError(errorText(e));
    } finally {
      setTesting(null);
    }
  }

  function toggle(model: string) {
    setSelected((old) => (old.includes(model) ? old.filter((m) => m !== model) : [...old, model]));
  }

  function addModel(raw: string) {
    const name = raw.trim();
    if (name) {
      setSelected((old) => (old.includes(name) ? old : [...old, name]));
    }
    setSearch("");
  }

  function onSearch(value: string) {
    // 从 datalist 里选中一项时，值和目录里的某个模型完全一致：直接加入
    if (catalog?.includes(value) && !selected.includes(value)) {
      addModel(value);
    } else {
      setSearch(value);
    }
  }

  const dirty = selected.join("\n") !== provider.models.join("\n");
  const listId = `ms-catalog-${provider.id}`;
  const keyNotNeeded = !!preset && !preset.keyRequired;

  return (
    <div className="provider">
      <div className="provider-head">
        <div>
          <strong>{provider.id}</strong>{" "}
          <span className="chip muted">{preset?.label ?? provider.preset}</span>{" "}
          <span className="chip">{FORMAT_LABEL[provider.format]}</span>{" "}
          {providerUsages.length > 0 && <span className="chip good">{t("用作", "Used as")} {usageNames(providerUsages)}</span>}
          {!isChatGpt && <div className="mono muted small">{provider.baseUrl}</div>}
        </div>
        <div className="ms-head-actions">
          {error && <span className="error small">{error}</span>}
          <button className="danger btn-xs" disabled={busy} onClick={remove}>{t("删除", "Delete")}</button>
        </div>
      </div>

      {isChatGpt ? (
        <div className="ms-chatgpt">
          {signedIn ? (
            <div className="row">
              <span className="chip good">Using ChatGPT plan{provider.account?.email ? ` · ${provider.account.email}` : ""}</span>
              <a href={CHATGPT_USAGE_URL} target="_blank" rel="noopener">Manage usage</a>
              <button className="btn-xs" disabled={busy} onClick={signOut}>Sign out</button>
            </div>
          ) : pending ? (
            <div className="row">
              <span className="chip wait">{t("等待浏览器里完成登录…", "Waiting for sign-in in the browser…")}</span>
              <a href={signin.url} target="_blank" rel="noopener">{t("没打开浏览器？点这里", "Browser didn't open? Click here")}</a>
              <button className="ghost btn-xs" onClick={() => setSignin(null)}>{t("取消", "Cancel")}</button>
            </div>
          ) : (
            <div className="row">
              <button className="primary" disabled={busy} onClick={startSignin}>Continue with ChatGPT</button>
              {signin?.state === "error" && <span className="error small">{signin.error}</span>}
            </div>
          )}
          {!signedIn && (
            <p className="muted small">{t("在你自己的浏览器里登录 ChatGPT，使用订阅内的 Work/Codex 额度；JobApply 不接触你的密码。", "Sign in to ChatGPT in your own browser to use your plan's Work/Codex quota. JobApply never sees your password.")}</p>
          )}
        </div>
      ) : (
      <div className="row">
        <span>
          Key{" "}
          {provider.keySet ? <span className="chip good">{t("已设置", "Set")} ····{provider.keyLast4}</span>
            : <span className="chip muted">{keyNotNeeded ? t("本地不需要", "Not needed locally") : t("未设置", "Not set")}</span>}
        </span>
        <input type="password" autoComplete="off" value={key} placeholder={t(`写进 storage/settings/.env 的 ${provider.keyVariable}`, `Saved as ${provider.keyVariable} in storage/settings/.env`)}
          onChange={(e) => setKey(e.target.value)} />
        <button className={key.trim() ? "primary" : undefined} disabled={busy || !key.trim()} onClick={saveKey}>{t("保存 Key", "Save key")}</button>
      </div>
      )}

      {(!isChatGpt || signedIn) && (
      <div className="row">
        <button disabled={busy} onClick={loadCatalog}>{t("拉取模型列表", "Load model list")}</button>
        <input list={listId} value={search} spellCheck={false} autoComplete="off"
          placeholder={catalog ? t("搜索模型，回车或选中即加入", "Search models; press Enter or select to add")
            : t("手填模型名，回车加入（拉到列表后可搜索）", "Type a model name and press Enter (searchable once the list loads)")}
          onChange={(e) => onSearch(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              e.preventDefault();
              addModel(search);
            }
          }} />
        <datalist id={listId}>
          {(catalog ?? []).filter((m) => !selected.includes(m)).map((m) => <option key={m} value={m} label={labels[m]} />)}
        </datalist>
        <button disabled={!search.trim()} onClick={() => addModel(search)}>{t("加入", "Add")}</button>
      </div>
      )}

      {catalog && <CatalogPanel catalog={catalog} labels={labels} selected={selected} onToggle={toggle} />}

      {selected.length > 0 && (
        <ul className="models ms-selected">
          {selected.map((model) => {
            const saved = provider.models.includes(model);
            return (
              <li key={model}>
                <span className="mono">{model}</span>
                {saved ? (
                  <button className="btn-xs" disabled={testing !== null} onClick={() => test(model)}>
                    {testing === model ? t("测试中…", "Testing…") : t("测试", "Test")}
                  </button>
                ) : <span className="chip inp">{t("未保存", "Unsaved")}</span>}
                <TestSummary result={tests[model]} record={provider.tested.find((t) => t.model === model)} />
                {saved && usagesOf(model).length > 0 && <span className="chip">{t("用作", "Used as")} {usageNames(usagesOf(model))}</span>}
                <button className="ghost btn-xs ms-remove" title={t("移除", "Remove")} aria-label={t(`移除 ${model}`, `Remove ${model}`)} disabled={busy}
                  onClick={() => removeModel(model)}>×</button>
              </li>
            );
          })}
        </ul>
      )}
      {(dirty || provider.models.length > 0) && (
        <button className={dirty ? "primary" : undefined} disabled={busy || !dirty} onClick={saveModels}>{t("保存模型选择", "Save model selection")}</button>
      )}

      {!isChatGpt && (
        <details className="ms-advanced">
          <summary>{t("高级 · 自定义请求头", "Advanced · Custom headers")}{provider.headers.length > 0 ? t(`（${provider.headers.length}）`, ` (${provider.headers.length})`) : ""}</summary>
          <HeadersEditor provider={provider} onChanged={onChanged} />
        </details>
      )}
    </div>
  );
}

// 拉到的模型目录：默认收起的下拉面板，展开后可筛选、勾选；点面板外或再点面板头收起
function CatalogPanel({ catalog, labels, selected, onToggle }: { catalog: string[]; labels: Record<string, string>; selected: string[]; onToggle: (m: string) => void }) {
  const [open, setOpen] = useState(false);
  const [filter, setFilter] = useState("");
  const ref = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open) {
      return;
    }
    const close = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) {
        setOpen(false);
      }
    };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
  }, [open]);

  const all = Array.from(new Set([...selected, ...catalog]));
  const q = filter.trim().toLowerCase();
  const shown = all
    .filter((m) => !q || m.toLowerCase().includes(q) || (labels[m] ?? "").toLowerCase().includes(q))
    .sort((a, b) => Number(selected.includes(b)) - Number(selected.includes(a)));

  return (
    <div className="ms-panel" ref={ref}>
      <button type="button" className="ms-panel-head" aria-expanded={open} onClick={() => setOpen(!open)}>
        <span>{t(`已选 ${selected.length} 个 · 共 ${catalog.length} 个`, `${selected.length} selected · ${catalog.length} total`)}</span>
        <span className="muted">{open ? "▴" : "▾"}</span>
      </button>
      {open && (
        <div className="ms-panel-body">
          <input value={filter} autoFocus spellCheck={false} placeholder={t("筛选", "Filter")} onChange={(e) => setFilter(e.target.value)} />
          <ul className="ms-panel-list">
            {shown.map((model) => (
              <li key={model}>
                <label>
                  <input type="checkbox" checked={selected.includes(model)} onChange={() => onToggle(model)} />
                  <span className="mono">{model}</span>
                  {labels[model] && labels[model] !== model && <span className="muted small">{labels[model]}</span>}
                </label>
              </li>
            ))}
            {shown.length === 0 && <li className="muted small">{t("没有匹配的模型", "No matching models")}</li>}
          </ul>
        </div>
      )}
    </div>
  );
}

interface HeaderRow {
  name: string;
  value: string;
  secret: boolean;
  set: boolean;
}

function rowsOf(headers: ProviderHeader[]): HeaderRow[] {
  return headers.map((h) => ({ name: h.name, value: h.secret ? "" : h.value ?? "", secret: h.secret, set: h.set }));
}

function HeadersEditor({ provider, onChanged }: { provider: Provider; onChanged: () => void }) {
  const [rows, setRows] = useState<HeaderRow[]>(() => rowsOf(provider.headers));
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => setRows(rowsOf(provider.headers)), [provider.headers]);

  const strip = (list: HeaderRow[]) => JSON.stringify(list.map(({ name, value, secret }) => [name, value, secret]));
  const dirty = strip(rows) !== strip(rowsOf(provider.headers));

  function update(index: number, patch: Partial<HeaderRow>) {
    setRows((old) => old.map((row, i) => (i === index ? { ...row, ...patch } : row)));
  }

  async function save() {
    setBusy(true);
    try {
      const headers = rows
        .filter((r) => r.name.trim() || r.value.trim())
        .map((r) => ({ name: r.name.trim(), value: r.value, secret: r.secret }));
      await api.saveHeaders(provider.id, headers);
      setError(null);
      toast(t("请求头已保存", "Headers saved"));
      onChanged();
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="ms-headers">
      {rows.length > 0 && (
        <table className="ms-headers-table">
          <thead>
            <tr><th>{t("名字", "Name")}</th><th>{t("值", "Value")}</th><th>{t("密钥", "Secret")}</th><th /></tr>
          </thead>
          <tbody>
            {rows.map((row, i) => (
              <tr key={i}>
                <td>
                  <input className="mono" value={row.name} spellCheck={false} autoComplete="off" placeholder="X-Header-Name"
                    onChange={(e) => update(i, { name: e.target.value })} />
                </td>
                <td>
                  <input type={row.secret ? "password" : "text"} value={row.value} spellCheck={false} autoComplete="off"
                    placeholder={row.secret ? (row.set ? t("已设置（留空不改）", "Set (leave blank to keep)") : t("未设置", "Not set")) : t("值或 ${变量名}", "Value or ${VARIABLE}")}
                    onChange={(e) => update(i, { value: e.target.value })} />
                </td>
                <td>
                  <input type="checkbox" checked={row.secret} aria-label={t("密钥", "Secret")}
                    onChange={(e) => update(i, { secret: e.target.checked })} />
                </td>
                <td>
                  <button className="ghost btn-xs" title={t("删除这一行", "Delete this row")} aria-label={t("删除这一行", "Delete this row")}
                    onClick={() => setRows((old) => old.filter((_, j) => j !== i))}>×</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <div className="ms-actions">
        <button className="btn-xs" onClick={() => setRows((old) => [...old, { name: "", value: "", secret: false, set: false }])}>
          {t("添加一行", "Add row")}
        </button>
        <button className={dirty ? "primary btn-xs" : "btn-xs"} disabled={busy || !dirty} onClick={save}>{t("保存请求头", "Save headers")}</button>
      </div>
      <p className="muted small">
        {t("值可以写 ${变量名}，运行时和 Key 一样从 .env 解析；勾「密钥」的值写进 storage/settings/.env，models.yaml 里只留占位符。",
          "Values can use ${VARIABLE}, resolved from .env at run time like keys. Values marked “Secret” are saved in storage/settings/.env; models.yaml keeps only a placeholder.")}
      </p>
      {error && <p className="error">{error}</p>}
    </div>
  );
}

function TestSummary({ result, record }: { result?: TestResult; record?: Provider["tested"][number] }) {
  if (result) {
    if (!result.ok) {
      return (
        <>
          <span className="chip bad">{t("失败", "Failed")}</span>
          <span className="error small ms-test-error">{result.error}</span>
        </>
      );
    }
    return (
      <span className={result.supportsTools ? "chip good" : "chip wait"}
        title={result.promptTokens != null ? `${result.model} · ${result.promptTokens} / ${result.completionTokens} tokens` : result.model}>
        {result.supportsTools ? t("支持工具调用", "Supports tool calls") : t("不支持工具调用", "No tool call support")} · {result.latencyMs} ms
      </span>
    );
  }
  if (record) {
    const cls = !record.ok ? "chip bad" : record.tools ? "chip good" : "chip wait";
    return (
      <span className={cls} title={t("上次测试的结果", "Last test result")}>
        {t("上次：", "Last: ")}{record.ok ? (record.tools ? t("支持工具调用", "supports tool calls") : t("不支持", "no tool call support")) : t("失败", "failed")} · {record.latencyMs} ms
      </span>
    );
  }
  return null;
}

function Assignments({ settings, cleared, onSaved }: { settings: Settings; cleared: Usage[]; onSaved: () => void }) {
  const [values, setValues] = useState<Record<Usage, string>>(() => initial(settings));
  const [thinking, setThinking] = useState<Record<Usage, Thinking | "">>(() => initialThinking(settings));
  const [windows, setWindows] = useState<Record<Usage, string>>(() => initialWindows(settings));
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setValues(initial(settings));
    setThinking(initialThinking(settings));
    setWindows(initialWindows(settings));
  }, [settings]);

  // DeepSeek / Gemini（OpenAI 格式、模型名含 deepseek / gemini）和 ChatGPT 套餐的模型（C028）才有「思考」下拉；
  // 其它模型保存时不带 thinking
  const thinkingOptions = (value: string): ThinkingOption[] | null => {
    const parsed = parse(value);
    const provider = parsed && settings.providers.find((p) => p.id === parsed.provider);
    if (parsed && provider?.format === "chatgpt") {
      return GPT_THINKING;
    }
    if (!parsed || provider?.format !== "openai") {
      return null;
    }
    const model = parsed.model.toLowerCase();
    if (model.includes("deepseek")) {
      return DEEPSEEK_THINKING;
    }
    if (model.includes("gemini")) {
      return model.includes("gemini-2.5-flash") ? GEMINI_25_FLASH_THINKING : GEMINI_THINKING;
    }
    return null;
  };
  // 存的值不在当前模型的档位里（比如从 DeepSeek「最高」换到 Gemini）就当默认，保存时不带
  const thinkingValue = (usage: Usage): Thinking | "" => {
    const choices = thinkingOptions(values[usage]);
    return choices?.some((option) => option.value === thinking[usage]) ? thinking[usage] : "";
  };

  const assignment = (usage: Usage): Assignment | null => {
    const parsed = parse(values[usage]);
    if (!parsed) {
      return null;
    }
    const value = thinkingValue(usage);
    const rawWindow = windows[usage].trim();
    let contextWindow = 0;
    if (rawWindow) {
      if (!/^\d+$/.test(rawWindow)) {
        throw new Error(t("上下文窗口请填写正整数，或留空按模型默认", "Enter a positive whole number for the context window, or leave it blank for the model default"));
      }
      const n = Number(rawWindow);
      if (n < 4096 || n > 10_000_000) {
        throw new Error(t("上下文窗口需在 4096 到 10000000 之间，或留空按模型默认", "The context window must be between 4096 and 10000000, or blank for the model default"));
      }
      contextWindow = n;
    }
    return value ? { ...parsed, thinking: value, contextWindow } : { ...parsed, contextWindow };
  };

  const options = settings.providers.flatMap((provider) =>
    provider.models.map((model) => {
      const test = provider.tested.find((t) => t.model === model);
      return { value: `${provider.id}\n${model}`, label: `${provider.id} / ${model}`, tools: !!test?.ok && !!test.tools };
    }),
  );

  async function save() {
    setBusy(true);
    try {
      await api.assign(assignment("main"), assignment("auxiliary"), assignment("cross_check"));
      setError(null);
      toast(t("已保存，立即生效", "Saved, effective immediately"));
      onSaved();
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="card">
      <h2>{t("用途分配", "Model assignments")}</h2>
      <div className="form-grid">
        {USAGES.map(({ usage, label, hint }) => (
          <div key={usage} className="usage">
            <label>
              {t(label)}
              <select
                value={values[usage]}
                onChange={(e) => {
                  const next = e.target.value;
                  setValues({ ...values, [usage]: next });
                  if (next !== values[usage]) {
                    setWindows({ ...windows, [usage]: "" });
                  }
                }}
              >
                <option value="">{t("（不分配）", "(Not assigned)")}</option>
                {options.map((option) => (
                  <option key={option.value} value={option.value} disabled={usage === "main" && !option.tools}>
                    {option.label}{usage === "main" && !option.tools ? t("（没有通过工具调用测试）", " (has not passed the tool call test)") : ""}
                  </option>
                ))}
              </select>
              <span className="muted small">{t(hint)}</span>
              {cleared.includes(usage) && !settings.assignments[usage] && (
                <span className="error small">{t("随删除清空了，请重新选一个再保存", "Cleared by the deletion. Choose another model and save.")}</span>
              )}
            </label>
            {thinkingOptions(values[usage]) && (
              <label>
                {t("思考", "Thinking")}
                <select value={thinkingValue(usage)}
                  onChange={(e) => setThinking({ ...thinking, [usage]: e.target.value as Thinking | "" })}>
                  {thinkingOptions(values[usage])!.map((option) => (
                    <option key={option.value} value={option.value}>{t(option.label)}</option>
                  ))}
                </select>
              </label>
            )}
            {values[usage] && (
              <label>
                {t("上下文窗口（可选）", "Context window (optional)")}
                <input
                  type="number"
                  inputMode="numeric"
                  min={4096}
                  max={10000000}
                  step={1024}
                  placeholder={t("留空按模型默认", "Blank = model default")}
                  value={windows[usage]}
                  onChange={(e) => setWindows({ ...windows, [usage]: e.target.value })}
                />
              </label>
            )}
          </div>
        ))}
      </div>
      <div className="ms-actions">
        <button className="primary" disabled={busy} onClick={save}>{t("保存分配", "Save assignments")}</button>
      </div>
      {error && <p className="error">{error}</p>}
      <p className="muted small ms-footnote">
        {t("思考过程：OpenAI 兼容的推理模型（例如 DeepSeek）和 ChatGPT 套餐的模型返回了思考内容时，会显示在对话的「过程」里；Anthropic 格式暂不开启思考（现用的 Spring AI 版本没法在工具调用的多轮对话里把思考原样发回给模型）。",
          "Thinking: when OpenAI-compatible reasoning models (such as DeepSeek) or ChatGPT plan models return their thinking, it appears with the steps in the chat. Thinking is not yet enabled for the Anthropic format (the current Spring AI version cannot send it back unchanged in multi-turn tool calls). ")}{t(PRIVACY)}
      </p>
    </section>
  );
}

function initial(settings: Settings): Record<Usage, string> {
  const value = (a?: Assignment) => (a ? `${a.provider}\n${a.model}` : "");
  return {
    main: value(settings.assignments.main),
    auxiliary: value(settings.assignments.auxiliary),
    cross_check: value(settings.assignments.cross_check),
  };
}

function initialThinking(settings: Settings): Record<Usage, Thinking | ""> {
  const value = (a?: Assignment) => a?.thinking ?? "";
  return {
    main: value(settings.assignments.main),
    auxiliary: value(settings.assignments.auxiliary),
    cross_check: value(settings.assignments.cross_check),
  };
}

function initialWindows(settings: Settings): Record<Usage, string> {
  const value = (a?: Assignment) => (a?.contextWindow && a.contextWindow > 0 ? String(a.contextWindow) : "");
  return {
    main: value(settings.assignments.main),
    auxiliary: value(settings.assignments.auxiliary),
    cross_check: value(settings.assignments.cross_check),
  };
}

function parse(value: string): Assignment | null {
  if (!value) {
    return null;
  }
  const [provider, model] = value.split("\n");
  return { provider, model };
}
