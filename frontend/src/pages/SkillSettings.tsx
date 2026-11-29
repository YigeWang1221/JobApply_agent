import { useCallback, useEffect, useRef, useState } from "react";
import { api, errorText, type SkillListing } from "../api";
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
      return `已导入 ${entry.name}`;
    });
  }

  function importZip(file: File | undefined) {
    if (!file) return;
    void act(async () => `已导入 ${(await api.importSkillZip(file)).name}`);
    if (fileInput.current) fileInput.current.value = "";
  }

  function remove(name: string, bundled: boolean) {
    const note = bundled ? "这是预置 skill，下次启动会自动补回。" : "可以从 storage/.trash/ 挪回来恢复。";
    if (!window.confirm(`删除 skill ${name}？整个目录挪进回收站，${note}`)) return;
    void act(async () => {
      await api.deleteSkill(name);
      return `已删除 ${name}`;
    });
  }

  return (
    <section className="card">
      <h2>Skill</h2>
      <p className="muted small">
        导入标准 skill（含 SKILL.md，可带 references/、scripts/）：写目录的绝对路径，或者选一个 .zip。
        停用的 skill 不进 Agent 的目录、读不到也不能运行脚本。改动从下一次运行开始生效。
        scripts/ 里的脚本由 Agent 用 run_skill_script 在本机执行（不带任何密钥环境变量，有超时），只导入你信任的 skill。
      </p>
      <div className="row">
        <input value={path} onChange={(e) => setPath(e.target.value)} placeholder="skill 目录的绝对路径，例如 /Users/你/skills/pdf" />
        <button disabled={busy || !path.trim()} onClick={importDir}>从目录导入</button>
        <button disabled={busy} onClick={() => fileInput.current?.click()}>导入 .zip…</button>
        <input ref={fileInput} type="file" accept=".zip,application/zip" hidden
          onChange={(e) => importZip(e.target.files?.[0])} />
      </div>
      {error && <p className="error">{error}</p>}
      {!listing ? (
        !error && <p>加载中…</p>
      ) : listing.skills.length === 0 ? (
        <p className="muted">还没有 skill。</p>
      ) : (
        <table className="assets">
          <thead>
            <tr><th>启用</th><th>名字</th><th>说明</th><th></th></tr>
          </thead>
          <tbody>
            {listing.skills.map((skill) => (
              <tr key={skill.path}>
                <td>
                  <input type="checkbox" checked={skill.enabled} disabled={busy} aria-label={`启用 ${skill.name}`}
                    onChange={(e) => void act(async () => {
                      await api.setSkillEnabled(skill.name, e.target.checked);
                      return `${e.target.checked ? "已启用" : "已停用"} ${skill.name}`;
                    })} />
                </td>
                <td className="mono">{skill.name}
                  <div className="muted small">
                    {skill.bundled ? "预置" : "导入"}{skill.hasScripts ? " · 带脚本" : ""}
                  </div>
                </td>
                <td className="small">{skill.description}</td>
                <td><button className="danger btn-xs" disabled={busy} onClick={() => remove(skill.name, skill.bundled)}>删除</button></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {listing && listing.unavailable.length > 0 && (
        <>
          <p className="muted small">读不出来的 skill 文件（不会给 Agent 用）：</p>
          <ul>
            {listing.unavailable.map((item) => (
              <li key={item.path} className="small"><span className="mono">{item.path}</span>：{item.reason}</li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}
