import { useCallback, useEffect, useRef, useState, type ReactElement } from "react";
import { api, errorText, type Asset, type AssetCategory, type ProjectSummary } from "../api";
import { t, type Text } from "../i18n";
import { lastDashboardProject, rememberDashboardProject } from "../route";
import ImportReview from "./ImportReview";
import Profile from "./Profile";
import Sources from "./Sources";

interface Notice {
  kind: "ok" | "warn" | "error";
  text: string;
}

type Tab = "originals" | "sources" | "review" | "profile";

const TABS: [Tab, Text][] = [
  ["originals", { zh: "简历与原件", en: "Resumes & files" }],
  ["sources", { zh: "来源", en: "Sources" }],
  ["review", { zh: "整理与确认", en: "Extract & confirm" }],
  ["profile", { zh: "事实与画像", en: "Facts & summary" }],
];

// 「资料」页的页签：原件（C004-A）、来源（C004-A-1）、整理与确认和事实与画像（C004-A-2）
export default function Assets() {
  const [tab, setTab] = useState<Tab>("originals");
  const [run, setRun] = useState<string | null>(null);
  return (
    <>
      <nav className="subtabs" role="tablist">
        {TABS.map(([id, label]) => (
          <button key={id} role="tab" aria-selected={tab === id} className={tab === id ? "active" : ""}
            onClick={() => setTab(id)}>
            {t(label)}
          </button>
        ))}
      </nav>
      {tab === "originals" && <Originals />}
      {tab === "sources" && <Sources onReview={(id) => { setRun(id); setTab("review"); }} />}
      {tab === "review" && <ImportReview initialRun={run} />}
      {tab === "profile" && <Profile />}
    </>
  );
}

// 「简历与原件」（C004-A-fix）：顶部选 Project（和 Dashboard 共用这次窗口里的选择）。简历归属一个 Project，
// 通用资料（成绩单、证书等）所有 Project 共用；每行可以改分类、归属，删除挪进 storage/.trash/
function Originals() {
  const [assets, setAssets] = useState<Asset[]>([]);
  const [projects, setProjects] = useState<ProjectSummary[]>([]);
  const [project, setProject] = useState<string>(lastDashboardProject() ?? "");
  const [category, setCategory] = useState<AssetCategory | "">("");
  const [notices, setNotices] = useState<Notice[]>([]);
  const [dragging, setDragging] = useState(false);
  const [uploading, setUploading] = useState(false);
  const input = useRef<HTMLInputElement>(null);

  const reload = useCallback(async () => {
    try {
      const [list, projectList] = await Promise.all([api.assets(), api.projects()]);
      setAssets(list.assets);
      setProjects(projectList.projects);
    } catch (e) {
      setNotices([{ kind: "error", text: errorText(e) }]);
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  // 记住的 Project 不在了（或还没选过）就用第一个
  const chosen = projects.some((p) => p.id === project) ? project : projects[0]?.id ?? "";

  function choose(id: string) {
    setProject(id);
    rememberDashboardProject(id);
  }

  async function upload(files: FileList | File[]) {
    setUploading(true);
    const next: Notice[] = [];
    for (const file of Array.from(files)) {
      try {
        const result = await api.upload(file, category, chosen);
        const where = result.asset.category === "简历" ? t(`${projectTitle(projects, result.asset.project)}的简历`, `${projectTitle(projects, result.asset.project)} resumes`)
          : t("通用资料", "general files");
        if (result.duplicate) {
          next.push({ kind: "warn", text: t(`${file.name}：已在${where}里（${result.asset.fileName}）`, `${file.name}: already in ${where} (${result.asset.fileName})`) });
        } else {
          next.push({
            kind: "ok",
            text: t(`${file.name}：登记为${where}`, `${file.name}: added to ${where}`)
              + (result.analysisNote ? t("；", "; ") + result.analysisNote : ""),
          });
        }
      } catch (e) {
        next.push({ kind: "error", text: t(`${file.name}：${errorText(e)}`, `${file.name}: ${errorText(e)}`) });
      }
    }
    setNotices(next);
    setUploading(false);
    await reload();
  }

  const mine = assets.filter((a) => a.category === "简历" && a.project === chosen);
  const unassigned = assets.filter((a) => a.category === "简历" && !projects.some((p) => p.id === a.project));
  const general = assets.filter((a) => a.category !== "简历");
  const rows = (list: Asset[]) => list.map((asset) =>
    <AssetRow key={asset.key} asset={asset} projects={projects} onSaved={reload} />);

  return (
    <>
      <section className="card">
        <div className="row spread">
          <h2>{t("资料原件", "Original files")}</h2>
          {projects.length > 0 && (
            <select aria-label={t("选择 Project", "Select Project")} value={chosen} onChange={(e) => choose(e.target.value)}>
              {projects.map((p) => <option key={p.id} value={p.id}>{p.title}</option>)}
            </select>
          )}
        </div>
        <div
          className={`dropzone${dragging ? " dragging" : ""}`}
          onDragOver={(e) => { e.preventDefault(); setDragging(true); }}
          onDragLeave={() => setDragging(false)}
          onDrop={(e) => { e.preventDefault(); setDragging(false); void upload(e.dataTransfer.files); }}
        >
          <p>{t("把简历、成绩单、证书等文件拖到这里（每个不超过 20MB）", "Drop resumes, transcripts, certificates and other files here (up to 20 MB each)")}</p>
          <div className="row">
            <select aria-label={t("上传为", "Upload as")} value={category}
              onChange={(e) => setCategory(e.target.value as AssetCategory | "")}>
              <option value="">{t("按文件名自动分类", "Sort by file name automatically")}</option>
              <option value="简历">{t(`简历（归属 ${projectTitle(projects, chosen)}）`, `Resume (for ${projectTitle(projects, chosen)})`)}</option>
              <option value="通用资料">{t("通用资料（所有 Project 共用）", "General (shared by all Projects)")}</option>
            </select>
            <button disabled={uploading} onClick={() => input.current?.click()}>
              {uploading ? t("上传中…", "Uploading…") : t("选择文件", "Choose files")}
            </button>
          </div>
          <input ref={input} type="file" multiple hidden
            onChange={(e) => { if (e.target.files) { void upload(e.target.files); } e.target.value = ""; }} />
        </div>
        <p className="muted">
          {t("原件保存在 storage/base/originals/，登记在 storage/base/assets.md。简历只给它归属的 Project 用（Agent 看不到未归属的简历）， "
            + "同一份要给别的 Project 用就在那里再传一次；通用资料所有 Project 都能用。对话里发来的文件只用于那次申请，不进这里。 "
            + "删除时挪进 storage/.trash/。分析时，文件开头的文字会发给辅助模型。",
            "Files are stored in storage/base/originals/ and listed in storage/base/assets.md. A resume is used only by its own Project (the Agent can't see unassigned resumes); "
            + "to use it in another Project, upload it there too. General files are available to every Project. Files sent in a chat are used only for that application and don't appear here. "
            + "Deleted files move to storage/.trash/. During analysis, the beginning of each file is sent to the auxiliary model.")}
        </p>
        {notices.map((notice, i) => (
          <p key={i} className={notice.kind}>{notice.text}</p>
        ))}
      </section>
      <AssetTable title={t(`${projectTitle(projects, chosen)}的简历`, `${projectTitle(projects, chosen)} resumes`)}
        empty={t("这个 Project 还没有简历。", "No resumes in this Project yet.")} rows={rows(mine)} />
      {unassigned.length > 0 && (
        <AssetTable title={t(`未归属的简历（${unassigned.length}）`, `Unassigned resumes (${unassigned.length})`)} rows={rows(unassigned)}
          note={t("Agent 看不到这些简历：在「Project」一栏选它属于哪个 Project，不要了就删除。",
            "The Agent can't see these resumes. Pick a Project for each in the “Project” column, or delete the ones you don't need.")} />
      )}
      <AssetTable title={t("通用资料", "General files")} empty={t("还没有通用资料。", "No general files yet.")} rows={rows(general)} />
    </>
  );
}

function projectTitle(projects: ProjectSummary[], id: string): string {
  return projects.find((p) => p.id === id)?.title ?? (id || t("未归属", "Unassigned"));
}

function AssetTable({ title, rows, empty, note }: {
  title: string;
  rows: ReactElement[];
  empty?: string;
  note?: string;
}) {
  return (
    <section className="card">
      <h2>{title}</h2>
      {note && <p className="muted">{note}</p>}
      {rows.length === 0 ? (
        <p className="muted">{empty}</p>
      ) : (
        <table className="assets">
          <thead>
            <tr><th>{t("文件名", "File name")}</th><th>{t("分类", "Category")}</th><th>Project</th><th>{t("说明", "Description")}</th><th></th></tr>
          </thead>
          <tbody>{rows}</tbody>
        </table>
      )}
    </section>
  );
}

function AssetRow({ asset, projects, onSaved }: { asset: Asset; projects: ProjectSummary[]; onSaved: () => void }) {
  const [description, setDescription] = useState(asset.description);
  const [error, setError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => setDescription(asset.description), [asset.description]);

  async function change(update: { description?: string; category?: AssetCategory; project?: string }) {
    setBusy(true);
    try {
      await api.updateAsset(asset.key, update);
      setError(null);
      onSaved();
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    setBusy(true);
    try {
      await api.deleteAsset(asset.key);
      setError(null);
      onSaved();
    } catch (e) {
      setError(errorText(e));
      setBusy(false);
    }
  }

  const resume = asset.category === "简历";
  return (
    <tr>
      <td>{asset.fileName}<div className="muted small">{asset.size} · {asset.type}</div></td>
      <td>
        <select aria-label={t("分类", "Category")} value={asset.category || "通用资料"} disabled={busy}
          onChange={(e) => void change({ category: e.target.value as AssetCategory })}>
          <option value="简历">{t("简历", "Resume")}</option>
          <option value="通用资料">{t("通用资料", "General")}</option>
        </select>
      </td>
      <td>
        {resume ? (
          <select aria-label="Project" value={asset.project} disabled={busy}
            onChange={(e) => void change({ project: e.target.value })}>
            <option value="">{t("未归属", "Unassigned")}</option>
            {projects.map((p) => <option key={p.id} value={p.id}>{p.title}</option>)}
            {asset.project && !projects.some((p) => p.id === asset.project) && (
              <option value={asset.project}>{t(`${asset.project}（已删除）`, `${asset.project} (deleted)`)}</option>
            )}
          </select>
        ) : <span className="muted small">{t("所有 Project", "All Projects")}</span>}
      </td>
      <td>
        <div className="row">
          <input value={description} maxLength={200} placeholder={t("手填一句说明", "Add a short description")}
            onChange={(e) => setDescription(e.target.value)} />
          {description !== asset.description && <button onClick={() => void change({ description })}>{t("保存", "Save")}</button>}
        </div>
        {error && <p className="error">{error}</p>}
      </td>
      <td>
        {confirming ? (
          <div className="row">
            <button className="danger" disabled={busy} onClick={() => void remove()}>
              {busy ? t("删除中…", "Deleting…") : t("确认删除", "Confirm delete")}
            </button>
            <button disabled={busy} onClick={() => setConfirming(false)}>{t("取消", "Cancel")}</button>
          </div>
        ) : (
          <button title={t("挪进 storage/.trash/，用过它的岗位仍显示文件名", "Moves to storage/.trash/. Jobs that used it still show the file name.")} onClick={() => setConfirming(true)}>{t("删除", "Delete")}</button>
        )}
      </td>
    </tr>
  );
}
