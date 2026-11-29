import { useEffect, useState } from "react";
import { api, errorText, type UsageDay, type UsageRange, type UsageReport } from "../api";
import { addDays, md, weekStart } from "../dashboard/metrics";

// 设置页「用量」（P-002）：左边 概览 / 模型 切换，右边 全部 / 30 天 / 7 天 筛选。只看 Token 数和缓存命中率，不计价
type View = "overview" | "models";

const VIEWS: [View, string][] = [["overview", "概览"], ["models", "模型"]];
const RANGES: [UsageRange, string][] = [["all", "全部"], ["30d", "30 天"], ["7d", "7 天"]];
const VIEW_KEY = "jobapply.usage.view";
const RANGE_KEY = "jobapply.usage.range";

// 模型配色：前几个模型各一色，其余并成「其他」
const COLORS = ["var(--s1)", "var(--s2)", "#4c7bb5", "#a35d9a", "#c9a227", "#5aa9a0"];
const OTHER = "其他";
const OTHER_COLOR = "var(--axis)";

function stored<T extends string>(key: string, allowed: [T, string][], fallback: T): T {
  try {
    const value = localStorage.getItem(key);
    return allowed.some(([id]) => id === value) ? (value as T) : fallback;
  } catch {
    return fallback;
  }
}

function remember(key: string, value: string) {
  try {
    localStorage.setItem(key, value);
  } catch {
    // 记不住也照常切换
  }
}

// 1234 → 1.2K，3456789 → 3.5M
export function tokens(n: number): string {
  if (n < 1000) return String(n);
  if (n < 1_000_000) return `${(n / 1000).toFixed(n < 10_000 ? 1 : 0)}K`;
  if (n < 1_000_000_000) return `${(n / 1_000_000).toFixed(1)}M`;
  return `${(n / 1_000_000_000).toFixed(1)}B`;
}

function pct(rate: number | null): string {
  return rate === null ? "—" : `${(rate * 100).toFixed(1)}%`;
}

export default function UsageSettings() {
  const [view, setView] = useState<View>(() => stored(VIEW_KEY, VIEWS, "overview"));
  const [range, setRange] = useState<UsageRange>(() => stored(RANGE_KEY, RANGES, "all"));
  const [report, setReport] = useState<UsageReport | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    setError(null);
    api.usage(range).then((r) => live && setReport(r), (e) => live && setError(errorText(e)));
    return () => {
      live = false;
    };
  }, [range]);

  return (
    <section className="card usage-page">
      <div className="usage-bar">
        <div className="seg" role="group" aria-label="视图">
          {VIEWS.map(([id, label]) => (
            <button key={id} aria-pressed={view === id} onClick={() => { setView(id); remember(VIEW_KEY, id); }}>
              {label}
            </button>
          ))}
        </div>
        <div className="seg" role="group" aria-label="时间范围">
          {RANGES.map(([id, label]) => (
            <button key={id} aria-pressed={range === id} onClick={() => { setRange(id); remember(RANGE_KEY, id); }}>
              {label}
            </button>
          ))}
        </div>
      </div>
      {error ? <p className="error">{error}</p>
        : !report ? <p className="empty">加载中…</p>
          : report.totals.messages === 0 ? <p className="empty">这段时间还没有用量记录。和 Agent 对话、投递之后，这里会按模型统计 Token 和缓存命中率。</p>
            : view === "overview" ? <Overview report={report} /> : <Models report={report} />}
    </section>
  );
}

// ---- 概览：KPI + 日历热力图 ----

function Overview({ report }: { report: UsageReport }) {
  const t = report.totals;
  const items: [string, string, string?][] = [
    ["会话", String(t.sessions)],
    ["消息", String(t.messages), "模型回复次数"],
    ["Token 总量", tokens(t.total), `输入 ${tokens(t.input)} · 输出 ${tokens(t.output)}`],
    ["缓存命中率", pct(t.cacheHitRate), `命中 ${tokens(t.cacheRead)} 输入 Token`],
    ["活跃天数", String(t.activeDays)],
    ["高峰时段", t.peakHour === null ? "—" : `${t.peakHour}:00`],
    ["最常用模型", t.topModel ?? "—"],
  ];
  return (
    <>
      <div className="usage-kpis">
        {items.map(([label, value, tip]) => (
          <div key={label} className="kpi" title={tip ?? value}><b>{value}</b><span>{label}</span></div>
        ))}
      </div>
      <Heatmap report={report} />
    </>
  );
}

const CELL = 12;
const GAP = 3;
const HL = 24;
const HT = 18;

// GitHub 风格：一列一周（周一在上），颜色深浅是当天 Token 总量。「全部」看最近一年
function Heatmap({ report }: { report: UsageReport }) {
  const end = report.to;
  const first = report.range === "all" ? addDays(end, -364) : report.from ?? end;
  const start = weekStart(first);
  const byDay = new Map(report.days.map((d) => [d.date, d]));
  const visible = report.days
    .filter((d) => d.date >= first && d.date <= end && d.tokens > 0)
    .map((d) => d.tokens)
    .sort((a, b) => a - b);
  const p95 = visible.length === 0
    ? 1
    : Math.max(1, visible[Math.min(visible.length - 1, Math.ceil(visible.length * 0.95) - 1)]);
  const hasPeak = visible.some((v) => v > p95);
  const weeks: string[] = [];
  for (let w = start; w <= end; w = addDays(w, 7)) {
    weeks.push(w);
  }
  const W = HL + weeks.length * (CELL + GAP);
  const H = HT + 7 * (CELL + GAP);
  const level = (v: number) => (v <= 0 ? "l0" : v > p95 ? "peak" : `l${Math.min(4, Math.ceil((v / p95) * 4))}`);
  return (
    <div className="usage-heat">
      <div className="chartwrap">
        <svg className="chart" viewBox={`0 0 ${W} ${H}`} width={W} height={H} role="img" aria-label="每日 Token 热力图">
          {["一", "三", "五"].map((label, i) => (
            <text key={label} x={0} y={HT + (i * 2) * (CELL + GAP) + CELL - 2}>{label}</text>
          ))}
          {weeks.map((w, col) => {
            const month = Number(w.slice(5, 7));
            const prev = col > 0 ? Number(weeks[col - 1].slice(5, 7)) : null;
            const x = HL + col * (CELL + GAP);
            return (
              <g key={w}>
                {(prev === null || prev !== month) && col < weeks.length - 1 && <text x={x} y={11}>{month}月</text>}
                {Array.from({ length: 7 }, (_, row) => {
                  const day = addDays(w, row);
                  if (day > end || day < first) return null;
                  const data: UsageDay | undefined = byDay.get(day);
                  const v = data?.tokens ?? 0;
                  return (
                    <rect key={day} className={`heat ${level(v)}`} x={x} y={HT + row * (CELL + GAP)}
                      width={CELL} height={CELL} rx={2}>
                      <title>{v > 0 ? `${day}：${tokens(v)} Token · ${data?.messages ?? 0} 条消息${v > p95 ? "（峰值 >P95）" : ""}` : `${day}：无`}</title>
                    </rect>
                  );
                })}
              </g>
            );
          })}
        </svg>
      </div>
      <div className="usage-heat-legend">
        少{[0, 1, 2, 3, 4].map((l) => <i key={l} className={`heat l${l}`} />)}多
        {hasPeak && <span className="usage-heat-peak"><i className="heat peak" />峰值 (&gt;P95)</span>}
      </div>
    </div>
  );
}

// ---- 模型：按日堆叠柱状图 + 模型明细 ----

function Models({ report }: { report: UsageReport }) {
  const top = report.models.slice(0, COLORS.length);
  const rest = report.models.slice(COLORS.length);
  const color = new Map(top.map((m, i) => [m.model, COLORS[i]]));
  const series = [...top.map((m) => m.model), ...(rest.length > 0 ? [OTHER] : [])];
  return (
    <>
      <Stacked report={report} series={series} color={(name) => color.get(name) ?? OTHER_COLOR} />
      <div className="usage-models">
        {report.models.map((m) => (
          <div key={m.model} className="usage-model">
            <i style={{ background: color.get(m.model) ?? OTHER_COLOR }} />
            <span className="usage-model-name" title={m.provider ? `${m.model}（${m.provider}）` : m.model}>{m.model}</span>
            <span className="usage-model-io" title="输入 · 输出 Token">{tokens(m.input)} · {tokens(m.output)}</span>
            <span className="usage-model-hit" title="缓存命中率">命中 {pct(m.cacheHitRate)}</span>
            <span className="usage-model-share">{(m.share * 100).toFixed(1)}%</span>
          </div>
        ))}
      </div>
    </>
  );
}

const SH = 190;
const SL = 40;
const SB = 24;
const ST = 10;
const SR = 8;
const MAX_BARS = 62;

// 每天一根柱子（超过 62 天时按周合并），柱子里按模型堆叠 Token
function Stacked({ report, series, color }: {
  report: UsageReport;
  series: string[];
  color: (name: string) => string;
}) {
  const end = report.to;
  const first = report.from ?? end;
  let days: string[] = [];
  for (let d = first; d <= end; d = addDays(d, 1)) {
    days.push(d);
  }
  const weekly = days.length > MAX_BARS;
  if (weekly) {
    days = [...new Set(days.map(weekStart))];
  }
  const known = new Set(series.filter((s) => s !== OTHER));
  const buckets = days.map((key) => {
    const values = new Map<string, number>();
    for (const day of report.days) {
      if ((weekly ? weekStart(day.date) : day.date) !== key) continue;
      for (const [model, v] of Object.entries(day.models)) {
        const name = known.has(model) ? model : OTHER;
        values.set(name, (values.get(name) ?? 0) + v);
      }
    }
    return { key, values, total: [...values.values()].reduce((a, b) => a + b, 0) };
  });
  const yMax = Math.max(1, ...buckets.map((b) => b.total));
  const y = (v: number) => ST + (1 - v / yMax) * (SH - ST - SB);
  const slot = Math.max(10, Math.min(36, 900 / buckets.length));
  const W = Math.max(360, buckets.length * slot + SL + SR);
  const band = (W - SL - SR) / buckets.length;
  const bw = Math.max(4, Math.min(22, band * 0.6));
  const step = Math.ceil(buckets.length / 10);
  return (
    <div className="usage-stacked">
      <div className="legend">
        {series.map((s) => <span key={s}><i className="circ" style={{ background: color(s) }} />{s}</span>)}
        <span className="usage-note">{weekly ? "按周（周一起算）" : "按日"} · Token</span>
      </div>
      <div className="chartwrap">
        <svg className="chart" viewBox={`0 0 ${W} ${SH}`} role="img" aria-label="按日堆叠的模型 Token"
          style={{ width: "100%", minWidth: 360, maxWidth: W, height: "auto" }}>
          {[0, yMax / 2, yMax].map((v) => (
            <g key={v}>
              <line x1={SL} x2={W - SR} y1={y(v)} y2={y(v)} stroke={v === 0 ? "var(--axis)" : "var(--grid)"} strokeWidth={1} />
              <text x={SL - 6} y={y(v) + 4} textAnchor="end">{tokens(Math.round(v))}</text>
            </g>
          ))}
          {buckets.map((b, i) => {
            const cx = SL + band * i + band / 2;
            let base = 0;
            return (
              <g key={b.key}>
                <title>{`${weekly ? `${md(b.key)} 那周` : b.key}：${tokens(b.total)} Token`
                  + series.filter((s) => b.values.get(s)).map((s) => `\n${s}：${tokens(b.values.get(s) ?? 0)}`).join("")}</title>
                <rect x={SL + band * i} y={ST} width={band} height={SH - ST - SB} fill="transparent" />
                {series.map((s) => {
                  const v = b.values.get(s) ?? 0;
                  if (v <= 0) return null;
                  const top = y(base + v);
                  const h = y(base) - top;
                  base += v;
                  return <rect key={s} x={cx - bw / 2} y={top} width={bw} height={Math.max(1, h)} fill={color(s)} />;
                })}
                {i % step === 0 && <text x={cx} y={SH - 7} textAnchor="middle">{md(b.key)}</text>}
              </g>
            );
          })}
        </svg>
      </div>
    </div>
  );
}
