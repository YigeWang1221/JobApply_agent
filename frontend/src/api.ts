// 对后端接口的薄封装。出错时把后端返回的 {"error": "..."} 原样交给页面显示。
// 写接口一律带 Content-Type: application/json（后端的本地请求防护要求这样，没有请求体时发 {}，DELETE 也一样）；上传文件（原件、附件）除外。

export class ApiError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const init: RequestInit = { method };
  if (method !== "GET") {
    init.headers = { "Content-Type": "application/json" };
    init.body = JSON.stringify(body ?? {});
  }
  return parse<T>(await fetch(path, init));
}

// 上传一个文件：multipart 字段 file，不设 Content-Type（浏览器自己带 boundary）
async function uploadFile<T>(path: string, file: File, fields: Record<string, string> = {}): Promise<T> {
  const form = new FormData();
  form.append("file", file);
  Object.entries(fields).forEach(([name, value]) => form.append(name, value));
  return parse<T>(await fetch(path, { method: "POST", body: form }));
}

async function parse<T>(response: Response): Promise<T> {
  const text = await response.text();
  let data: unknown = null;
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      data = null;
    }
  }
  if (!response.ok) {
    const message =
      data && typeof data === "object" && "error" in data ? String((data as { error: unknown }).error) : text;
    throw new ApiError(response.status, message || `HTTP ${response.status}`);
  }
  return data as T;
}

// 全应用只有一份的浏览器连接状态：generation 是第几次连上（还没连上过为 0）
export interface BrowserState {
  // stalled：连着，但浏览器没回话（多半是有页面没响应，C011-fix）
  state: "not_connected" | "connecting" | "connected" | "stalled" | "disconnected";
  reason: string | null;
  since: string | null;
  generation: number;
}

// 接口格式：chatgpt = ChatGPT 套餐（Responses API，用 ChatGPT 登录，C028）
export type ModelFormat = "openai" | "anthropic" | "chatgpt";

export interface Preset {
  id: string;
  label: string;
  format: ModelFormat | null;
  baseUrl: string | null;
  keyRequired: boolean;
  note: string | null;
}

export interface TestRecord {
  model: string;
  ok: boolean;
  tools: boolean;
  latencyMs: number;
  at: string;
  error: string | null;
}

export interface Provider {
  id: string;
  preset: string;
  format: ModelFormat;
  baseUrl: string;
  keyVariable: string;
  keySet: boolean;
  keyLast4: string | null;
  models: string[];
  tested: TestRecord[];
  usedBy: string[];
  headers: ProviderHeader[];
  // ChatGPT 套餐的登录状态（C028）：只有 chatgpt 格式的提供方有，其它为 null 或没有
  account?: { signedIn: boolean; email: string | null } | null;
}

// ChatGPT 登录轮询状态（C028）
export interface ChatGptStatus {
  state: "idle" | "pending" | "signed_in" | "error";
  email: string | null;
  error: string | null;
}

// 自定义请求头（C025）：密钥头的 value 为 null，set 表示 .env 里有没有值
export interface ProviderHeader {
  name: string;
  value: string | null;
  secret: boolean;
  set: boolean;
}

export interface Assignment {
  provider: string;
  model: string;
  // 显示思考（C006-agent）：只有 Anthropic 格式的提供方用它；后端没给这个字段时设置页不显示开关
  showThinking?: boolean;
  // 思考强度（C027）：只对 OpenAI 格式的 DeepSeek 模型生效；不写或 null = 默认（模型自己的）
  thinking?: Thinking | null;
  // 上下文窗口覆盖（token）：0 表示清空回退模型默认，正整数覆盖 models.yaml 的 context_window
  contextWindow?: number | null;
}

export type Thinking = "off" | "low" | "medium" | "high" | "max";

export type Usage = "main" | "auxiliary" | "cross_check";

export interface ModelSettings {
  providers: Provider[];
  assignments: Partial<Record<Usage, Assignment>>;
  presets: Preset[];
}

export interface TestResult {
  ok: boolean;
  latencyMs: number;
  model: string;
  supportsTools: boolean;
  promptTokens: number | null;
  completionTokens: number | null;
  error: string | null;
}

export interface Asset {
  key: string;
  fileName: string;
  type: string;
  size: string;
  sha256: string;
  uploadedAt: string;
  description: string;
  // C004-A-fix：简历 / 通用资料；简历归属的 Project（空 = 未归属）。旧数据升级前分类可能为空
  category: AssetCategory | "";
  project: string;
}

export type AssetCategory = "简历" | "通用资料";

export interface UploadResult {
  asset: Asset;
  duplicate: boolean;
  analysisNote: string | null;
}

export interface Source {
  key: string;
  type: "dir" | "github";
  location: string;
  version: string;
  registeredAt: string;
  lastScannedAt: string;
  fileCount: string;
  description: string;
}

// 目录选择框：只有子目录的名字和路径；registrable 为 false 的目录（storage 相关）可以点进去，但不能登记
export interface DirectoryListing {
  path: string;
  parent: string | null;
  registrable: boolean;
  directories: { name: string; path: string; registrable: boolean }[];
}

export interface RepoSummary {
  fullName: string;
  description: string;
  fork: boolean;
  archived: boolean;
  pushedAt: string;
}

// 登记结果：只给 GitHub owner 时返回 owner 和它的公开仓库，不登记
export type RegisterResult =
  | { source: Source; duplicate: boolean }
  | { owner: string; repositories: RepoSummary[] };

export interface SourceScan {
  version: string;
  files: { path: string; kind: string; chars: number }[];
  skipped: { path: string; reason: string }[];
  chars: number;
  commits: { count: number; firstAt: string | null; lastAt: string | null; ownPercent: number | null;
    recentTitles: string[] } | null;
  warnings: string[];
  githubCalls: number;
  overLimit: boolean;
}

export interface Section {
  id: string;
  heading: string;
  text: string;
}

export interface Bilingual {
  zh: string | null;
  en: string | null;
}

// 整理出来的项目卡候选（后端 ProjectCard 原样序列化，reviewed 是 ZH / EN）
export interface CandidateCard {
  slug: string;
  aliases: string[];
  title: Bilingual | null;
  kind: string | null;
  period: { from: string | null; to: string | null; precision: string | null } | null;
  teamSize: number | null;
  stack: string[];
  links: { kind: string | null; url: string }[];
  sources: string[];
  zh: Section[];
  en: Section[];
}

export type DecisionKind = "accept" | "edit" | "reject" | "conflict";
export type ClaimUse = "forms_and_resume" | "interview_only" | "none";

export interface ImportCandidate {
  id: string;
  kind: "fact" | "project";
  group: string;
  key: string;
  value: string | null;
  zh: string | null;
  en: string | null;
  factClass: "A" | "B" | null;
  project: CandidateCard | null;
  evidence: string | null;
  origins: { source: string; locator: string | null }[];
  claim: string | null;
  comparison: "new" | "different" | "same";
  existing: { value?: string | null; zh?: string | null; en?: string | null } | null;
  alternatives: { source: string; value: string | null; zh: string | null; en: string | null }[];
  notes: string[];
  decision: { decision: DecisionKind | "same"; use: ClaimUse | null; at: string | null; warnings: string[] } | null;
}

export interface ImportProgress {
  message: string;
  sources_done: number;
  sources_total: number;
  model_calls: number;
  github_calls: number;
}

export interface ImportRunSummary {
  id: string;
  status: ImportRun["status"];
  created_at: string;
  updated_at: string;
  sources: string[];
  candidates: number;
  decided: number;
  error: string | null;
}

export interface ImportRun {
  id: string;
  status: "estimated" | "running" | "reviewing" | "done" | "failed";
  created_at: string;
  updated_at: string;
  sources: string[];
  progress?: ImportProgress;
  candidates?: ImportCandidate[];
  warnings?: string[];
  error?: string;
  estimate: {
    sources: { key: string; type: string; location: string; scan: SourceScan; modelCalls: number;
      githubCallsPlanned: number }[];
    chars: number;
    modelCalls: number;
    githubCallsUsed: number;
    githubCallsPlanned: number;
    warnings: string[];
    overLimit: boolean;
  } | null;
}

export interface ProfileFact {
  key: string;
  value: string | null;
  zh: string | null;
  en: string | null;
  class: "A" | "B";
  source: string | null;
  sourceDeleted: boolean;
  claim: string | null;
  reviewed: ("zh" | "en")[];
  confirmedAt: string | null;
}

export interface ProfileCard {
  slug: string;
  title: Bilingual | null;
  aliases: string[];
  kind: string | null;
  period: { from: string | null; to: string | null } | null;
  teamSize: number | null;
  stack: string[];
  links: { kind: string | null; url: string }[];
  sources: string[];
  roleClaim: string | null;
  reviewed: ("zh" | "en")[];
  zh: Section[];
  en: Section[];
}

export interface ProfileSummary {
  generatedAt: string | null;
  userEdited: string[];
  reviewed: ("zh" | "en")[];
  zh: Section[];
  en: Section[];
}

export interface Profile {
  groups: Record<string, ProfileFact[]>;
  projects: ProfileCard[];
  summary: ProfileSummary | null;
}

export interface SummaryCandidate {
  current: ProfileSummary | null;
  zh: Section[];
  en: Section[];
  suggestions: Record<string, string>;
  userEdited: string[];
  warnings: string[];
}

// 申请线程（agent-runtime.md 7.1）。Agent 在后台跑；要用户时 status 是 waiting_user，message 写着要做什么。
// 只放问题原文和选项；fieldClass 为 C 的问题不能在面板里回答，只能由用户在浏览器里亲自填
export interface ApplicationQuestion {
  id: string;
  text: string;
  options?: string[] | null;
  required?: boolean | null;
  fieldClass?: "A" | "B" | "C" | null;
  page?: string | null;
}

// 页面上的一个上传位置（简历、作品集、成绩单等）
export interface FileSlot {
  id: string;
  label: string;
  accept?: string | null;
  required?: boolean | null;
  note?: string | null;
}

export interface PlanItem {
  text: string;
  status: "todo" | "doing" | "done" | "blocked" | string;
}

// 申请状态里的一个字段（C019）。值不在侧栏显示
export interface StateField {
  id: string;
  section?: string | null;
  label: string;
  widget?: string | null;
  status?: "todo" | "filled" | "verified" | "needs_user" | "skipped" | string | null;
  note?: string | null;
}

// 申请状态（C019）：现在在哪一步、计划、字段清单、决定和站点规律
export interface ApplicationState {
  stage?: string | null;
  steps?: PlanItem[] | null;
  fields?: StateField[] | null;
  notes?: string[] | null;
}

export interface ApplicationStatus {
  job: string;
  project?: string | null;
  session?: string | null;
  status: "running" | "waiting_user" | "ready" | "failed" | string;
  message?: string | null;
  questions?: ApplicationQuestion[] | null;
  fileSlots?: FileSlot[] | null;
  assets?: Asset[] | null;
  disconnected?: boolean;
  state?: ApplicationState | null;
  // context / window（P-004）：最近一次模型调用的上下文 token 与那时的窗口；还没调过模型时为 0。parts：按类别的明细（T04）
  usage?: {
    modelCalls: number; toolCalls: number; tokens: number; context?: number; window?: number;
    parts?: ContextPart[] | null;
  } | null;
  prepState?: PrepState | null;
  // 报告的状态：draft（填写中的草稿）、final（停在提交前时定稿）；还没有报告时为 null。正文用 api.report 读
  report?: "draft" | "final" | null;
  round?: number | null;
  error?: string | null;
  // 这个申请已经存下的附件（C006-fix）：上传位置也可以选它们（attachment:<id>）
  attachments?: SentAttachment[] | null;
  // 运行中插了、Agent 还没看到的话（C010）
  inserted?: string[] | null;
  // 运行中排队、等这次运行结束后发出的话（P-004）
  queued?: string[] | null;
}

export interface ReplyBody {
  session: string;
  text?: string;
  answers?: Record<string, string>;
  // 按 fileSlots 的顺序，每个对应一个上传位置：原件键，或 attachment:<附件编号>；不选写空字符串
  files?: string[];
  // 这次回复附的文件（C006-fix），上传接口返回的编号
  attachments?: string[];
  // 运行中：true 排队（本轮结束后发出，P-004），不写为插话（C010）
  queue?: boolean;
}

// 当前上下文占用（P-004）：最近一次模型调用的输入 token（与自动压缩同一口径）和模型上下文窗口
export interface ContextUse {
  tokens: number;
  window: number;
  // 按类别的明细（T04），各项之和等于 tokens；旧数据没有
  parts?: ContextPart[] | null;
}

// 上下文明细的一类（T04）：key 为 system / tools / skills / memory / state / page / summary / messages
export interface ContextPart {
  key: string;
  tokens: number;
}

// 自动压缩阈值（T04）：上下文窗口的比例，全局设置
export interface CompactionSettings {
  threshold: number;
  defaultThreshold: number;
}

// 回复里附的文件、图片（C006-fix）：选中后立刻上传拿到编号，发送时只带编号
// Chrome 里一个没有主人的标签页（C006-fix-browser 第 2 节）：只给你看，你选了才交给 Agent
export interface BrowserTab {
  index: number;
  title: string;
  url: string;
}

export interface Attachment {
  id: string;
  name: string;
  size: number;
  contentType: string;
  image: boolean;
}

// 已发出的用户消息上的附件；url 用来显示缩略图、点开看原件
export interface SentAttachment {
  id: string;
  name: string;
  contentType: string;
  image: boolean;
  url: string;
}

// 单个附件的上限，和后端一致
export const MAX_ATTACHMENT_BYTES = 20 * 1024 * 1024;

// Project / Session / Job（C005）：候选池、对话 Agent、申请工作台
export type PrepState = "preparing" | "needs_input" | "awaiting_review" | "paused" | "failed";

export type LeadStatus = "new" | "shortlisted" | "skipped" | "closed" | "converted";

export interface JobView {
  id: string;
  project: string;
  company: string;
  title: string;
  city: string[];
  type: string | null;
  url: string | null;
  site: string | null;
  source: string | null;
  discoveredIn: string | null;
  leadStatus: LeadStatus;
  skipReason: string | null;
  phase: string | null;
  // prep 的子状态（C030 收敛为 5 个）：preparing / needs_input / awaiting_review / paused / failed
  prepState: PrepState | null;
  label: string;
  verified: "verified" | "not_found" | null;
  officialUrl: string | null;
  note: string | null;
  // 申请线程的状态：running / waiting_user / ready / failed；还没有申请线程时为 null
  application: string | null;
  // 投递以后（C007）：用户确认提交的时间、最近一次反馈的时间、下次查看的日期（yyyy-MM-dd）
  appliedAt: string | null;
  lastCheckedAt: string | null;
  nextCheckAt: string | null;
  // 申请 Agent 结束时页面已经像投递成功了，确认卡片写「确认一下」
  pageLooksSubmitted: boolean;
  // 阶段变化（转为申请、阶段变化、结束），按时间先后；只有 Project 主页和全局页的列表带，其它地方为 null
  events: PhaseEvent[] | null;
  // 下面三个由服务器算好（C006-fix 第 6 节），前端只读：「该查看了」（按服务器的今天）、分组、能不能开始申请线程
  due: boolean;
  bucket: JobBucket;
  canStart: boolean;
  // 简历排名（C008，job.md 的 resume_choice）：对话 Agent 开始申请前排的；用户说不用排时只有 skipped
  resumeChoice?: ResumeChoice | null;
  // 招聘轮次（C014-A，job.md 的 rounds），按 seq 排好；result 已由服务器按今天算过 unknown（用户未同步）
  rounds: RoundView[];
  // 结束的原因（用户写的原话）和时间（C024）；没结束时为 null
  outcomeReason: string | null;
  closedAt: string | null;
  // 用户记的「投递失败 / 不投了」可以撤销（C024）
  canReopen: boolean;
  // 后续段（C022）的运行状态：running / idle / interrupted；没投递过（没有后续段）或后端没带时为 null（C024-fix）
  followup?: "running" | "idle" | "interrupted" | null;
  // 查官网状态（C026）：最近一次查到的、等用户核准的建议、最近核准的官网阶段名、是否在排队 / 在查
  portalCheck?: PortalCheck | null;
  proposal?: StatusProposal | null;
  checking?: "queued" | "running" | null;
}

// 查官网状态（C026）：Agent 只记建议，用户在核准列表里核准后才改阶段
export type PortalCheck = {
  result: "found" | "needs_login" | "not_found";
  stage: string | null;
  quote: string | null;
  url: string | null;
  checkedAt: string;
};

export type StatusProposal = {
  stage: string | null;
  quote: string | null;
  url: string | null;
  at: string;
  phase: string | null;
  outcome: string | null;
  round: { name: string; type: string; result: string | null } | null;
};

export type StatusChecks = {
  queued: string[];
  running: string[];
  done: string[];
  total: number;
  found: number;
  needsLogin: number;
  notFound: number;
  skipped: { jobId: string; reason: string }[];
  // 整批查完后给用户在 Chrome 里开的页（C026-fix：要登录、没找到状态页的门户，一个网站一页）
  opened: string[];
  // 要你处理的门户（P-003 C）：要登录、没找到状态页、出错；跨批留着，查到了或者结束了才去掉
  attention: StatusCheckAttention[];
};

export type StatusCheckAttention = {
  jobId: string;
  project: string;
  company: string;
  title: string;
  result: "needs_login" | "not_found" | "failed";
  url: string | null;
  reason: string | null;
};

// 推送里的 statusChecks 事件（P-003 C）：发生了什么、哪一份、结果，和此刻的完整进度
export type StatusCheckUpdate = {
  kind: "started" | "checked" | "stopped" | "opened" | "finished";
  jobId: string | null;
  result: string | null;
  checks: StatusChecks;
};

export type ProposalResult = { done: string[]; failed: { jobId: string; reason: string }[] };

export type ProjectCheckDays = { days: number | null; global: number; effective: number };

// 用户在工作台里记的两种结果（C024）
export type OutcomeKind = "apply_failed" | "gave_up";

export interface RoundView {
  seq: number;
  name: string;
  type: string;
  scheduledAt: string | null;
  happenedAt: string | null;
  format: string | null;
  interviewerRole: string | null;
  // pending / passed / failed / cancelled / unknown
  result: string;
  // 写过复盘：正文用 api.roundReview 读
  review: boolean;
  questionCount: number;
  // 复盘里每道题的主题（一题多个主题时都算）
  topics: string[];
}

export interface ResumeChoice {
  asset?: string;
  file?: string;
  ranking?: { key: string; file: string; rank: number; reason: string; gap: string }[];
  suggestions?: string[];
  skipped?: string;
  at: string;
  session?: string;
}

// 分组（服务器 JobBucket）：lead 候选池里还在考虑；preparing 准备中；waiting 准备中、要你做事（申请线程在等你 / 失败 / 中断，
// 或者 prep 是 needs_input / failed）；ready 停在提交前；applied 投递以后、没结束；
// closed 跳过 / 下线 / 已结束
export type JobBucket = "lead" | "preparing" | "waiting" | "ready" | "applied" | "closed";

// to 是变化后的标签：applied、screening…、prep:preparing、closed:rejected；
// lead_status_changed 只有候选「跳过」那一条（to 是 lead:skipped，C024-fix：Failures 显示日期）
export interface PhaseEvent {
  at: string;
  type: "converted" | "phase_changed" | "closed" | "lead_status_changed";
  to: string;
}

export function localDay(date = new Date()): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

// 停在提交前、等用户说提交了没有（C007）
export function awaitingSubmit(job: JobView): boolean {
  return job.bucket === "ready";
}

// 已打开的工作台（C021）：这个 Session 下面已经开了申请线程的岗位，左侧栏第三级用它
export interface WorkspaceSummary {
  id: string;
  company: string;
  title: string;
  // 申请线程状态：running / queued / waiting_user / ready / failed / interrupted / done；还没有线程时为 null
  application: string | null;
  bucket: JobBucket;
  // 阶段机器值（applied、prep:needs_input、closed:apply_failed）；给人看时用 status.tsx 的 labelText
  label: string;
  // 后续段的运行状态（C024-fix）；没有后续段时为 null
  followup?: "running" | "idle" | "interrupted" | null;
}

export interface SessionSummary {
  id: string;
  project: string;
  title: string;
  createdAt: string;
  tags: string[];
  jobs: string[];
  handoff: string;
  // 运行中标记（C006-agent）；没有时不显示
  status?: "running" | "idle" | "interrupted" | null;
  // 三级侧栏（C021）：后端还没有给这个字段时按空列表处理
  workspaces?: WorkspaceSummary[];
}

export interface ProjectCounts {
  leads: number;
  shortlisted: number;
  preparing: number;
  waiting: number;
  ready: number;
  applied: number;
  // 「该查看了」的申请个数（C007）
  dueChecks: number;
}

export interface ProjectSummary {
  id: string;
  title: string;
  status: string;
  sessions: SessionSummary[];
  counts: ProjectCounts;
}

// 一次工具调用的状态（后端每一步都给）
export type StepStatus = "running" | "done" | "failed" | "rejected";

// C006-agent 的过程步骤（按时间排列）。thinking 只在模型供应商真的给了思考内容时出现
export interface ProcessStep {
  kind: "thinking" | "tool";
  text?: string | null;
  name?: string | null;
  summary?: string | null;
  args?: Record<string, unknown> | null;
  result?: string | null;
  status?: StepStatus | null;
  startedAt?: string | null;
  endedAt?: string | null;
}

export type ChatMessage =
  | { role: "user"; text: string; at: string | null; attachments?: SentAttachment[] | null }
  | {
    role: "assistant"; text: string | null; steps: ProcessStep[]; at: string | null;
    // C006-fix-final-reply：report 申请线程回报（界面不显示，2026-11-07）；status 一次运行的结束说明；模型的消息没有
    // P-002：compaction 上下文压缩断点，text 是摘要；放在断点处，上面的原文照常显示
    kind?: "report" | "status" | "compaction" | null;
  };

// 一次 Subagent 运行（C030）：父运行用 delegate 交出去的一件事，或者查状态。messages 只有读单个时才带
export interface SubRunView {
  id: string;
  mode: string;
  parentRunId: string | null;
  project: string;
  session: string | null;
  job: string | null;
  task: string;
  status: "running" | "done" | "stopped" | "failed" | string;
  startedAt: string | null;
  endedAt: string | null;
  result: string | null;
  messages?: ChatMessage[] | null;
}

// 现在在做什么（C006-agent）；没有时前端退回「对话里最后一个工具」
export interface Activity {
  kind: "thinking" | "tool";
  name?: string | null;
  summary?: string | null;
  since?: string | null;
}

export interface SessionView {
  session: SessionSummary;
  // 本机操作（P-005）：本次或上次运行的模式、外壳是否可用、正在交还或已交还控制
  desktop: boolean;
  desktopAvailable: boolean;
  desktopPaused: boolean;
  // interrupted：上一轮没跑完就断了（例如后端重启），error 写着原因
  status: "running" | "idle" | "interrupted";
  error: string | null;
  messages: ChatMessage[];
  jobs: JobView[];
  activity?: Activity | null;
  // 运行中插了、Agent 还没看到的消息（C010）
  inserted?: string[] | null;
  // 运行中排队、等这次运行结束后发出的消息（P-004）
  queued?: string[] | null;
  // 当前上下文占用（P-004）；还没调过模型时为 null
  context?: ContextUse | null;
}

export interface JobEventView {
  at: string;
  session: string | null;
  actor: string;
  type: string;
  from: string | null;
  to: string;
  reason: string | null;
}

export interface JobDetail {
  job: JobView;
  events: JobEventView[];
  application: ApplicationStatus | null;
  steps: ChatMessage[];
  activity?: Activity | null;
  // 从这个页面发消息用哪个 Session（申请线程的、发现它的；都删了时用 Project 最新的一个，C013）
  session: string | null;
  // 记录里引用、但已经删除的 Session
  deletedSessions: string[];
  // 工作台的后续段（C022）：投递以后另起的一段对话；还在 prep 时为 null
  followup?: FollowupView | null;
}

// 工作台后续段（C022）：和投递段分开存的对话，推送走同一条 /api/events?job=
export interface FollowupView {
  open: boolean;
  status: "running" | "idle" | "interrupted";
  error: string | null;
  messages: ChatMessage[];
  activity?: Activity | null;
  inserted?: string[] | null;
  queued?: string[] | null;
}

// 同时申请（C012）：两个上限和此刻在跑、排队的个数
export interface WorkerSettings {
  workers: number;
  perSite: number;
  maxWorkers: number;
  running: number;
  queued: number;
}

// 经验检索（C022）：本地嵌入模型的状态和下载进度（0–1）
// 候选池归并（C023-C）：原文公司名 / 地点 → 组名（全局缓存）；有名字没归并时 error 是原因，页面按原文分组并提示重试
export interface LeadGroups {
  companies: Record<string, string>;
  cities: Record<string, string>;
  error: string | null;
}

export interface RagStatus {
  state: "absent" | "downloading" | "ready" | "failed";
  progress: number;
  message: string;
}

// 工具调用上限（C018）：申请每次运行、对话每条消息最多几次工具调用；0 = 不限。default* 是 application.yml 的默认值
export interface ToolCallSettings {
  perRun: number;
  perMessage: number;
  defaultPerRun: number;
  defaultPerMessage: number;
}

// Web Search 设置（P-004 T05）：provider 当前选择；keys 只回「填了没有」，不回显 key。
// keySet = 有可用 key（.env 或环境变量），stored = 填在 .env 里（能在设置里清掉），env = .env 变量名
export interface WebSearchKeyState {
  id: string;
  keySet: boolean;
  stored: boolean;
  env: string;
}

export interface WebSearchSettings {
  provider: string;
  providers: string[];
  keys: WebSearchKeyState[];
}

// Skill 管理（P-002）：playbook/skills/ 下的一个 skill。bundled = 预置（删掉后下次启动补回），hasScripts = 带 scripts/
export interface SkillEntry {
  name: string;
  description: string;
  path: string;
  group: string;
  enabled: boolean;
  bundled: boolean;
  hasScripts: boolean;
}

export interface SkillListing {
  skills: SkillEntry[];
  unavailable: { path: string; reason: string }[];
}

// 敏感信息（C014-D）：一个键的名字和「已设置 / 未设置」，从不带值
export interface PersonalKey {
  key: string;
  zh: string;
  en: string;
  fields: string;
  preset: boolean;
  set: boolean;
}

// 设置页「用量」（P-002）：GET /api/usage?range=all|30d|7d。只有 Token 数和缓存命中率，不计价
export type UsageRange = "all" | "30d" | "7d";

export interface UsageTotals {
  sessions: number;
  messages: number; // 模型回复次数
  input: number; // 含缓存命中
  output: number;
  cacheRead: number;
  cacheWrite: number;
  total: number;
  cacheHitRate: number | null; // 0–1；没有输入时为 null
  activeDays: number;
  peakHour: number | null; // 0–23
  topModel: string | null;
}

export interface UsageDay {
  date: string; // YYYY-MM-DD（本机时区）
  messages: number;
  tokens: number;
  models: Record<string, number>;
  // P-004 热力图悬浮提示：当天输入（含缓存命中）、缓存命中的输入与命中率（没有输入时为 null）。旧后端没有这几个字段
  input?: number;
  cacheRead?: number;
  cacheHitRate?: number | null;
}

export interface UsageModel {
  model: string;
  provider: string | null;
  messages: number;
  input: number;
  output: number;
  cacheRead: number;
  total: number;
  cacheHitRate: number | null;
  share: number; // 0–1
}

export interface UsageReport {
  range: UsageRange;
  from: string | null;
  to: string;
  totals: UsageTotals;
  days: UsageDay[];
  models: UsageModel[];
}

const MODELS = "/api/settings/models";
const PERSONAL = "/api/settings/personal";
const enc = encodeURIComponent;
const jobPath = (jobId: string) => `/api/jobs/${encodeURIComponent(jobId)}/application`;

// 数据位置（C017 第 3 节）：source 是根目录从哪来（命令行 / 环境变量、app.yaml、默认）
export interface AppStorage {
  root: string;
  source: "override" | "app-config" | "default";
  needsChoice: boolean;
  existingData: boolean;
  projects: number;
  defaultRoot: string;
}

// 只读检查一个候选位置：kind 是空文件夹 / 已有 JobApply 数据 / 有别的文件
export interface StorageCheck {
  path: string;
  ok: boolean;
  problem: string | null;
  kind: "empty" | "jobapply" | "other" | null;
  projects: number;
}

export const api = {
  modelSettings: () => request<ModelSettings>("GET", MODELS),
  saveProvider: (id: string, body: { preset: string; format: string | null; baseUrl: string; models: string[] }) =>
    request<Provider>("PUT", `${MODELS}/providers/${encodeURIComponent(id)}`, body),
  deleteProvider: (id: string) => request<void>("DELETE", `${MODELS}/providers/${encodeURIComponent(id)}`),
  saveKey: (id: string, key: string) =>
    request<{ keyLast4: string }>("PUT", `${MODELS}/providers/${encodeURIComponent(id)}/key`, { key }),
  saveHeaders: (id: string, headers: { name: string; value: string; secret: boolean }[]) =>
    request<Provider>("PUT", `${MODELS}/providers/${enc(id)}/headers`, { headers }),
  catalog: (id: string) => request<{ models: string[]; labels?: Record<string, string> }>("POST", `${MODELS}/providers/${encodeURIComponent(id)}/catalog`),
  test: (id: string, model: string) =>
    request<TestResult>("POST", `${MODELS}/providers/${encodeURIComponent(id)}/test`, { model }),
  chatgptSignin: (id: string) =>
    request<{ authorizeUrl: string }>("POST", `${MODELS}/providers/${enc(id)}/chatgpt/signin`, {}),
  chatgptStatus: (id: string) => request<ChatGptStatus>("GET", `${MODELS}/providers/${enc(id)}/chatgpt/status`),
  chatgptSignout: (id: string) => request<void>("DELETE", `${MODELS}/providers/${enc(id)}/chatgpt/signin`),
  assign: (main: Assignment | null, auxiliary: Assignment | null, crossCheck: Assignment | null) =>
    request<Partial<Record<Usage, Assignment>>>("PUT", `${MODELS}/assignments`, { main, auxiliary, crossCheck }),

  workerSettings: () => request<WorkerSettings>("GET", "/api/settings/workers"),
  saveWorkerSettings: (workers: number, perSite: number) =>
    request<WorkerSettings>("PUT", "/api/settings/workers", { workers, perSite }),
  leadGroups: (companies: string[], cities: string[]) =>
    request<LeadGroups>("POST", "/api/lead-groups", { companies, cities }),
  ragStatus: () => request<RagStatus>("GET", "/api/rag/status"),
  downloadRagModel: () => request<RagStatus>("POST", "/api/rag/download"),
  toolCallSettings: () => request<ToolCallSettings>("GET", "/api/settings/tool-calls"),
  saveToolCallSettings: (perRun: number, perMessage: number) =>
    request<ToolCallSettings>("PUT", "/api/settings/tool-calls", { perRun, perMessage }),
  compactionSettings: () => request<CompactionSettings>("GET", "/api/settings/compaction"),
  saveCompactionSettings: (threshold: number) =>
    request<CompactionSettings>("PUT", "/api/settings/compaction", { threshold }),
  computerUseSettings: () => request<{ enabled: boolean }>("GET", "/api/settings/computer-use"),
  saveComputerUseSettings: (enabled: boolean) =>
    request<{ enabled: boolean }>("PUT", "/api/settings/computer-use", { enabled }),
  webSearchSettings: () => request<WebSearchSettings>("GET", "/api/settings/web-search"),
  saveWebSearchProvider: (provider: string) =>
    request<WebSearchSettings>("PUT", "/api/settings/web-search", { provider }),
  saveWebSearchKey: (id: string, key: string) =>
    request<WebSearchSettings>("PUT", `/api/settings/web-search/keys/${encodeURIComponent(id)}`, { key }),
  removeWebSearchKey: (id: string) =>
    request<WebSearchSettings>("DELETE", `/api/settings/web-search/keys/${encodeURIComponent(id)}`),
  usage: (range: UsageRange) => request<UsageReport>("GET", `/api/usage?range=${range}`),
  skills: () => request<SkillListing>("GET", "/api/skills"),
  importSkillDir: (path: string) => request<SkillEntry>("POST", "/api/skills/import", { path }),
  importSkillZip: (file: File) => uploadFile<SkillEntry>("/api/skills/import/zip", file),
  setSkillEnabled: (name: string, enabled: boolean) =>
    request<SkillEntry>("PATCH", `/api/skills/${enc(name)}`, { enabled }),
  deleteSkill: (name: string) => request<{ name: string; trash: string }>("DELETE", `/api/skills/${enc(name)}`),

  personalKeys: () => request<{ keys: PersonalKey[] }>("GET", PERSONAL),
  savePersonal: (key: string, value: string, label?: string) =>
    request<PersonalKey>("PUT", `${PERSONAL}/${enc(key)}`, { value, label }),
  clearPersonal: (key: string) => request<PersonalKey>("DELETE", `${PERSONAL}/${enc(key)}`),

  assets: () => request<{ assets: Asset[] }>("GET", "/api/assets"),
  // category 为空时后端按文件名判断；project 是简历归属的 Project
  upload: (file: File, category: AssetCategory | "", project: string) =>
    uploadFile<UploadResult>("/api/assets", file, { category, project }),
  updateAsset: (key: string, change: { description?: string; category?: AssetCategory; project?: string }) =>
    request<Asset>("PATCH", `/api/assets/${encodeURIComponent(key)}`, change),
  deleteAsset: (key: string) =>
    request<{ key: string; trash: string }>("DELETE", `/api/assets/${encodeURIComponent(key)}`),

  sources: () => request<{ sources: Source[] }>("GET", "/api/sources"),
  registerSource: (type: "dir" | "github", location: string) =>
    request<RegisterResult>("POST", "/api/sources", { type, location }),
  browse: (path?: string) =>
    request<DirectoryListing>("GET", `/api/sources/browse${path ? `?path=${encodeURIComponent(path)}` : ""}`),
  deleteSource: (key: string) => request<{ deleted: string }>("DELETE", `/api/sources/${encodeURIComponent(key)}`),
  estimate: (sources: string[]) => request<ImportRun>("POST", "/api/import-runs", { sources }),
  importRun: (id: string) => request<ImportRun>("GET", `/api/import-runs/${encodeURIComponent(id)}`),
  importRuns: () => request<{ runs: ImportRunSummary[] }>("GET", "/api/import-runs"),
  startImport: (id: string) => request<ImportRun>("POST", `/api/import-runs/${encodeURIComponent(id)}/start`),
  decide: (id: string, body: { candidate: string; decision: DecisionKind; value?: Record<string, unknown>;
    use?: ClaimUse }) => request<ImportRun>("POST", `/api/import-runs/${encodeURIComponent(id)}/decisions`, body),

  profile: () => request<Profile>("GET", "/api/profile"),
  editFact: (key: string, body: { value?: string; zh?: string; en?: string; reviewed?: string[] }) =>
    request<ProfileFact>("PUT", `/api/profile/facts/${encodeURIComponent(key)}`, body),
  editProject: (slug: string, body: { title?: Partial<Bilingual>; zh?: Record<string, string>;
    en?: Record<string, string>; reviewed?: string[] }) =>
    request<ProfileCard>("PUT", `/api/profile/projects/${encodeURIComponent(slug)}`, body),
  generateSummary: () => request<SummaryCandidate>("POST", "/api/profile/summary"),
  confirmSummary: (body: { zh: Record<string, string>; en: Record<string, string>; userEdited: string[];
    reviewed: string[] }) => request<ProfileSummary>("PUT", "/api/profile/summary", body),

  // 浏览器连接状态（C006-fix-browser 第 1 节）；变化时全局事件流也会推 browser 事件
  browser: () => request<BrowserState>("GET", "/api/browser"),
  reconnectBrowser: () => request<BrowserState>("POST", "/api/browser/reconnect"),

  projects: () => request<{ projects: ProjectSummary[] }>("GET", "/api/projects"),
  createProject: (id: string, title: string) => request<ProjectSummary>("POST", "/api/projects", { id, title }),
  jobs: () => request<{ jobs: JobView[] }>("GET", "/api/jobs"),
  project: (id: string) => request<{ project: ProjectSummary; jobs: JobView[] }>("GET", `/api/projects/${enc(id)}`),
  createSession: (projectId: string, title?: string) =>
    request<SessionView>("POST", `/api/projects/${enc(projectId)}/sessions`, title ? { title } : {}),
  session: (id: string) => request<SessionView>("GET", `/api/sessions/${enc(id)}`),
  renameSession: (id: string, title: string) => request<SessionView>("PATCH", `/api/sessions/${enc(id)}`, { title }),
  renameProject: (id: string, title: string) => request<ProjectSummary>("PATCH", `/api/projects/${enc(id)}`, { title }),
  // 删除（C013）：挪进 storage/.trash/。Session 还在跑时先停下再挪走（status: deleting）
  deleteSession: (id: string) => request<{ id: string; status: "deleted" | "deleting" }>("DELETE", `/api/sessions/${enc(id)}`),
  deleteProject: (id: string) => request<{ id: string }>("DELETE", `/api/projects/${enc(id)}`),
  // queue（P-004）：运行中排队，本轮结束后发出；不写为插话（C010）
  sendMessage: (id: string, text: string, attachments: string[] = [], queue = false, desktop = false) =>
    request<SessionView>("POST", `/api/sessions/${enc(id)}/messages`,
      { text, desktop, ...(attachments.length > 0 ? { attachments } : {}), ...(queue ? { queue } : {}) }),
  unqueueSession: (id: string, index: number) =>
    request<SessionView>("DELETE", `/api/sessions/${enc(id)}/queued/${index}`),
  sessionAttachment: (id: string, file: File) => uploadFile<Attachment>(`/api/sessions/${enc(id)}/attachments`, file),
  sessionAttachmentUrl: (id: string, attachment: string) => `/api/sessions/${enc(id)}/attachments/${enc(attachment)}`,
  stopSession: (id: string) => request<SessionView>("POST", `/api/sessions/${enc(id)}/stop`),
  // 重新生成最后一条回复（C006-agent）；已经做过的操作不会撤销
  regenerate: (id: string) => request<SessionView>("POST", `/api/sessions/${enc(id)}/regenerate`),
  job: (id: string) => request<JobDetail>("GET", `/api/jobs/${enc(id)}`),
  markLead: (id: string, status: "new" | "shortlisted" | "skipped" | "closed", reason?: string) =>
    request<JobView>("PATCH", `/api/jobs/${enc(id)}/lead`, reason ? { status, reason } : { status }),
  // 用户在 Chrome 里亲自提交了（C007）：awaiting_review → applied，用户的确认就是证据
  markSubmitted: (id: string, note?: string) =>
    request<JobView>("POST", `/api/jobs/${enc(id)}/submitted`, note ? { note } : {}),
  // 岗位下线了：候选标成 closed，已转申请的以 posting_closed 结束
  postingClosed: (id: string, note?: string) =>
    request<JobView>("POST", `/api/jobs/${enc(id)}/posting-closed`, note ? { note } : {}),
  // 还没提交，先放着（C007）。「不投了」走 recordOutcome（C024）
  markNotSubmitted: (id: string, giveUp: boolean, note?: string) =>
    request<JobView>("POST", `/api/jobs/${enc(id)}/not-submitted`, note ? { giveUp, note } : { giveUp }),
  // 投递失败 / 不投了（C024）：原因必填；任何还没结束的阶段都能记
  recordOutcome: (id: string, kind: OutcomeKind, reason: string) =>
    request<JobView>("POST", `/api/jobs/${enc(id)}/outcome`, { kind, reason }),
  // 撤销「投递失败 / 不投了」，回到记之前的状态（C024）
  reopen: (id: string) => request<JobView>("POST", `/api/jobs/${enc(id)}/reopen`),

  startApplication: (jobId: string, body: { project: string; session: string }) =>
    request<ApplicationStatus>("POST", jobPath(jobId), body),
  application: (jobId: string) => request<ApplicationStatus>("GET", jobPath(jobId)),
  reply: (jobId: string, body: ReplyBody) => request<ApplicationStatus>("POST", `${jobPath(jobId)}/reply`, body),
  stop: (jobId: string) => request<ApplicationStatus>("POST", `${jobPath(jobId)}/stop`),
  unqueueReply: (jobId: string, index: number) =>
    request<ApplicationStatus>("DELETE", `${jobPath(jobId)}/queued/${index}`),
  discardWorkspace: (jobId: string, deleteJob: boolean) =>
    request<{ id: string; mode: "thread" | "job" }>("DELETE", `/api/jobs/${enc(jobId)}/workspace`, { deleteJob }),
  jobAttachment: (jobId: string, file: File) => uploadFile<Attachment>(`${jobPath(jobId)}/attachments`, file),
  // 后续段（C022）：发消息（运行中是插话）、附件、停止
  followupMessage: (jobId: string, text: string, attachments: string[] = [], queue = false) =>
    request<FollowupView>("POST", `/api/jobs/${enc(jobId)}/followup/messages`,
      { text, ...(attachments.length > 0 ? { attachments } : {}), ...(queue ? { queue } : {}) }),
  unqueueFollowup: (jobId: string, index: number) =>
    request<FollowupView>("DELETE", `/api/jobs/${enc(jobId)}/followup/queued/${index}`),
  followupAttachment: (jobId: string, file: File) =>
    uploadFile<Attachment>(`/api/jobs/${enc(jobId)}/followup/attachments`, file),
  stopFollowup: (jobId: string) => request<FollowupView>("POST", `/api/jobs/${enc(jobId)}/followup/stop`),
  // 查官网状态（C026）：单个（工作台）、批量排队 / 进度 / 停止、核准 / 驳回建议、查看间隔（全局 / Project）
  // Subagent 运行（C030）：Session / 工作台交出去的列表（不带步骤），单个带步骤
  sessionSubRuns: (sessionId: string) => request<SubRunView[]>("GET", `/api/sessions/${enc(sessionId)}/subruns`),
  jobSubRuns: (jobId: string) => request<SubRunView[]>("GET", `/api/jobs/${enc(jobId)}/subruns`),
  subRun: (projectId: string, subRunId: string) =>
    request<SubRunView>("GET", `/api/projects/${enc(projectId)}/subruns/${enc(subRunId)}`),
  checkStatus: (jobId: string) => request<FollowupView>("POST", `/api/jobs/${enc(jobId)}/followup/check`),
  statusChecks: () => request<StatusChecks>("GET", "/api/status-checks"),
  startStatusChecks: (jobIds: string[]) => request<StatusChecks>("POST", "/api/status-checks", { jobIds }),
  // 带 jobIds 只停这些（Dashboard 停选中 Project 的，C006-fix 全局 Dashboard）；不带停整批
  // 把你的 Chrome 切到这份要处理的门户页（没开着就新开一页）
  showStatusCheck: (jobId: string) => request<{ url: string }>("POST", `/api/status-checks/${enc(jobId)}/show`),
  stopStatusChecks: (jobIds?: string[]) =>
    request<StatusChecks>("POST", "/api/status-checks/stop", jobIds ? { jobIds } : undefined),
  approveProposals: (jobIds: string[]) => request<ProposalResult>("POST", "/api/status-proposals/approve", { jobIds }),
  rejectProposals: (jobIds: string[]) => request<ProposalResult>("POST", "/api/status-proposals/reject", { jobIds }),
  checkSettings: () => request<{ days: number; defaultDays: number }>("GET", "/api/settings/checks"),
  saveCheckSettings: (days: number) =>
    request<{ days: number; defaultDays: number }>("PUT", "/api/settings/checks", { days }),
  projectCheckDays: (projectId: string) =>
    request<ProjectCheckDays>("GET", `/api/projects/${enc(projectId)}/check-days`),
  saveProjectCheckDays: (projectId: string, days: number | null) =>
    request<ProjectCheckDays>("PUT", `/api/projects/${enc(projectId)}/check-days`, { days }),
  // 没有主人的标签页（只给界面看）；把其中一个交给这个申请：标签页变了或者有主人了时 409
  freeTabs: () => request<{ tabs: BrowserTab[] }>("GET", "/api/browser/tabs"),
  handOverTab: (jobId: string, tab: BrowserTab) =>
    request<BrowserTab>("POST", `${jobPath(jobId)}/tab`, { index: tab.index, url: tab.url }),
  // 报告是 Markdown 文本；还没有报告（404）时返回 null
  report: async (jobId: string) => {
    const response = await fetch(`${jobPath(jobId)}/report`);
    if (response.status === 404) {
      return null;
    }
    if (!response.ok) {
      return parse<never>(response);
    }
    return response.text();
  },
  // 一轮的复盘 Markdown（C014-A，含 frontmatter）
  roundReview: async (jobId: string, seq: number) => {
    const response = await fetch(`/api/jobs/${enc(jobId)}/rounds/${seq}/review`);
    if (!response.ok) {
      return parse<never>(response);
    }
    return response.text();
  },
  // 数据位置（C017 第 3 节）：保存后要重启后端才生效
  appStorage: () => request<AppStorage>("GET", "/api/app/storage"),
  checkAppStorage: (path: string) => request<StorageCheck>("POST", "/api/app/storage/check", { path }),
  saveAppStorage: (path: string) =>
    request<{ saved: boolean; restartRequired: boolean; path: string }>("PUT", "/api/app/storage", { path }),
};

export function errorText(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
