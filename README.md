**Interactive architecture diagrams:** [portfolio.wangyige1221.website/job-apply-agent-details/overview](https://portfolio.wangyige1221.website/job-apply-agent-details/overview/)

# JobApply

**JobApply is a job-search agent that runs on your own machine. It researches openings, matches your resume, fills in applications, and helps you follow up afterwards.** It works in the Chrome you already use, with your existing logins, and stops before the final submit. Chrome is driven through Playwright MCP by default. If you want the model to work from what it sees on the page, turn on **Use Computer Use when applying** under **Settings → General**. Jobs, documents, conversations, and retrospectives stay in a local workspace.

You provide your background and say what you are looking for, fill in missing details when asked, and handle logins and the final submit yourself. Every job gets its own workspace, so everything from choosing a resume to preparing for interviews builds on the same job record.

The interface is available in Chinese (default) and English. Switch under **Settings → General**; the change applies immediately. Text produced by the backend (such as error messages and fill reports), the macOS menu bar and system dialogs, and the Agent's own instructions are still in Chinese.

[Job-search workflow](#job-search-workflow) · [Model-driven tool loop](#model-driven-tool-loop) · [Reusing your background and experience](#reusing-your-background-and-experience) · [Implementation](#implementation) · [Design influences](#design-influences) · [Version history](#version-history) · [Running locally](#running-locally)

## Job-search workflow

JobApply uses **Projects** to organize job-search directions and materials, **Sessions** for research chats and macOS desktop control, and **job workspaces** to handle the application and follow-up for a single job. The sidebar mirrors this structure, so you can move between research chats and open workspaces.

### Research chats build a lead pool

The research Agent searches for jobs that fit your requirements, reads the job descriptions (JDs), checks them against the companies' official career sites, and adds them to the lead pool. It uses your profile and preferences to explain what each job asks for and how well you match, and saves a JD snapshot and research notes for the workspace to use later.

In the macOS app, a Session can also switch to **Desktop control**, where the Agent works in a native window you choose. For example, it can draft an interview-prep checklist in TextEdit, reorder the items, and leave the document unsaved. Click **Stop and take over** to make your own edits. When you click **Continue**, the Agent looks at the current window contents before doing anything else.

### Job workspaces match resumes and fill in applications

In a workspace, the application Agent compares your resumes with the JD, ranks them, and suggests changes. Once you confirm a resume, it fills in the form from Playwright MCP's structured page snapshots by default. With Computer Use on, it works visually through the `computer_use` tool: `overview` shows the whole page, `scroll_to` jumps to a section, and `batch` runs a series of clicks and inputs within one screen, then waits for the page to settle and captures it for checking. File uploads go through `browser_file_upload`, and Class C `{KEY}` values go through `browser_type`. The workspace maintains a fill report based on values read back from the page. Applications run independently of one another.

Resume selection happens in the workspace because a match only makes sense for a specific job: one Session can turn up many jobs, each calling for different experience and a different resume version. While materials are being prepared, the workspace holds off on opening the job page and creates a tab only when browser work is needed. The resume you choose joins the file list for that run right away and can be uploaded in the next tool call.

### Follow-up chats track assessments, interviews, and retrospectives

After you tell JobApply that you have submitted, it opens a separate follow-up chat in the same workspace. The chat carries over the job and resume details and records online assessments, interview rounds, and retrospectives. The follow-up Agent collects questions and lessons into a question bank and company notes, while the application history stays in the workspace for reference.

![JobApply progress view mockup](docs/images/dashboard-demo.png)

*An early interface prototype with fictional data. See also the [application table mockup](docs/images/applications-demo.png).*

## Model-driven tool loop

Career sites differ in page structure, controls, and the points where a person has to step in. JobApply lets the model choose the next action from the page and tool results, while a Java harness assembles messages, runs tools, saves state, and schedules tasks. Spring AI provides the model and tool protocols; the project's own `AgentLoopEngine` and `BaseAgent` control each model call.

```mermaid
flowchart LR
    input["User request and runtime additions"] --> context["Materials, Skills index, conversation, current state"]
    context --> model["Model picks the next step"]
    model --> tools["Run tool calls"]
    tools --> result["Return receipts and new observations"]
    result --> context
    model --> reply["Reply to the user"]
    tools --> handoff["ask_user / finish: save and hand back to the user"]
```

On each turn, `AgentLoopEngine` calls the model, runs the requested tools in order, and feeds the results into the next turn. `AgentLauncher` is the single place where research, desktop control, application, follow-up, and subtasks are assembled. External Modes (`session`, `apply`, `followup`, plus `web-research`, `reflect`, `portal-check`, `resume-match`, and `interview-prep`; desktop control is mounted into `session` through `DesktopPlugin`) use frontmatter to declare their tools, plugins, and whether they need a job. Their templates supply opening messages, compaction prompts, and the task text for status checks. `SubagentExecutor` isolates one-way subtasks with a depth limit. Browser errors come back as tool results so the model can adjust.

`PluginChain` attaches shared behavior to hooks such as context, response, and ending. `UsagePlugin` records tokens and cache hits for each call. `CompactionPlugin` creates a summary anchor when the context reaches a set threshold (80% of the window by default) or the model reports that the input is too long; the original conversation is kept in full. `EndingPlugin` handles the closing message when a run hits the tool limit, is stopped by the user, or ends normally. Model output is streamed, so text and thinking appear as they are generated; the message is saved and its tools run once it is complete.

The model calls `ask_user` to request missing information and `finish` to end a filling run and generate a report. The harness saves the conversation and tool results, then picks up from there when you reply. If you send a message during a run, **Interject** adds it before the next model call, while **Queue** holds it until the current run ends. When desktop control is paused, queued messages are kept until you choose to continue.

Code: [AgentLoopEngine](backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java), [ModelCaller](backend/src/main/java/jobapply/harness/runtime/ModelCaller.java), [AgentLauncher](backend/src/main/java/jobapply/agents/AgentLauncher.java), [BaseAgent](backend/src/main/java/jobapply/agents/BaseAgent.java), [PluginChain](backend/src/main/java/jobapply/harness/plugins/PluginChain.java), [CompactionPlugin](backend/src/main/java/jobapply/harness/plugins/CompactionPlugin.java), [EndingPlugin](backend/src/main/java/jobapply/harness/plugins/EndingPlugin.java), [built-in Modes](backend/src/main/resources/modes).

### Application state links the plan, filled fields, and report

Long forms need a running record of which fields are filled, which have been checked, and which still need information. JobApply keeps the current phase, plan, field list, and decisions in a single `ApplicationState` and appends its latest version to the end of every model request.

The model uses `update_state` to organize fields and plan its next steps, and the harness updates field status from fill and read-back results. The workspace sidebar and the fill report read the same state, so the model's to-do list matches the progress you see. Finished sections are condensed in the context; unfinished fields keep their values, sources, and reasons for being pending.

Code: [ApplicationState](backend/src/main/java/jobapply/domain/ApplicationState.java), [StateView](backend/src/main/java/jobapply/harness/context/StateView.java).

### Messages and page feedback are organized by turn

`Conversation` converts the internal conversation into Spring AI messages and pairs tool requests with results by call ID. Old page snapshots are reduced to a record of the action taken. Window and page images are sent only with the next model request. If a call is interrupted, JobApply adds a note that its outcome is unknown and observes the page again on resuming, which avoids entering things twice.

Stable role and operating instructions go in the system prompt. Your materials, uploaded file IDs, the Skills index, and site experience go in the task context. Spring AI sends tool names, parameter schemas, and descriptions with each request. For OpenAI-compatible protocols that need reasoning content passed back, `Conversation` keeps the reasoning metadata since the latest user message, so reasoning can continue across tool calls.

Code: [Conversation](backend/src/main/java/jobapply/harness/context/Conversation.java), [FillContext](backend/src/main/java/jobapply/harness/context/FillContext.java), [ModelFactory](backend/src/main/java/jobapply/config/ModelFactory.java).

### Skills load control-specific instructions on demand

JobApply lists each Skill's name and purpose in the context, and the model loads the full text it needs with `read_skill`. Skills describe how to handle application forms, cascading selects, date controls, repeated entries, file uploads, and similar tasks. Browser tools carry out the actions and return available options, read-back values, and the reason anything was left unfinished.

This keeps control-specific knowledge out of the main prompt: the prompt covers the task and how to make decisions, and Skills cover specific techniques. Skills are organized by page feature (custom dropdowns, wheel date pickers, read-only cascaders, repeatable entries, multi-step wizards, login handoff, application quotas, page loading, and so on), not by company or applicant tracking system. Control scripts live in `resources/browser/*.js`. Control helper tools return a status code, brief facts, and the original option text, and point to the relevant Skill. With `remember`, the model can update memory or replace a section of a Skill, so what it learns in one application is available to later ones.

You can also import standard external `SKILL.md` packages in Settings (a folder or zip, including `references/`), and enable, disable, or delete each Skill. Scripts in a Skill's `scripts/` folder run through `run_skill_script`, which only runs scripts inside the folders of enabled Skills. The subprocess environment is built from empty and contains no keys, and runs are subject to a timeout and output truncation.

Code: [SkillCatalog](backend/src/main/java/jobapply/harness/context/SkillCatalog.java), [SkillLibrary](backend/src/main/java/jobapply/harness/context/SkillLibrary.java), [SkillScriptRunner](backend/src/main/java/jobapply/tools/SkillScriptRunner.java), [built-in Skills](backend/src/main/resources/playbook/skills), [MemoryWriter](backend/src/main/java/jobapply/memory/MemoryWriter.java).

## Reusing your background and experience

### Layered materials keep facts tied to their sources

JobApply organizes your materials into four layers: sources, evidence, facts, and profile. Sources hold the original files and their registration details, evidence links achievements to what supports them, facts record experience and projects, and the profile summarizes skills and job-search direction. Summaries and source references keep the context of each experience, so details can be read when needed.

`ProfileResolver` resolves facts in this order: answers given in this run → current Project → parent Project → base materials. The same underlying experience can serve different job-search directions, with the current Project's overrides deciding how it is presented.

Site-specific know-how, company memory, and general lessons are stored separately. Applications read the current company's memory and the general lessons, research reads the general lessons, and Skills provide reusable techniques.

Code: [ProfileResolver](backend/src/main/java/jobapply/memory/ProfileResolver.java), [MemoryWriter](backend/src/main/java/jobapply/memory/MemoryWriter.java).

### Local RAG searches experience across jobs

The model uses `search_experience` to find past application answers, interview questions, and retrospectives, along with their sources, for new applications and interview prep. JobApply generates embeddings with a local ONNX model and stores the index in `SimpleVectorStore`. Markdown files keep the full records and what they belong to, so every search result can be traced back to its original text.

Code: [ExperienceIndex](backend/src/main/java/jobapply/memory/ExperienceIndex.java), [ExperienceSources](backend/src/main/java/jobapply/memory/ExperienceSources.java).

## Implementation

```mermaid
flowchart TB
    ui["React workspace"] <-->|REST / SSE| api["Spring Boot"]
    api --> runners["Research, desktop control, application, and follow-up tasks"]
    runners --> loop["Shared BaseAgent / AgentLoopEngine"]
    loop <--> model["Spring AI · model protocols"]
    loop --> tools["Materials, Skills, job, and retrospective tools"]
    loop --> browser{"Use Computer Use when applying?"}
    browser -->|Off · default| mcp["Playwright MCP"]
    browser -->|On| cdp["Direct CDP over Java WebSocket"]
    loop --> desktop["desktop · Swift controls native macOS windows"]
    mcp <--> chrome["Your Chrome · shared logins, separate tabs"]
    cdp <--> chrome
    tools <--> files[("Local materials and run records")]
    loop --> rag["Experience search · ONNX + SimpleVectorStore"]
    rag <--> files
    runners --> files
```

### Applications share Chrome logins and are scheduled as tasks

**Settings → General → Use Computer Use when applying** decides how every Chrome task connects. The installer includes both drivers, and only one is used at a time. Jobs share your login state and can be filled in parallel.

| Setting | Chrome connection | Job workspace |
| --- | --- | --- |
| Off (default) | Playwright MCP | Uses structured snapshots, control references, and form tools; the model receives no browser screenshots |
| Turned on manually | Java connects directly to Chrome CDP over WebSocket | Vision-only path: the model acts and checks through `computer_use` (`overview` of the whole page, `scroll_to` vertical jumps, `batch` actions, and single mouse or keyboard steps). Only `browser_file_upload` and `browser_type`, limited to Class C `{KEY}` values, are kept alongside it. Playwright is neither started nor called |

#### Measured efficiency: Playwright MCP vs Chrome Computer Use

These figures come from redacted application logs on one machine (`runs/*.json`, `base64_hits = 0`). After Chrome Computer Use gained the **`overview` of the whole page, `scroll_to` jumps, `batch` actions, and a `512k` context window**, model turns and token use dropped well below both the first single-step visual version and Playwright MCP:

| Approach and scope | Model turns | Tool calls | Tokens | Context / compaction | End-to-end time |
| --- | ---: | ---: | ---: | --- | --- |
| Playwright MCP (median of `n=23` past complete form fills) | 56 | 63 | 2.56M | Default window | — |
| Playwright MCP (single run on the same Moka site) | 33 | 40 | 1.24M | Default window | — |
| Computer Use, first version (Moka, 10+ cards from scratch, single-step + 128k) | 394 | 398 | 27.22M | 128k / 1 compaction | ~25 min |
| **Computer Use, optimized (Moka, compare + fix + save and read back, 512k)** | **21** | **25** | **0.77M** | **46k / 512k (0 compactions)** | **~5 min** |

- **Efficiency:** Compared with the Playwright median, turns fell by **62.5%**, tool calls by **60.3%**, and tokens by **69.8%** (about 37% compared with Playwright on the same Moka site). Compared with the first Computer Use version, `overview`, `scroll_to`, and `batch` removed much of the blind scrolling and idle `observe` calls, cutting time from **~25 minutes to ~5 minutes** and tokens from **27.22M to 0.77M**.
- **Footprint and privacy:** Screenshots exist only in memory and travel with the request for that turn; no Base64 is written to disk. The log for the optimized run is only **114 KB** (914 KB for the 394-turn first version), and the backend JVM (`-Xmx384m`) stays at around 600 MB of resident memory.

> **How to read these numbers:** The Playwright baseline uses 23 complete form fills out of 42 past runs on this machine (covering Moka, Dewu, Feishu, Xiaohongshu, Bilibili, NetEase, Nowcoder, and others). The first Computer Use run filled 10+ cards of a blank resume from scratch. The optimized run compared an existing page with the source data, made targeted fixes, then reloaded and read the values back. These are different tasks; a like-for-like comparison on a new, blank site is still to come.

**Before switching drivers, stop any running application or wait for it to finish.** You also can't switch while a browser call is still in progress. After a successful switch, JobApply saves the setting, closes the old connection, and clears its tab bindings; the pages in Chrome stay open. To continue a partly filled form, open **Hand a tab to the Agent** in the workspace and select that page again. If the connection fails, JobApply shows the reason and does not switch drivers on its own.

With either driver, research, follow-up, and status checks are read-only and don't use visual control. With Computer Use on, a workspace identifies its tab by `targetId` and uses the CDP `sessionId` to capture that page and send input, so changing the foreground tab doesn't change where input goes. **Desktop control** in Sessions is independent of this setting. The macOS shell controls the foreground mouse and keyboard, and only one desktop task can run at a time.

Applications, Sessions, and batch status checks each use a `RunTable` to manage running tasks, with the same handling of total concurrency, per-site limits, queuing, and cleanup. When one site's slots are full, tasks for other sites can still move forward, and discarding a running job frees its slot immediately.

Batch status checks push each job's progress over SSE. If a career site needs a login or can't be read, the interface keeps a link so you can open the page in your own Chrome, log in, and recheck that job.

Code: [driver setting API](backend/src/main/java/jobapply/api/ComputerUseSettingsController.java), [task scheduling](backend/src/main/java/jobapply/workflow/RunTable.java), [job threads](backend/src/main/java/jobapply/workflow/JobThreadService.java), [driver switching](backend/src/main/java/jobapply/tools/BrowserSession.java), [Playwright session](backend/src/main/java/jobapply/tools/PlaywrightSession.java), [CDP connection](backend/src/main/java/jobapply/tools/CdpConnection.java), [native window bridge](appbuild/macos/JobApply/DesktopBridge.swift).

### Local files store conversations, and an event stream updates the interface

JobApply stores materials and job records as Markdown and YAML; run state, conversations, compaction checkpoints, usage, and events as JSON / JSONL; and exports the application tracker as CSV. The tracker and labels are generated asynchronously, debounced, and outside the lock. When the storage format changes, `StorageMigration` runs an idempotent migration at startup after backing up the originals to `storage/.migrations/`. Background tasks run whether or not a page is subscribed. `RuntimeEvents` pushes messages and tool progress over SSE and uses event sequence numbers to resend what was missed after a brief disconnect. If the buffer has expired, the frontend reloads the saved state.

Coordinate, keyboard, and form actions are all subject to the final-submit restriction; see [SubmitGuard](backend/src/main/java/jobapply/harness/policies/SubmitGuard.java) and [SubmitWords](backend/src/main/java/jobapply/harness/policies/SubmitWords.java). [FieldClassGuard](backend/src/main/java/jobapply/harness/policies/FieldClassGuard.java) and [SnapshotRedactor](backend/src/main/java/jobapply/harness/policies/SnapshotRedactor.java) protect Class C fields, the most sensitive personal data. The model only uses `{KEY}` placeholders; local form tools look up the real value in `personal.env` at the moment they write to the matching control.

When you use visual applications in Chrome or desktop control in a Session, the main model you selected receives images of the target tab or window after a local privacy check. If sensitive areas can't be masked reliably, the system returns only the usable part of the image or structural information, and asks you to take over if necessary. Images are not stored in conversations, events, logs, or reports. Search services receive only what a search request needs, and embeddings are computed locally.

| Area | Technology |
| --- | --- |
| Backend and model access | Java 25, Spring Boot 4.1.1, Spring AI 2.0.1; OpenAI-compatible and Anthropic protocols |
| Chrome control | Playwright MCP 0.0.83 by default; Java 25 WebSocket connection to Chrome CDP with Computer Use on |
| Native app control | The macOS app controls selected windows through its Swift shell |
| Frontend | React 19.3.1, TypeScript 7.0.2, Vite 8.3.4 |
| Document parsing | Apache Tika 4.1.0 |
| Experience search | ONNX Runtime, multilingual-e5-small, SimpleVectorStore |
| Desktop packaging | macOS: Swift / WKWebView; Linux / Windows: jpackage build scripts |

Dependencies are defined in [backend/pom.xml](backend/pom.xml) and [frontend/package.json](frontend/package.json).

The [online architecture diagrams](https://portfolio.wangyige1221.website/job-apply-agent-details/overview/) have six interactive pages: overview, backend layers, Agent runtime, end-to-end flow, state and data, and issues and open disagreements.

## Design influences

**OpenMAIC: user handoff and event resumption.** JobApply's `ask_user` is modeled on the `cue_user` mechanism in OpenMAIC's classroom director: it ends the current run, asks for more information, and continues the conversation after a reply. JobApply also borrows OpenMAIC's separation of runs from SSE readers and its replay of events by sequence number, using local files for state and an in-memory buffer for live events.

Source: [director loop](https://github.com/THU-MAIC/OpenMAIC/blob/dff201b49857918885cc5ebadb4a8af254b6ae9d/lib/chat/pi/director-loop.ts). In JobApply: [AgentLoopEngine](backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java), [RuntimeEvents](backend/src/main/java/jobapply/workflow/RuntimeEvents.java).

**Deep Agents: a shared loop and on-demand loading.** Following the way Deep Agents assembles different agents through `create_agent`, JobApply runs different tasks on one `BaseAgent` and `AgentLoopEngine`, combined with `PluginChain` and external `Mode` files. It also borrows on-demand Skill loading, filling in results for interrupted tool calls, and subtask reporting.

Sources: [agent assembly](https://github.com/langchain-ai/deepagents/blob/3e7d5faa9d275beb3d54f11266aac3c60e3d50b9/libs/deepagents/deepagents/graph.py), [tool result patching](https://github.com/langchain-ai/deepagents/blob/3e7d5faa9d275beb3d54f11266aac3c60e3d50b9/libs/deepagents/deepagents/middleware/patch_tool_calls.py). In JobApply: [AgentLoopEngine](backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java), [Conversation](backend/src/main/java/jobapply/harness/context/Conversation.java), [JobThreadService](backend/src/main/java/jobapply/workflow/JobThreadService.java).

**Hermes: memory updates and interjecting during a run.** JobApply's external `Mode` files (such as `apply.md`) follow Hermes's sectioned prompts, and a lightweight loop drives tool execution. `MemoryWriter` implements add / replace / remove memory updates and Skill section replacement. JobApply also draws on Hermes's `_pending_steer` and OpenMAIC's `agent.steer`, using an inbox to add user messages before the next model call.

Sources: [main loop and steer](https://github.com/NousResearch/hermes-agent/blob/e5dad4ac57ad11d39fe18b1ac895c0e0ae5b6494/run_agent.py), [memory tool](https://github.com/NousResearch/hermes-agent/blob/e5dad4ac57ad11d39fe18b1ac895c0e0ae5b6494/tools/memory_tool.py). In JobApply: [apply.md](backend/src/main/resources/modes/apply.md), [RunControl](backend/src/main/java/jobapply/harness/runtime/RunControl.java), [MemoryWriter](backend/src/main/java/jobapply/memory/MemoryWriter.java).

**[SillyTavern](https://github.com/SillyTavern/SillyTavern): inspiration for layered materials.** Studying SillyTavern gave the author the idea of putting summaries on top, source material underneath, and expanding references only when needed. JobApply applies it to your background: the profile gives the summary, facts and evidence keep the details, and source records point to the original files. The influence is on how materials are organized; see [ProfileResolver](backend/src/main/java/jobapply/memory/ProfileResolver.java) and [SourceInventory](backend/src/main/java/jobapply/memory/SourceInventory.java) for the implementation.

## Version history

The linked plans and design documents are in Chinese.

**v1.0.0 baseline:** C030 consolidated several loops into one `AgentLoopEngine` + `BaseAgent` + `PluginChain` + `ToolRegistry`, added overrides and hot reloading for external `Mode` files in `storage/modes/`, and introduced `SubagentExecutor`. C031 delivered the Claude / Notion-style interface. See [agent_runtime.md](docs/system-design/agent_runtime.md) and the [archive index](docs/dev-plans/archive/INDEX.md).

**P-002 Runtime experience and extensions** ([plan](docs/dev-plans/P-002-RuntimeUxPhase2.md))

- A Usage panel in Settings shows tokens, cache hit rate, a calendar heatmap, and model breakdown for all time, 30 days, or 7 days.
- Model output is streamed (OpenAI-compatible, Anthropic, and ChatGPT Responses), and stopping cancels it immediately.
- Sessions and application workspaces compact automatically at 80% context use by default, with a collapsible divider marking the point in the chat.
- External Skills can be imported, enabled, and disabled, and `run_skill_script` runs without access to keys.

**P-003 Architecture cleanup** ([plan](docs/dev-plans/P-003-PluginSkillRefactor.md))

- `AgentLauncher` assembles every entry point, task-specific text moved into Mode templates, and ending logic merged into `EndingPlugin`.
- Control scripts became separate JS resources that return structured read-back results, and the built-in Skills grew to 16, organized by page feature.
- `RunTable` consolidated run state and scheduling. Batch status checks moved to SSE and can recheck jobs that need a login.
- Duplicate storage fields were removed, `Job.extra` became strongly typed, and `StorageMigration` migrates existing data automatically. The frontend workspace and styles were split by area.

**P-004 Settings, usage, and search** ([accepted, 5/5](docs/dev-plans/archive/P-004-handoff.md))

- Settings open in a floating window, and hovering over the usage heatmap or overview cards shows details.
- Sessions and application workspaces show context use. The panel breaks down estimated tokens by category and lets you change the global auto-compact threshold.
- During a run you can choose **Interject** or **Queue**, and set the default under **Settings → General**.
- **Settings → Web Search** lets you choose automatic selection, a specific search provider, or no search. Job research uses `web_search` and `web_fetch` first, and turns to Chrome for checking official sites, logins, page interaction, or failed reads.

**P-005 Local Computer Use** ([plan](docs/dev-plans/P-005-LocalComputerUse.md) · [test record](docs/dev-plans/P-005-handoff.md)); all tasks completed

- Chrome uses a vision-only path. Java 25 connects over WebSocket to the CDP of your everyday Chrome and provides an `overview` of the whole page, `scroll_to` vertical jumps, `batch` actions, and a stable capture after each action. Conflicting DOM form tools were removed, while uploads by file ID and the Class C `{KEY}` channel remain. It has been tested on a real application (21 turns / 0.77M tokens / ~5 minutes after optimization, with a 114 KB log and `base64_hits = 0`).
- On macOS, `DesktopPlugin` mounts desktop control into the shared `session` Mode, which keeps its resume, search, and memory abilities. The Agent's own clicks are no longer mistaken for the user taking over.
- The same installer can switch between this and Playwright MCP, one at a time. Switching during a run is rejected with a 409.

**P-006 Visual perception and operation experience, part 1** ([plan](docs/dev-plans/P-006-ComputerUseVisualRagAndVideo.md) · [handoff notes](docs/dev-plans/P-006-handoff.md)); code complete, awaiting acceptance on real career sites

- Action receipts are separate from screenshots, so progress is still reported when a dialog or file picker blocks the page. `run-log.jsonl` records timing for each stage of an action.
- Instead of a fixed wait, JobApply samples frames in memory until the page settles. If the target area has shifted or the user has stepped in, it skips the outdated action and returns `stale_context` with a new image.
- The model is told when an action has no visible effect and warned when the page keeps cycling between the same states. Thresholds can be tuned in `storage/settings/computer-use.yaml` without a restart.
- Cases where the Agent got stuck and recovered are distilled into redacted experience cards, which are offered when it opens a similar page or gets stuck again.
- Part 2, video and multimodal understanding, has not started.

**P-007 Interface language and sidebar, part 1** ([plan](docs/dev-plans/P-007-LanguageAndSidebarFixes.md) · [handoff notes](docs/dev-plans/P-007-handoff.md)); accepted

- The interface switches between Chinese and English without a reload, and drafts are kept.
- Each Project in the sidebar shows its 5 latest Sessions at first, with **Show more** / **Show less**. The Project list scrolls on its own with a clearer scrollbar.

Two rules have not changed: the user always makes the final submission, and Class C fields appear in the model's context only as `{KEY}` placeholders. See [dev-tree.md](dev-tree.md) for task status.

## Running locally

To run from source, you need JDK 25, Maven, a Node.js version compatible with the project's Vite version, npm, and Chrome with remote debugging enabled. In development, the default driver starts Playwright MCP through `npx` when needed; the desktop installers include their runtime dependencies.

```bash
# Terminal 1: run from the repository root
# macOS with Homebrew: select JDK 25 explicitly in non-interactive shells
export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home
cd backend
mvn -B -DskipTests package
java -jar target/jobapply-0.0.1-SNAPSHOT.jar
```

```bash
# Terminal 2: run from the repository root
cd frontend
npm ci
npm run dev
# Open http://127.0.0.1:5173
```

First-time setup (to use the English labels below, first choose **English** at the top of the **通用** (General) tab in Settings):

1. Under **Settings → Models**, add a provider and assign the main and auxiliary models. The main model must support tool calls; visual applications in Chrome and macOS desktop control also need image input. Check usage and cache hit rate under **Settings → Usage**, and manage external Skills under **Settings → Models → Runs**.
2. Upload your resume on the **Profile & resume** page, then organize and confirm your facts and profile. Create Projects as needed.
3. In your everyday Chrome, open `chrome://inspect/#remote-debugging`, enable remote debugging, and allow access when prompted. For visual applications, turn on **Use Computer Use when applying** under **Settings → General**.
4. Create a Session and describe what you are looking for. Choose a job to open its workspace, confirm the resume, and start filling. If you already have an application form open and logged in, you can hand that tab to the Agent from the workspace. Logins, CAPTCHAs, and the final submit are always yours to complete.

The backend listens on `127.0.0.1:8080` by default and receives requests through the frontend dev server's `/api` proxy. You can choose the data folder in Settings; if none is set, the commands above use `storage/` in the repository root.

Desktop builds start from [appbuild/](appbuild/README.md) and are written to `releases/`. The macOS app hosts the workspace in WKWebView. The Linux and Windows scripts package the runtime with jpackage and open the workspace in the default browser.

**To control native macOS apps, start JobApply from the app.** Choose **Desktop control** in a Session, then grant JobApply the Accessibility and Screen Recording permissions when macOS asks. Window capture requires macOS 14 or later. Chrome applications run in job workspaces and are separate from **Desktop control** in Sessions.
