import { useCallback, useEffect, useRef, useState } from "react";
import { api, errorText, type SkillListing } from "../api";
import { t } from "../i18n";
import { toast } from "../toast";

// 设置页「Skill」卡片（P-002）：导入外部标准 skill（本机目录或 .zip）、启用 / 停用、删除（挪进 storage/.trash/）。
// 改动从下一次运行开始生效：Agent 每次运行开始时重新扫描 skill 目录
export default function SkillSettings() {
  const [listing, setListing] = useState<SkillListing | null>(null);
  const [path, setPath] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);

  const reload = useCallback(async () => {
    try {
      setListing(await api.skills());
      setError(null);
    } catch (e) {
      setError(errorText(e));
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  async function act(work: () => Promise<string>) {
    setBusy(true);
    try {
      toast(await work());
      await reload();
    } catch (e) {
      setError(errorText(e));
      toast(errorText(e), "error");
    } finally {
      setBusy(false);
    }
  }

  function importDir() {
    void act(async () => {
      const entry = await api.importSkillDir(path.trim());
      setPath("");
      return t(`已导入 ${entry.name}`, `Imported ${entry.name}`);
    });
  }

  function importZip(file: File | undefined) {
    if (!file) return;
    void act(async () => {
      const { name } = await api.importSkillZip(file);
      return t(`已导入 ${name}`, `Imported ${name}`);
    });
    if (fileInput.current) fileInput.current.value = "";
  }

  function remove(name: string, bundled: boolean) {
    const note = bundled
      ? t("这是预置 skill，下次启动会自动补回。", "This is a built-in skill and will be added back at the next launch.")
      : t("可以从 storage/.trash/ 挪回来恢复。", "To restore it, move it back from storage/.trash/.");
    if (!window.confirm(t(`删除 skill ${name}？整个目录挪进回收站，${note}`,
      `Delete skill ${name}? Its whole folder moves to the trash. ${note}`))) return;
    void act(async () => {
      await api.deleteSkill(name);
      return t(`已删除 ${name}`, `Deleted ${name}`);
    });
  }

  return (
    <section className="card">
      <h2>Skill</h2>
      <p className="muted small">
        {t("导入标准 skill（含 SKILL.md，可带 references/、scripts/）：写目录的绝对路径，或者选一个 .zip。 停用的 skill 不进 Agent 的目录、读不到也不能运行脚本。改动从下一次运行开始生效。 scripts/ 里的脚本由 Agent 用 run_skill_script 在本机执行（不带任何密钥环境变量，有超时），只导入你信任的 skill。",
          "Import a standard skill (with SKILL.md, optionally references/ and scripts/): enter the folder's absolute path or choose a .zip. Disabled skills are not listed for the Agent, which cannot read them or run their scripts. Changes apply from the next run. The Agent runs files in scripts/ on this computer with run_skill_script (no secret environment variables, with a timeout), so only import skills you trust.")}
      </p>
      <div className="row">
        <input value={path} onChange={(e) => setPath(e.target.value)} placeholder={t("skill 目录的绝对路径，例如 /Users/你/skills/pdf", "Absolute path to the skill folder, e.g. /Users/you/skills/pdf")} />
        <button disabled={busy || !path.trim()} onClick={importDir}>{t("从目录导入", "Import folder")}</button>
        <button disabled={busy} onClick={() => fileInput.current?.click()}>{t("导入 .zip…", "Import .zip…")}</button>
        <input ref={fileInput} type="file" accept=".zip,application/zip" hidden
          onChange={(e) => importZip(e.target.files?.[0])} />
      </div>
      {error && <p className="error">{error}</p>}
      {!listing ? (
        !error && <p>{t("加载中…", "Loading…")}</p>
      ) : listing.skills.length === 0 ? (
        <p className="muted">{t("还没有 skill。", "No skills yet.")}</p>
      ) : (
        <table className="assets">
          <thead>
            <tr><th>{t("启用", "Enabled")}</th><th>{t("名字", "Name")}</th><th>{t("说明", "Description")}</th><th></th></tr>
          </thead>
          <tbody>
            {listing.skills.map((skill) => (
              <tr key={skill.path}>
                <td>
                  <input type="checkbox" checked={skill.enabled} disabled={busy} aria-label={t(`启用 ${skill.name}`, `Enable ${skill.name}`)}
                    onChange={(e) => void act(async () => {
                      await api.setSkillEnabled(skill.name, e.target.checked);
                      return `${e.target.checked ? t("已启用", "Enabled") : t("已停用", "Disabled")} ${skill.name}`;
                    })} />
                </td>
                <td className="mono">{skill.name}
                  <div className="muted small">
                    {skill.bundled ? t("预置", "Built-in") : t("导入", "Imported")}{skill.hasScripts ? t(" · 带脚本", " · has scripts") : ""}
                  </div>
                </td>
                <td className="small">{skill.description}</td>
                <td><button className="danger btn-xs" disabled={busy} onClick={() => remove(skill.name, skill.bundled)}>{t("删除", "Delete")}</button></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {listing && listing.unavailable.length > 0 && (
        <>
          <p className="muted small">{t("读不出来的 skill 文件（不会给 Agent 用）：", "Unreadable skill files (not available to the Agent):")}</p>
          <ul>
            {listing.unavailable.map((item) => (
              <li key={item.path} className="small"><span className="mono">{item.path}</span>{t("：", ": ")}{item.reason}</li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}
