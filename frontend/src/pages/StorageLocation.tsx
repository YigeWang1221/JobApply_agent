import { useEffect, useState, type ReactNode } from "react";
import { api, errorText, type AppStorage, type StorageCheck } from "../api";
import { plural, t, texts, useLang } from "../i18n";
import { shell } from "../shell";
import { toast } from "../toast";

const SOURCE: Record<AppStorage["source"], string> = texts({
  override: { zh: "命令行 / 环境变量指定", en: "set by command line / environment variable" },
  "app-config": { zh: "app.yaml", en: "app.yaml" },
  default: { zh: "默认", en: "default" },
});

function checkText(check: StorageCheck): string {
  if (!check.ok) return check.problem ?? t("不能用这个位置", "This location can't be used");
  if (check.kind === "jobapply") return t(`发现已有数据：${check.projects} 个 Project`, `Existing data found: ${plural(check.projects, "Project")}`);
  if (check.kind === "other") return t("文件夹里有别的文件（JobApply 会在里面建自己的目录）",
    "The folder contains other files (JobApply will create its own folders inside)");
  return t("空文件夹，将新建", "Empty folder; a new workspace will be created");
}

// 选一个位置并保存：App 里走外壳的选文件夹框，开发版是路径输入框。保存后 App 重启后端，开发版提示手动重启
function ChooseFolder({ initial, onDone }: { initial: string; onDone?: () => void }) {
  const [path, setPath] = useState(initial);
  const [check, setCheck] = useState<StorageCheck | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useState(false);

  async function inspect(candidate: string) {
    setPath(candidate);
    setError(null);
    try {
      setCheck(await api.checkAppStorage(candidate));
    } catch (e) {
      setCheck(null);
      setError(errorText(e));
    }
  }

  useEffect(() => {
    if (initial) void inspect(initial);
  }, [initial]);

  async function pick() {
    const chosen = await shell.pickFolder();
    if (chosen) await inspect(chosen);
  }

  async function save() {
    setBusy(true);
    try {
      await api.saveAppStorage(path);
      setSaved(true);
      onDone?.();
      if (shell.available()) {
        toast(t("已切换，正在重启", "Location changed. Restarting…"));
        shell.restartBackend();
      }
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  if (saved && !shell.available()) {
    return <p className="warn">{t(`已保存到 app.yaml。请重启后端，重启后用新位置：${path}`,
      `Saved to app.yaml. Restart the backend to use the new location: ${path}`)}</p>;
  }
  return (
    <div>
      {shell.available() ? (
        <button onClick={pick} disabled={busy}>{t("选择文件夹…", "Choose folder…")}</button>
      ) : (
        <div className="row">
          <input value={path} placeholder={t("/绝对路径/storage", "/absolute/path/to/storage")} onChange={(e) => setPath(e.target.value)} />
          <button onClick={() => inspect(path)} disabled={busy || !path}>{t("检查", "Check")}</button>
        </div>
      )}
      {check && (
        <p className={check.ok ? (check.kind === "other" ? "warn" : "muted") : "error"}>
          {t(`${check.path}：${checkText(check)}`, `${check.path}: ${checkText(check)}`)}
        </p>
      )}
      {error && <p className="error">{error}</p>}
      <button className="primary" onClick={save} disabled={busy || !check?.ok || check.path !== path.trim()}>{t("确定", "Save")}</button>
    </div>
  );
}

// 第一次打开（macapp，没有 app.yaml 也没有命令行指定）：先选数据位置再进主界面
function FirstRun({ storage }: { storage: AppStorage }) {
  const [mode, setMode] = useState<"default" | "custom">("default");
  return (
    <div className="firstrun" onMouseDown={(e) => {
      if (e.target === e.currentTarget) {
        shell.startDrag();
      }
    }}>
      <section className="card firstrun-card">
        <div className="firstrun-head">
          <span className="brand-badge" aria-hidden="true">J</span>
          <div>
            <h1>{t("欢迎使用 JobApply", "Welcome to JobApply")}</h1>
            <p className="muted">{t("先选择一个本地文件夹，用来存放你的 Project、投递台账、简历与设置。之后随时可在设置页修改。",
              "Choose a local folder for your Projects, application tracker, resumes and settings. You can change it later in Settings.")}</p>
          </div>
        </div>
        <div className="seg storage-mode" role="group" aria-label={t("数据位置", "Data location")}>
          <button type="button" aria-pressed={mode === "default"} onClick={() => setMode("default")}>{t("默认位置", "Default location")}</button>
          <button type="button" aria-pressed={mode === "custom"} onClick={() => setMode("custom")}>{t("选择文件夹…", "Choose folder…")}</button>
        </div>
        <p className="muted small">
          {mode === "default" ? <>{t("默认：", "Default: ")}<code>{storage.defaultRoot}</code></> : t("可以选仓库里已有的 storage/ 或任意空目录", "Choose an existing storage/ folder in the repo, or any empty folder")}
        </p>
        <ChooseFolder key={mode} initial={mode === "default" ? storage.defaultRoot : ""} />
      </section>
    </div>
  );
}

// 启动时问一次后端：要选位置时先显示「选数据位置」，否则直接进主界面
export function StorageGate({ children }: { children: ReactNode }) {
  useLang();
  const [storage, setStorage] = useState<AppStorage | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    api.appStorage().then(setStorage, () => setFailed(true));
  }, []);
  if (storage?.needsChoice) return <FirstRun storage={storage} />;
  // 接口出错时不挡住主界面，错误留给各页自己显示
  if (!storage && !failed) {
    return (
      <div className="firstrun">
        <div className="firstrun-loading"><span className="spinner" /> {t("正在连接工作区…", "Connecting to your workspace…")}</div>
      </div>
    );
  }
  return <>{children}</>;
}

// 设置页「数据位置」：当前路径和来源、在 Finder 中显示、更改…
export default function StorageLocationSettings() {
  const [storage, setStorage] = useState<AppStorage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [changing, setChanging] = useState(false);
  useEffect(() => {
    api.appStorage().then(setStorage, (e) => setError(errorText(e)));
  }, []);
  return (
    <section className="card">
      <h2>{t("数据位置", "Data location")}</h2>
      {!storage ? (
        error ? <p className="error">{error}</p> : <p>{t("加载中…", "Loading…")}</p>
      ) : (
        <>
          <p>
            <code>{storage.root}</code>
            <span className="muted">{t(`（${SOURCE[storage.source]}，${storage.projects} 个 Project）`,
              ` (${SOURCE[storage.source]}, ${plural(storage.projects, "Project")})`)}</span>
          </p>
          <div className="row">
            {shell.available() && <button onClick={() => shell.reveal(storage.root)}>{t("在 Finder 中显示", "Show in Finder")}</button>}
            <button onClick={() => setChanging(!changing)}>{changing ? t("取消", "Cancel") : t("更改…", "Change…")}</button>
          </div>
          {changing && <ChooseFolder initial="" />}
          <p className="muted small">{t("换位置不复制、不移动数据：旧文件夹原样保留，要带走数据请自己挪。保存后重启后端生效。",
            "Changing the location doesn't copy or move any data. The old folder stays as is; move your data yourself if you want to keep using it. Takes effect after the backend restarts.")}</p>
        </>
      )}
    </section>
  );
}
