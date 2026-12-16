import { useEffect, useLayoutEffect, useRef, useState, type ReactNode, type RefObject } from "react";
import { createPortal } from "react-dom";
import { api, errorText, type ContextPart, type ContextUse } from "../api";
import { toast } from "../toast";

// 上下文占用（P-004）：最近一次模型调用的输入 token / 模型上下文窗口，口径与后端 CompactionPlugin 一致。
// 自动压缩阈值默认 80%，T04 起是全局设置（GET/PUT /api/settings/compaction），在上下文面板里改
export const COMPACT_AT = 0.8;
// 面板里可选的阈值
const THRESHOLDS = [0.5, 0.65, 0.8, 0.9];
// 比阈值低这么多时开始变橙
const NEAR_GAP = 0.15;

// ---- 阈值：整个页面共用一份，第一次用到时向后端读 ----
let threshold = COMPACT_AT;
let loaded = false;
const listeners = new Set<(value: number) => void>();

function setThreshold(value: number) {
  threshold = value;
  listeners.forEach((listener) => listener(value));
}

export function useCompactThreshold(): number {
  const [value, setValue] = useState(threshold);
  useEffect(() => {
    listeners.add(setValue);
    setValue(threshold);
    if (!loaded) {
      loaded = true;
      api.compactionSettings().then((r) => setThreshold(r.threshold)).catch(() => {
        loaded = false;
      });
    }
    return () => {
      listeners.delete(setValue);
    };
  }, []);
  return value;
}

async function saveThreshold(value: number) {
  try {
    setThreshold((await api.saveCompactionSettings(value)).threshold);
  } catch (e) {
    toast(`自动压缩阈值没有保存：${errorText(e)}`, "error");
  }
}

// 没有数据（还没调过模型）时为 null：界面上不显示，不显示 0%
export function contextOf(tokens?: number | null, window?: number | null, parts?: ContextPart[] | null): ContextUse | null {
  return tokens && window && tokens > 0 && window > 0 ? { tokens, window, parts: parts ?? null } : null;
}

export function ratioOf(use: ContextUse): number {
  return Math.min(1, use.tokens / use.window);
}

export function percentText(use: ContextUse): string {
  return pct(use.tokens / use.window);
}

function pct(ratio: number): string {
  const p = ratio * 100;
  return `${p > 0 && p < 1 ? "<1" : p < 10 && p % 1 !== 0 ? p.toFixed(1) : Math.round(p)}%`;
}

// 45.2k / 128k 这种短写
export function shortTokens(n: number): string {
  if (n >= 1_000_000) {
    return `${trim(n / 1_000_000)}M`;
  }
  if (n >= 1000) {
    return `${trim(n / 1000)}k`;
  }
  return String(n);
}

function trim(v: number): string {
  return v >= 100 ? String(Math.round(v)) : v.toFixed(1).replace(/\.0$/, "");
}

// ok / near（接近压缩线）/ over（到了压缩线，下一次调模型前会压缩）
export function levelOf(use: ContextUse, at: number = threshold): "ok" | "near" | "over" {
  const r = use.tokens / use.window;
  return r >= at ? "over" : r >= at - NEAR_GAP ? "near" : "ok";
}

export function contextTitle(use: ContextUse, at: number = threshold): string {
  return `当前上下文 ${use.tokens.toLocaleString()} / ${use.window.toLocaleString()} token（${percentText(use)}）\n`
    + `到 ${Math.round(at * 100)}% 时自动压缩早期对话；点开看明细`;
}

export function levelNote(use: ContextUse, at: number): string {
  const line = `${Math.round(at * 100)}%`;
  const level = levelOf(use, at);
  return level === "ok" ? `到 ${line} 时自动压缩早期对话` : level === "near" ? `接近 ${line} 压缩线` : `已到 ${line}，下一次调模型前自动压缩`;
}

// 细进度条，标出压缩线
export function ContextBar({ use }: { use: ContextUse }) {
  const at = useCompactThreshold();
  return (
    <div className={`ctxbar ${levelOf(use, at)}`} role="progressbar" aria-valuemin={0} aria-valuemax={100}
      aria-valuenow={Math.round(ratioOf(use) * 100)} aria-label="上下文占用">
      <span className="ctxbar-fill" style={{ width: `${ratioOf(use) * 100}%` }} />
      <span className="ctxbar-mark" style={{ left: `${at * 100}%` }} />
    </div>
  );
}

// 点开上下文面板：返回挂在触发元素上的 ref、开关和要渲染的面板
export function useContextPanel(use: ContextUse | null) {
  const [open, setOpen] = useState(false);
  const anchor = useRef<HTMLButtonElement>(null);
  const panel = open && use
    ? <ContextPanel use={use} anchor={anchor} onClose={() => setOpen(false)} />
    : null;
  return { anchor, open, toggle: () => setOpen((o) => !o), panel };
}

// 输入框旁的小指示：小圆环 + 百分比；悬浮看具体数，点开看明细面板
export function ContextMeter({ use }: { use: ContextUse }) {
  const at = useCompactThreshold();
  const { anchor, open, toggle, panel } = useContextPanel(use);
  const r = 6;
  const c = 2 * Math.PI * r;
  return (
    <>
      <button ref={anchor} type="button" className={`ctxmeter ${levelOf(use, at)}${open ? " open" : ""}`}
        title={open ? undefined : contextTitle(use, at)} aria-label={`上下文占用 ${percentText(use)}，点开看明细`}
        aria-expanded={open} onClick={toggle}>
        <svg width={16} height={16} viewBox="0 0 16 16" aria-hidden="true">
          <circle cx={8} cy={8} r={r} className="ctxmeter-track" />
          <circle cx={8} cy={8} r={r} className="ctxmeter-fill" strokeDasharray={`${ratioOf(use) * c} ${c}`}
            transform="rotate(-90 8 8)" />
        </svg>
        {percentText(use)}
      </button>
      {panel}
    </>
  );
}

// ---- 上下文面板（T04，仿 Claude Code 的 Context 面板） ----

// 类别：名称与颜色（顺序即列表与进度条的顺序）
const PARTS: { key: string; label: string; color: string }[] = [
  { key: "system", label: "系统提示词", color: "#8b7cf6" },
  { key: "tools", label: "工具定义", color: "#5b9cf0" },
  { key: "skills", label: "Skill 目录", color: "#2bb3a3" },
  { key: "memory", label: "资料与记忆", color: "#e0a43a" },
  { key: "state", label: "申请状态", color: "#d9725b" },
  { key: "page", label: "页面快照", color: "#c46fc8" },
  { key: "summary", label: "压缩摘要", color: "#9aa65a" },
  { key: "messages", label: "消息", color: "#4caf6e" },
];
const OTHER = { label: "其他", color: "#7d8590" };

type Row = { key: string; label: string; color: string; tokens: number };

function rowsOf(use: ContextUse): Row[] {
  const parts = use.parts ?? [];
  if (parts.length === 0) {
    return [{ key: "used", label: "已用（暂无明细，下一次调模型后显示）", color: "var(--accent)", tokens: use.tokens }];
  }
  const rows: Row[] = [];
  for (const def of PARTS) {
    const tokens = parts.filter((p) => p.key === def.key).reduce((sum, p) => sum + p.tokens, 0);
    if (tokens > 0) {
      rows.push({ ...def, tokens });
    }
  }
  const known = new Set(PARTS.map((p) => p.key));
  const other = parts.filter((p) => !known.has(p.key)).reduce((sum, p) => sum + p.tokens, 0);
  if (other > 0) {
    rows.push({ key: "other", ...OTHER, tokens: other });
  }
  return rows;
}

const MARGIN = 8;
const GAP = 6;

function ContextPanel({ use, anchor, onClose }: {
  use: ContextUse;
  anchor: RefObject<HTMLButtonElement | null>;
  onClose: () => void;
}) {
  const at = useCompactThreshold();
  const box = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null);
  const close = useRef(onClose);
  close.current = onClose;

  // 贴着触发元素：放得下就在上方（输入框在页面底部），否则下方；左右夹在窗口里
  useLayoutEffect(() => {
    const place = () => {
      const a = anchor.current?.getBoundingClientRect();
      const el = box.current;
      if (!a || !el) {
        return;
      }
      const w = el.offsetWidth;
      const h = el.offsetHeight;
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      let left = a.right - w;
      left = Math.max(MARGIN, Math.min(left, vw - w - MARGIN));
      let top = a.top - GAP - h;
      if (top < MARGIN) {
        top = a.bottom + GAP + h <= vh - MARGIN ? a.bottom + GAP : Math.max(MARGIN, vh - h - MARGIN);
      }
      setPos({ left, top });
    };
    place();
    window.addEventListener("resize", place);
    window.addEventListener("scroll", place, true);
    return () => {
      window.removeEventListener("resize", place);
      window.removeEventListener("scroll", place, true);
    };
  }, [anchor, use, at]);

  // Esc、点外面关闭（点触发元素交给它自己的开关）
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        close.current();
      }
    };
    const onDown = (e: MouseEvent) => {
      const target = e.target as Node;
      if (!box.current?.contains(target) && !anchor.current?.contains(target)) {
        close.current();
      }
    };
    document.addEventListener("keydown", onKey, true);
    document.addEventListener("mousedown", onDown, true);
    return () => {
      document.removeEventListener("keydown", onKey, true);
      document.removeEventListener("mousedown", onDown, true);
    };
  }, [anchor]);

  const rows = rowsOf(use);
  const reserve = Math.round(use.window * (1 - at));
  const free = Math.max(0, use.window - reserve - use.tokens);
  const options = THRESHOLDS.includes(at) ? THRESHOLDS : [...THRESHOLDS, at].sort((a, b) => a - b);
  const share = (n: number) => pct(n / use.window);

  return createPortal(
    <div ref={box} className="ctxpanel" role="dialog" aria-label="上下文明细"
      style={pos ? { left: pos.left, top: pos.top } : { visibility: "hidden", left: 0, top: 0 }}>
      <div className="ctxpanel-h">
        <span><strong>上下文</strong> · {percentText(use)} 已用</span>
        <span className="ctxpanel-total">{shortTokens(use.tokens)} / {shortTokens(use.window)}</span>
      </div>
      <div className="ctxpanel-bar" aria-hidden="true">
        {rows.map((row) => (
          <span key={row.key} className="ctxpanel-seg" style={{ width: `${(row.tokens / use.window) * 100}%`, background: row.color }} />
        ))}
        <span className="ctxpanel-reserve" style={{ width: `${(1 - at) * 100}%` }} />
        <span className="ctxpanel-mark" style={{ left: `${at * 100}%` }} title={`自动压缩线 ${Math.round(at * 100)}%`} />
      </div>
      <label className="ctxpanel-th">
        <span>自动压缩阈值</span>
        <select value={String(at)} onChange={(e) => void saveThreshold(Number(e.target.value))}>
          {options.map((v) => <option key={v} value={String(v)}>{Math.round(v * 100)}%</option>)}
        </select>
      </label>
      <p className="ctxpanel-note muted small">调低会更早压缩早期消息，留给新内容的空间更多；改了下一次调模型就生效（所有 Session 与工作台共用）。</p>
      <ul className="ctxpanel-list">
        {rows.map((row) => (
          <PartRow key={row.key} color={row.color} label={row.label} tokens={row.tokens} share={share(row.tokens)} />
        ))}
        <PartRow minor color="var(--line-strong)" striped label="自动压缩余量" tokens={reserve} share={share(reserve)} />
        <PartRow minor color="transparent" label="剩余空间" tokens={free} share={share(free)} />
      </ul>
      <p className="ctxpanel-foot muted small">最近一次调模型时发出的内容；各类按字符数估算后按服务商报的实际 token 校正。</p>
    </div>,
    document.body,
  );
}

function PartRow({ color, label, tokens, share, minor, striped }: {
  color: string; label: ReactNode; tokens: number; share: string; minor?: boolean; striped?: boolean;
}) {
  return (
    <li className={minor ? "minor" : undefined}>
      <span className={`ctxpanel-dot${striped ? " striped" : ""}${color === "transparent" ? " hollow" : ""}`}
        style={striped || color === "transparent" ? undefined : { background: color }} />
      <span className="ctxpanel-name">{label}</span>
      <span className="ctxpanel-num">{shortTokens(tokens)}</span>
      <span className="ctxpanel-pct">{share}</span>
    </li>
  );
}
