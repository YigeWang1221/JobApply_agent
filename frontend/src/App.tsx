import { useCallback, useEffect, useState, type CSSProperties, type MouseEvent } from "react";
import { api, ApiError, errorText, type ProjectSummary, type SessionSummary, type WorkspaceSummary } from "./api";
import BrowserBanner from "./BrowserBanner";
import { DeleteConfirm, type DeleteTarget } from "./DeleteConfirm";
import { DiscardWorkspace } from "./DiscardWorkspace";
import { Icon } from "./chat/icons";
import { useGlobalChanges } from "./chat/useLiveUpdates";
import Global from "./pages/Global";
import JobPage from "./pages/JobPage";
import SessionPage from "./pages/SessionPage";
import Settings from "./pages/Settings";
import { RenameInput } from "./RenameTitle";
import { DROPPED_OUTCOMES, labelText } from "./status";
import { clampWidth, KEEP_MAIN, ResizeHandle, useStoredWidth, useWindowWidth } from "./ResizeHandle";
import {
  back, go, href, lastDashboardProject, openSettings, pageBehindSettings, pruneStack, setRouteExists, useCanGoBack, useRoute,
  type Route, type SettingsTab,
} from "./route";
import { shell } from "./shell";
import { themeLabel, useTheme, type ThemeMode } from "./theme";
import { toast, Toasts } from "./toast";

// 应用外框（C005-ui.md）：左边 Project / Session 侧栏，右边按选中的内容切换
export default function App() {
  const route = useRoute();
  // 设置是盖在页面上的浮窗（P-004）：路由在设置时，主区和侧栏照常显示打开设置前那一页
  const view = route.kind === "settings" ? pageBehindSettings() : route;
  const settingsTab: SettingsTab | null = route.kind === "settings" ? route.tab : null;
  const [projects, setProjects] = useState<ProjectSummary[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    try {
      setProjects((await api.projects()).projects);
      setError(null);
    } catch (e) {
      setError(errorText(e));
    }
  }, []);

  // 切换页面时读一次；之后跟着全局事件流（/api/events）刷新，不再每 5 秒轮询
  useEffect(() => {
    void refresh();
  }, [refresh, route]);
  useGlobalChanges(refresh);

  // 返回时跳过已删掉的页（C017-fix-back-navigation）：Project / Session 看侧栏已读到的列表；
  // 工作台不在侧栏里时（Session 删了 Job 还在、从 Dashboard 打开的）问一次已有的 GET /api/jobs/{id}，只有 404 算删了
  useEffect(() => {
    if (!projects) {
      return;
    }
    const gone = (r: Route) => listedGone(r, projects) === true;
    pruneStack(gone);
    setRouteExists(async (r) => {
      const listed = listedGone(r, projects);
      if (listed !== null) {
        return !listed;
      }
      try {
        await api.job((r as { id: string }).id);
        return true;
      } catch (e) {
        return !(e instanceof ApiError && e.status === 404);
      }
    });
  }, [projects]);

  // App 里没有浏览器的返回键：⌘[ 回到上一页（C017-fix-back-navigation）；浏览器里交给浏览器自己
  useEffect(() => {
    if (!shell.available()) {
      return;
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.metaKey && !e.shiftKey && !e.altKey && !e.ctrlKey && e.key === "[") {
        e.preventDefault();
        back();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const [collapsed, setCollapsed] = useState(() => readFlag(SIDEBAR_KEY));
  const toggle = () => {
    setCollapsed(!collapsed);
    writeFlag(SIDEBAR_KEY, !collapsed);
  };

  // 侧栏宽度（C023-B）：拖右边缘的手柄调；上限按窗口推，主区至少留 KEEP_MAIN，
  // 对话页 / 工作台在宽屏还要给右栏留最小宽度
  const [storedSide, commitSide] = useStoredWidth(SIDE_WIDTH_KEY, SIDE_DEFAULT);
  const windowWidth = useWindowWidth();
  const chat = view.kind === "session" || view.kind === "job";
  const sideMax = (width: number) => width - KEEP_MAIN - (chat && width > 1100 ? PANEL_MIN_RESERVE : 0);
  const sideWidth = clampWidth(storedSide, SIDE_MIN, sideMax(windowWidth));

  return (
    <div className={`app${collapsed ? " collapsed" : ""}`}
      style={collapsed ? undefined : { "--side-w": `${sideWidth}px` } as CSSProperties}>
      {!collapsed && (
        <ResizeHandle edge="left" className="leftside" label="调整侧栏宽度" value={sideWidth} min={SIDE_MIN} max={() => sideMax(window.innerWidth)}
          initial={SIDE_DEFAULT} target={() => document.querySelector<HTMLElement>(".app")}
          measure={() => document.querySelector<HTMLElement>(".app > .side")} cssVar="--side-w" onCommit={commitSide} />
      )}
      {collapsed
        ? <SidebarRail route={view} settingsTab={settingsTab} projects={projects} onExpand={toggle} onCreated={refresh} />
        : <Sidebar route={view} settingsTab={settingsTab} projects={projects} error={error} onCreated={refresh} onCollapse={toggle} />}
      <Toasts />
      <BrowserBanner />
      <main className={chat ? "main full" : "main"}>
        {view.kind === "global" && <Global projects={projects} selected={view.project} onChanged={refresh} />}
        {view.kind === "session" && <SessionPage key={view.id} id={view.id} onChanged={refresh} />}
        {view.kind === "job" && <JobPage key={view.id} id={view.id} onChanged={refresh} />}
      </main>
      {settingsTab && <Settings tab={settingsTab} />}
    </div>
  );
}

const SIDEBAR_KEY = "jobapply.sidebar.collapsed";
const SIDE_WIDTH_KEY = "jobapply.sidebar.width";
const SIDE_DEFAULT = 248;
const SIDE_MIN = 180;
// 对话页拖宽侧栏时，右栏至少还剩这么宽（和 ResizablePanel 的下限一致）
const PANEL_MIN_RESERVE = 240;

// 侧栏「Dashboard」：回到这次打开窗口里最后选的 Project；没选过就让页面自己选（C006-fix 全局 Dashboard）。
// 点侧栏里的 Project 也是同一页，只是选中那个 Project（C030 IA：Project 主页和 Dashboard 合并）
function openDashboard() {
  go({ kind: "global", project: lastDashboardProject() });
}

// 按侧栏列表判断一页是不是删了：true 删了、false 还在、null 列表里看不出（不在侧栏里的工作台）
function listedGone(route: Route, projects: ProjectSummary[]): boolean | null {
  const sessions = projects.flatMap((p) => p.sessions);
  switch (route.kind) {
    case "global":
      return route.project ? !projects.some((p) => p.id === route.project) : false;
    case "session":
      return !sessions.some((s) => s.id === route.id);
    case "job":
      return sessions.some((s) => s.jobs.includes(route.id) || (s.workspaces ?? []).some((w) => w.id === route.id))
        ? false : null;
    default:
      return false;
  }
}

// 「新对话」建在哪个 Project：当前看的 Project / 当前 Session / 当前工作台所在的 Project，否则第一个
function projectFor(route: Route, projects: ProjectSummary[] | null): string | null {
  if (!projects || projects.length === 0) {
    return null;
  }
  if (route.kind === "global" && route.project && projects.some((p) => p.id === route.project)) {
    return route.project;
  }
  if (route.kind === "session") {
    const owner = projects.find((p) => p.sessions.some((s) => s.id === route.id));
    if (owner) {
      return owner.id;
    }
  }
  if (route.kind === "job") {
    // 工作台属于哪个 Project 由后端已有的数据反查（C021）：岗位被哪个 Session 发现、或挂在哪个已打开的工作台下
    const owner = projects.find((p) => p.sessions.some((s) => s.jobs.includes(route.id)
      || (s.workspaces ?? []).some((w) => w.id === route.id)));
    if (owner) {
      return owner.id;
    }
  }
  return projects[0].id;
}

function NewChat({ route, projects, onCreated, compact }: {
  route: Route;
  projects: ProjectSummary[] | null;
  onCreated: () => Promise<void>;
  compact?: boolean;
}) {
  const [busy, setBusy] = useState(false);
  const project = projectFor(route, projects);
  async function create() {
    if (!project) {
      return;
    }
    setBusy(true);
    try {
      const view = await api.createSession(project);
      await onCreated();
      go({ kind: "session", id: view.session.id });
    } catch (e) {
      toast(`新建对话失败：${errorText(e)}`, "error");
    } finally {
      setBusy(false);
    }
  }
  return (
    <button className={compact ? "iconbtn" : "newchat"} disabled={busy || !project} onClick={() => void create()}
      title={project ? `在 ${project} 里新建对话` : "先新建一个 Project"} aria-label="新对话">
      <Icon name="plus" size={15} />{!compact && " 新对话"}
    </button>
  );
}

// 返回上一页（C017-fix-back-navigation）：只在 macOS App 里显示，浏览器有自己的返回键；没有上一页时置灰
function BackButton() {
  const canGoBack = useCanGoBack();
  if (!shell.available()) {
    return null;
  }
  return (
    <button className="iconbtn" title="返回上一页（⌘[）" aria-label="返回上一页" disabled={!canGoBack} onClick={back}>
      <Icon name="back" />
    </button>
  );
}

// 在 macOS 融合标题栏模式下，点顶部空白区域可拖拽窗口（C031）
function dragOnBlank(e: MouseEvent<HTMLElement>) {
  if (e.button === 0 && shell.available() && e.target === e.currentTarget) {
    shell.startDrag();
  }
}

function themeIcon(mode: ThemeMode) {
  return mode === "light" ? "sun" : mode === "dark" ? "moon" : "monitor";
}

function SidebarRail({ route, settingsTab, projects, onExpand, onCreated }: {
  route: Route;
  settingsTab: SettingsTab | null;
  projects: ProjectSummary[] | null;
  onExpand: () => void;
  onCreated: () => Promise<void>;
}) {
  const { theme, cycleTheme } = useTheme();
  return (
    <aside className="side rail" aria-label="Project 与 Session（已收起）" onMouseDown={dragOnBlank}>
      <button className="iconbtn" title="展开侧栏" aria-label="展开侧栏" onClick={onExpand}><Icon name="side" /></button>
      <BackButton />
      <NewChat route={route} projects={projects} onCreated={onCreated} compact />
      <button className="iconbtn" title="Dashboard" aria-label="Dashboard"
        aria-current={route.kind === "global" && !route.project ? "page" : undefined}
        onClick={openDashboard}><Icon name="home" /></button>
      <div className="bottom">
        <button className="iconbtn" title={`外观：${themeLabel(theme)}（点击切换）`} aria-label={`外观：${themeLabel(theme)}`}
          onClick={cycleTheme}>
          <Icon name={themeIcon(theme)} />
        </button>
        <button className="iconbtn" title="资料与简历" aria-label="资料与简历"
          aria-current={settingsTab === "profile" ? "page" : undefined}
          onClick={() => openSettings("profile")}>
          <Icon name="file" />
        </button>
        <button className="iconbtn" title="模型设置" aria-label="模型设置"
          aria-current={settingsTab !== null && settingsTab !== "profile" ? "page" : undefined}
          onClick={() => openSettings("models")}>
          <Icon name="gear" />
        </button>
      </div>
    </aside>
  );
}

// 工作台状态圆点（C021，C024-fix）：投递段或后续段在跑 / 排队 → running（闪）；等你、出错、中断 → waiting；
// 填好了 → ready；已投递 → applied；正常结束 → closed（灰）；投递失败 / 不投了（Failures）→ dropped（红）
function wsDotClass(w: WorkspaceSummary): string {
  if (w.application === "running" || w.application === "queued" || w.followup === "running") {
    return "running";
  }
  if (w.application === "waiting_user" || w.application === "failed" || w.application === "interrupted"
    || w.followup === "interrupted") {
    return "waiting";
  }
  if (w.application === "ready") {
    return "ready";
  }
  if (w.bucket === "applied") {
    return "applied";
  }
  if (w.label.startsWith("closed:")) {
    return DROPPED_OUTCOMES.has(w.label.slice("closed:".length)) ? "dropped" : "closed";
  }
  return "";
}

// 侧栏悬停：阶段的中文，后续段在跑时带一句
function wsTitle(w: WorkspaceSummary): string {
  const state = [labelText(w.label), w.followup === "running" ? "后续 Agent 正在做" : null].filter(Boolean).join(" · ");
  return `${w.company} · ${w.title}（${state}）`;
}

// Session 按今天 / 昨天 / 更早分组（按创建时间）
function groupByDay(sessions: SessionSummary[]): [string, SessionSummary[]][] {
  const start = new Date();
  start.setHours(0, 0, 0, 0);
  const today = start.getTime();
  const yesterday = today - 24 * 3600 * 1000;
  const groups: Record<string, SessionSummary[]> = { 今天: [], 昨天: [], 更早: [] };
  for (const s of sessions) {
    const at = Date.parse(s.createdAt);
    groups[at >= today ? "今天" : at >= yesterday ? "昨天" : "更早"].push(s);
  }
  return Object.entries(groups).filter(([, list]) => list.length > 0);
}

function Sidebar({ route, settingsTab, projects, error, onCreated, onCollapse }: {
  route: Route;
  settingsTab: SettingsTab | null;
  projects: ProjectSummary[] | null;
  error: string | null;
  onCreated: () => Promise<void>;
  onCollapse: () => void;
}) {
  const current = (r: Route) => href(r) === href(route);
  // 正在改名的那一项（双击进入）：project:<id> 或 session:<id>
  const [renaming, setRenaming] = useState<string | null>(null);
  // 正在确认删除的那一项（C013）
  const [deleting, setDeleting] = useState<DeleteTarget | null>(null);
  // 正在确认关闭/删除工作台的那一项（任务 2）
  const [discardingWorkspace, setDiscardingWorkspace] = useState<WorkspaceSummary | null>(null);
  // 工作台展开状态（任务 1）：默认折叠，持久化到 localStorage
  const [expandedWorkspaces, setExpandedWorkspaces] = useState<Set<string>>(() => readExpandedWorkspaces());

  const toggleWorkspaceExpanded = (sessionId: string, currentlyExpanded: boolean) => {
    setExpandedWorkspaces((prev) => {
      const next = new Set(prev);
      if (currentlyExpanded) {
        next.delete(sessionId);
      } else {
        next.add(sessionId);
      }
      writeExpandedWorkspaces(next);
      return next;
    });
  };

  // 删掉的正是当前看的工作台时回到 Dashboard
  async function afterDiscardWorkspace(w: WorkspaceSummary) {
    if (route.kind === "job" && route.id === w.id) {
      go({ kind: "global" });
    }
    await onCreated();
  }

  // 删掉的正是当前看的（或当前 Session 所在的 Project）时回到 Dashboard
  async function afterDelete(target: DeleteTarget) {
    const gone = target.kind === "session"
      ? route.kind === "session" && route.id === target.session.id
      : (route.kind === "global" && route.project === target.project.id)
        || (route.kind === "session" && target.project.sessions.some((s) => s.id === route.id));
    if (gone) {
      go({ kind: "global" });
    }
    await onCreated();
  }
  const { theme, cycleTheme } = useTheme();
  return (
    <aside className="side" aria-label="Project 与 Session">
      <div className="brand" onMouseDown={(e) => {
        if (e.button === 0 && shell.available() && !(e.target as HTMLElement).closest("button")) {
          shell.startDrag();
        }
      }}>
        <span className="brand-title"><span className="brand-badge" aria-hidden="true">J</span>JobApply</span>
        <span className="brandtools">
          <BackButton />
          <button className="iconbtn" title="收起侧栏" aria-label="收起侧栏" onClick={onCollapse}><Icon name="side" /></button>
        </span>
      </div>
      <NewChat route={route} projects={projects} onCreated={onCreated} />
      <button className="pbtn" aria-current={route.kind === "global" && !route.project} onClick={openDashboard}>
        <span className="pico"><Icon name="home" size={15} />Dashboard</span>
      </button>
      <div>
        <h6 className="sidehead">Projects <SideHelp /></h6>
        {projects === null && !error && <p className="muted small">读取中…</p>}
        {error && <p className="error small">{error}</p>}
        {projects?.map((p) => (
          <div key={p.id}>
            {renaming === `project:${p.id}`
              ? <RenameInput className="side-rename" value={p.title} onDone={() => setRenaming(null)}
                  onSave={async (title) => { await api.renameProject(p.id, title); await onCreated(); }} />
              : (
                <div className="siderow">
                  <button className="pbtn" aria-current={current({ kind: "global", project: p.id })} title={`${p.title}（${p.id}，双击改名）`}
                    onClick={() => go({ kind: "global", project: p.id })} onDoubleClick={() => setRenaming(`project:${p.id}`)}>
                    <span>{p.title}</span>
                    {(p.counts.dueChecks ?? 0) > 0 && (
                      <span className="duebadge" title={`${p.counts.dueChecks} 个申请该查看了`}>{p.counts.dueChecks}</span>
                    )}
                  </button>
                  <button className="iconbtn renamebtn" title="改名" aria-label={`给 ${p.title} 改名`}
                    onClick={() => setRenaming(`project:${p.id}`)}><Icon name="pencil" size={13} /></button>
                  <button className="iconbtn renamebtn delbtn" title="删除 Project" aria-label={`删除 ${p.title}`}
                    onClick={() => setDeleting({ kind: "project", project: p })}><Icon name="trash" size={13} /></button>
                </div>
              )}
            {groupByDay(p.sessions).map(([day, list]) => (
              <div key={day} className="sessgroup">
                <span className="sessday">{day}</span>
                <ul className="sess">
                  {list.map((s) => {
                    const wsList = s.workspaces ?? [];
                    const hasWorkspaces = wsList.length > 0;
                    const containsCurrent = route.kind === "job" && wsList.some((w) => w.id === route.id);
                    const isExpanded = expandedWorkspaces.has(s.id) || containsCurrent;
                    return (
                      <li key={s.id}>
                        {renaming === `session:${s.id}` ? (
                          <RenameInput className="side-rename" value={s.title} onDone={() => setRenaming(null)}
                            onSave={async (title) => { await api.renameSession(s.id, title); await onCreated(); }} />
                        ) : (
                          <div className="siderow">
                            {hasWorkspaces && (
                              <button
                                type="button"
                                className="iconbtn side-ws-toggle"
                                title={isExpanded ? "收起工作台" : "展开工作台"}
                                aria-label={isExpanded ? `收起工作台（${wsList.length}）` : `展开工作台（${wsList.length}）`}
                                onClick={(e) => {
                                  e.stopPropagation();
                                  toggleWorkspaceExpanded(s.id, isExpanded);
                                }}
                              >
                                <span className={`chev${isExpanded ? " open" : ""}`}><Icon name="chevron" size={12} /></span>
                                {!isExpanded && <span className="side-ws-count">{wsList.length}</span>}
                              </button>
                            )}
                            <button className="sessbtn" title={`${s.title}（双击改名）`} aria-current={current({ kind: "session", id: s.id })}
                              onClick={() => go({ kind: "session", id: s.id })} onDoubleClick={() => setRenaming(`session:${s.id}`)}>
                              <span className="sesst">{s.title}</span>
                              {s.status === "running" && <span className="rundot" title="运行中" aria-label="运行中" />}
                              {s.status === "interrupted" && <span className="rundot bad" title="中断了" aria-label="中断了" />}
                            </button>
                            <button className="iconbtn renamebtn" title="改名" aria-label={`给 ${s.title} 改名`}
                              onClick={() => setRenaming(`session:${s.id}`)}><Icon name="pencil" size={12} /></button>
                            <button className="iconbtn renamebtn delbtn" title="删除对话" aria-label={`删除 ${s.title}`}
                              onClick={() => setDeleting({ kind: "session", session: s })}><Icon name="trash" size={12} /></button>
                          </div>
                        )}
                        {/* 第三级（C021）：这个 Session 下已经打开的工作台，点一下直接切过去 */}
                        {isExpanded && hasWorkspaces && (
                          <ul className="side-workspaces">
                            {wsList.map((w) => (
                              <li key={w.id}>
                                <button
                                  className={"side-workspace" + (route.kind === "job" && route.id === w.id ? " active" : "")}
                                  onClick={() => go({ kind: "job", id: w.id })}
                                  title={wsTitle(w)}>
                                  <span className={"side-ws-dot " + wsDotClass(w)} aria-hidden="true" />
                                  <span className="side-ws-text">{w.company} · {w.title}</span>
                                </button>
                                <button
                                  type="button"
                                  className="iconbtn side-ws-del"
                                  title={`关闭工作台 ${w.company} · ${w.title}`}
                                  aria-label={`关闭工作台 ${w.company} · ${w.title}`}
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    setDiscardingWorkspace(w);
                                  }}>
                                  <Icon name="trash" size={12} />
                                </button>
                              </li>
                            ))}
                          </ul>
                        )}
                      </li>
                    );
                  })}
                </ul>
              </div>
            ))}
          </div>
        ))}
        <NewProject onCreated={onCreated} />
      </div>
      {deleting && (
        <DeleteConfirm target={deleting} onClose={() => setDeleting(null)} onDeleted={() => afterDelete(deleting)} />
      )}
      {discardingWorkspace && (
        <DiscardWorkspace
          workspace={discardingWorkspace}
          onClose={() => setDiscardingWorkspace(null)}
          onDiscarded={() => afterDiscardWorkspace(discardingWorkspace)}
        />
      )}
      <div className="bottom">
        <button className="pbtn" aria-current={settingsTab === "profile"}
          title="简历等原件、来源、事实与画像" onClick={() => openSettings("profile")}>
          <span className="pico"><Icon name="file" size={15} />资料与简历</span>
        </button>
        <button className="pbtn" aria-current={settingsTab !== null && settingsTab !== "profile"}
          onClick={() => openSettings("models")}>
          <span className="pico"><Icon name="gear" size={15} />模型设置</span>
        </button>
        <button className="pbtn" title="切换浅色 / 深色 / 跟随系统" onClick={cycleTheme}>
          <span className="pico"><Icon name={themeIcon(theme)} size={15} />外观 · {themeLabel(theme)}</span>
        </button>
      </div>
    </aside>
  );
}

// 侧栏「Projects」旁边的「?」（C023-A）：原来常驻在底部的说明，悬停 / 聚焦 / 点击时才显示
function SideHelp() {
  const [open, setOpen] = useState(false);
  return (
    <span className={`sidehelp${open ? " open" : ""}`}>
      <button type="button" className="iconbtn" aria-label="Project 和 Session 是什么" aria-expanded={open}
        onClick={() => setOpen(!open)} onBlur={() => setOpen(false)}>
        <Icon name="help" size={13} />
      </button>
      <span className="helppop" role="tooltip">
        Project = 一份资料版本 + 偏好，不代表岗位类别。Session 是一次对话，可以只调研、调研加投递，或者回来更新面试情况；岗位（Job）跨多个 Session。
      </span>
    </span>
  );
}

function NewProject({ onCreated }: { onCreated: () => Promise<void> }) {
  const [open, setOpen] = useState(false);
  const [id, setId] = useState("");
  const [title, setTitle] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  if (!open) {
    return <button className="linkbtn" onClick={() => setOpen(true)}>＋ 新建 Project</button>;
  }

  async function create() {
    setBusy(true);
    setError(null);
    try {
      const project = await api.createProject(id.trim(), title.trim());
      await onCreated();
      setOpen(false);
      setId("");
      setTitle("");
      go({ kind: "global", project: project.id });
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="newproject">
      <input value={id} placeholder="id，例如 autumn-2026" onChange={(e) => setId(e.target.value)} />
      <input value={title} placeholder="名字，例如 2026 秋招" onChange={(e) => setTitle(e.target.value)} />
      <div className="row">
        <button className="primary" disabled={busy || !id.trim() || !title.trim()} onClick={() => void create()}>
          新建
        </button>
        <button onClick={() => setOpen(false)}>取消</button>
      </div>
      <span className="muted small">id 只能用小写字母、数字和连字符。资料继承 base。</span>
      {error && <p className="error small">{error}</p>}
    </div>
  );
}

function readFlag(key: string): boolean {
  try {
    return window.localStorage.getItem(key) === "1";
  } catch {
    return false;
  }
}

function writeFlag(key: string, value: boolean) {
  try {
    window.localStorage.setItem(key, value ? "1" : "0");
  } catch {
    // 本地存储不可用：只在这次打开里有效
  }
}

const EXPANDED_WORKSPACES_KEY = "jobapply.sidebar.expandedWorkspaces";

function readExpandedWorkspaces(): Set<string> {
  try {
    const raw = window.localStorage.getItem(EXPANDED_WORKSPACES_KEY);
    if (!raw) {
      return new Set();
    }
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed)) {
      return new Set(parsed.filter((x): x is string => typeof x === "string"));
    }
  } catch {
    // 本地存储不可用：静默降级
  }
  return new Set();
}

function writeExpandedWorkspaces(set: Set<string>) {
  try {
    window.localStorage.setItem(EXPANDED_WORKSPACES_KEY, JSON.stringify([...set]));
  } catch {
    // 本地存储不可用：静默降级
  }
}

