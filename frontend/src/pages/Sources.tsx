import { useCallback, useEffect, useState } from "react";
import { api, errorText, type DirectoryListing, type ImportRun, type RepoSummary, type Source } from "../api";
import { locale, plural, t, texts } from "../i18n";

const NOTICE = {
  zh: "秘密文件（.env、私钥、证书、credentials / secret 一类）按名字跳过，不会被读取；本地目录和 GitHub 仓库只读、不复制。" +
    "这一步只扫描和估算，不调用模型；开始整理以后，扫描出的文字会发给你配置的模型。",
  en: "Secret files (.env, private keys, certificates, credentials / secret files) are skipped by name and never read. Local folders and GitHub repositories are read-only and not copied. " +
    "This step only scans and estimates, without calling a model. Once extraction starts, the scanned text is sent to the model you configured.",
};

const KIND: Record<string, string> = texts({
  doc: { zh: "文档", en: "Document" },
  manifest: { zh: "依赖清单", en: "Dependency manifest" },
  structured: { zh: "结构化", en: "Structured data" },
  source: { zh: "源代码（前 40 行）", en: "Source code (first 40 lines)" },
  tree: { zh: "文件列表", en: "File list" },
});

// onReview：估算以后去「整理与确认」页签确认并开始整理（C004-A-2）
export default function Sources({ onReview }: { onReview: (runId: string) => void }) {
  const [sources, setSources] = useState<Source[]>([]);
  const [type, setType] = useState<"dir" | "github">("dir");
  const [location, setLocation] = useState("");
  const [repos, setRepos] = useState<{ owner: string; repositories: RepoSummary[] } | null>(null);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [run, setRun] = useState<ImportRun | null>(null);
  const [listing, setListing] = useState<DirectoryListing | null>(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ kind: "ok" | "warn" | "error"; text: string } | null>(null);

  const reload = useCallback(async () => {
    try {
      setSources((await api.sources()).sources);
    } catch (e) {
      setMessage({ kind: "error", text: errorText(e) });
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  async function register(kind: "dir" | "github", value: string) {
    setBusy(true);
    setMessage(null);
    try {
      const result = await api.registerSource(kind, value);
      if ("repositories" in result) {
        setRepos(result);
        setMessage({ kind: "ok", text: t(`${result.owner} 有 ${result.repositories.length} 个公开仓库，选一个登记`,
          `${result.owner} has ${plural(result.repositories.length, "public repository", "public repositories")}. Pick one to add.`) });
      } else {
        setRepos(null);
        setLocation("");
        setMessage(result.duplicate
          ? { kind: "warn", text: t(`已登记过（${result.source.key}）`, `Already added (${result.source.key})`) }
          : { kind: "ok", text: t(`登记为 ${result.source.key}`, `Added as ${result.source.key}`) });
        await reload();
      }
    } catch (e) {
      setMessage({ kind: "error", text: errorText(e) });
    } finally {
      setBusy(false);
    }
  }

  // 目录选择框：从输入框里的路径（没有就从主目录）开始，一层层点进去
  async function browse(path?: string) {
    try {
      setListing(await api.browse(path));
      setMessage(null);
    } catch (e) {
      setMessage({ kind: "error", text: errorText(e) });
    }
  }

  async function remove(key: string) {
    if (!window.confirm(t(`删除登记 ${key}？不会删除目录或仓库里的任何东西。`, `Remove source ${key}? Nothing in the folder or repository will be deleted.`))) {
      return;
    }
    try {
      await api.deleteSource(key);
      setSelected((prev) => { const next = new Set(prev); next.delete(key); return next; });
      await reload();
    } catch (e) {
      setMessage({ kind: "error", text: errorText(e) });
    }
  }

  async function estimate() {
    setBusy(true);
    setMessage(null);
    try {
      setRun(await api.estimate(sources.filter((s) => selected.has(s.key)).map((s) => s.key)));
      await reload();
    } catch (e) {
      setMessage({ kind: "error", text: errorText(e) });
    } finally {
      setBusy(false);
    }
  }

  function toggle(key: string) {
    setSelected((prev) => {
      const next = new Set(prev);
      if (next.has(key)) { next.delete(key); } else { next.add(key); }
      return next;
    });
  }

  return (
    <>
      <section className="card">
        <h2>{t("登记来源", "Add a source")}</h2>
        <div className="row">
          <select value={type} onChange={(e) => setType(e.target.value as "dir" | "github")}>
            <option value="dir">{t("本地目录", "Local folder")}</option>
            <option value="github">{t("GitHub 公开仓库", "Public GitHub repository")}</option>
          </select>
          <input value={location} onChange={(e) => setLocation(e.target.value)}
            placeholder={type === "dir" ? t("目录的绝对路径，或者「文件来自于「/Users/你/projects/demo」」", "Absolute folder path, e.g. /Users/you/projects/demo")
              : t("https://github.com/owner/repo、owner/repo，或者只写 owner", "https://github.com/owner/repo, owner/repo, or just owner")} />
          {type === "dir" && (
            <button disabled={busy} onClick={() => void browse(location.trim() || undefined)}>{t("浏览…", "Browse…")}</button>
          )}
          <button disabled={busy || !location.trim()} onClick={() => void register(type, location)}>{t("登记", "Add")}</button>
        </div>
        {type === "dir" && listing && (
          <div className="provider">
            <div className="provider-head">
              <span className="mono small">{listing.path}</span>
              <span className="row">
                {listing.parent && <button onClick={() => void browse(listing.parent!)}>{t("上一级", "Up one level")}</button>}
                <button disabled={busy || !listing.registrable}
                  onClick={() => { setListing(null); void register("dir", listing.path); }}>
                  {listing.registrable ? t("登记这个目录", "Add this folder") : t("这个目录不能登记", "This folder can't be added")}
                </button>
                <button onClick={() => setListing(null)}>{t("关闭", "Close")}</button>
              </span>
            </div>
            {listing.directories.length === 0 ? (
              <p className="muted small">{t("没有子目录（隐藏目录、node_modules 这类生成目录和秘密目录不列）。",
                "No subfolders (hidden, secret and generated folders such as node_modules aren't listed).")}</p>
            ) : (
              <ul className="models">
                {listing.directories.map((dir) => (
                  <li key={dir.path}>
                    <button onClick={() => void browse(dir.path)}>📁 {dir.name}</button>
                    {!dir.registrable && <span className="muted small">{t("不能登记（storage）", "Can't be added (storage)")}</span>}
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}
        {repos && (
          <ul className="models">
            {repos.repositories.map((repo) => (
              <li key={repo.fullName}>
                <span className="mono">{repo.fullName}</span>
                {repo.fork && <span className="muted small">fork</span>}
                {repo.archived && <span className="muted small">{t("已归档", "archived")}</span>}
                <span className="muted small">{repo.description}</span>
                <button disabled={busy} onClick={() => void register("github", repo.fullName)}>{t("登记", "Add")}</button>
              </li>
            ))}
          </ul>
        )}
        {message && <p className={message.kind}>{message.text}</p>}
        <p className="privacy">{t(NOTICE)}</p>
      </section>
      <section className="card">
        <h2>{t("已登记", "Added sources")}</h2>
        {sources.length === 0 ? (
          <p className="muted">{t("还没有登记任何来源。", "No sources added yet.")}</p>
        ) : (
          <>
            <table className="assets">
              <thead>
                <tr><th></th><th>{t("键", "Key")}</th><th>{t("位置", "Location")}</th><th>{t("最近扫描", "Last scanned")}</th><th>{t("文件数", "Files")}</th><th></th></tr>
              </thead>
              <tbody>
                {sources.map((source) => (
                  <tr key={source.key}>
                    <td><input type="checkbox" checked={selected.has(source.key)} onChange={() => toggle(source.key)} /></td>
                    <td className="mono">{source.key}<div className="muted small">{source.type === "dir" ? t("本地目录", "Local folder") : "GitHub"}</div></td>
                    <td className="mono">{source.location}
                      {source.version && <div className="muted small">{source.version.slice(0, 22)}</div>}</td>
                    <td className="small">{source.lastScannedAt || "—"}</td>
                    <td>{source.fileCount || "—"}</td>
                    <td><button className="danger" onClick={() => void remove(source.key)}>{t("删除登记", "Remove")}</button></td>
                  </tr>
                ))}
              </tbody>
            </table>
            <div className="row">
              <button disabled={busy || selected.size === 0} onClick={() => void estimate()}>
                {busy ? t("扫描中…", "Scanning…") : t(`估算（${selected.size} 个来源）`, `Estimate (${plural(selected.size, "source")})`)}
              </button>
            </div>
          </>
        )}
      </section>
      {run && run.estimate && <Estimate run={run} onReview={onReview} />}
    </>
  );
}

function Estimate({ run, onReview }: { run: ImportRun; onReview: (runId: string) => void }) {
  const estimate = run.estimate!;
  return (
    <section className="card">
      <h2>{t("估算", "Estimate")} · {run.id}</h2>
      <div className="stats">
        <div><span className="muted small">{t("文字量", "Text")}</span><strong>{t(`${estimate.chars.toLocaleString(locale())} 字`, `${estimate.chars.toLocaleString(locale())} characters`)}</strong></div>
        <div><span className="muted small">{t("预计模型调用", "Estimated model calls")}</span><strong>{t(`${estimate.modelCalls} 次`, `${estimate.modelCalls}`)}</strong></div>
        <div><span className="muted small">{t("GitHub 调用（已用 / 整理时）", "GitHub calls (used / during extraction)")}</span>
          <strong>{estimate.githubCallsUsed} / {estimate.githubCallsPlanned}</strong></div>
      </div>
      {estimate.warnings.map((warning, i) => <p key={i} className="warn">{warning}</p>)}
      {estimate.sources.map((source) => (
        <div key={source.key} className="provider">
          <div className="provider-head">
            <div>
              <strong className="mono">{source.key}</strong> <span className="mono small">{source.location}</span>
              <div className="muted small">
                {t(`读 ${source.scan.files.length} 项，${source.scan.chars.toLocaleString(locale())} 字；模型 ${source.modelCalls} 次`,
                  `Reads ${plural(source.scan.files.length, "item")}, ${source.scan.chars.toLocaleString(locale())} characters; ${plural(source.modelCalls, "model call")}`)}
                {source.type === "github" && t(`；GitHub 已用 ${source.scan.githubCalls} 次，整理时还要 ${source.githubCallsPlanned} 次`,
                  `; ${plural(source.scan.githubCalls, "GitHub call")} used, ${source.githubCallsPlanned} more during extraction`)}
              </div>
            </div>
          </div>
          {source.scan.commits && (
            <p className="small">
              {t(`提交 ${source.scan.commits.count} 个`, plural(source.scan.commits.count, "commit"))}
              {source.scan.commits.firstAt && t(`（${source.scan.commits.firstAt.slice(0, 10)} – ${source.scan.commits.lastAt?.slice(0, 10)}）`,
                ` (${source.scan.commits.firstAt.slice(0, 10)} – ${source.scan.commits.lastAt?.slice(0, 10)})`)}
              {source.scan.commits.ownPercent !== null && t(`，本人约 ${source.scan.commits.ownPercent}%`, `, about ${source.scan.commits.ownPercent}% yours`)}
            </p>
          )}
          <details>
            <summary>{t(`会读的文件（${source.scan.files.length}）`, `Files to read (${source.scan.files.length})`)}</summary>
            <ul>
              {source.scan.files.map((file) => (
                <li key={file.path}><span className="mono">{file.path}</span> · {KIND[file.kind] ?? file.kind} · {t(`${file.chars.toLocaleString(locale())} 字`, `${file.chars.toLocaleString(locale())} characters`)}</li>
              ))}
            </ul>
          </details>
          <details>
            <summary>{t(`跳过的文件（${source.scan.skipped.length}）`, `Skipped files (${source.scan.skipped.length})`)}</summary>
            <ul>
              {source.scan.skipped.map((file) => (
                <li key={file.path}><span className="mono">{file.path}</span> · <span className="muted">{file.reason}</span></li>
              ))}
            </ul>
          </details>
        </div>
      ))}
      <div className="row">
        <button disabled={estimate.overLimit} onClick={() => onReview(run.id)}>{t("去「整理与确认」开始整理", "Go to “Extract & confirm” to start")}</button>
      </div>
    </section>
  );
}
