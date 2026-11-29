# Dev Tree
<!-- devtree:1 -->
<!-- docs: designs=docs/system-design plans=docs/dev-plans -->
<!-- devtree:config: {"protectedBranches":["main","master"],"branchPattern":"feat/<topic>","language":"zh","bridgeClaudeMd":true} -->

## P-001 [Archived] v1.0.0 基线（C000–C031）
Design: [base](docs/system-design/base.md) | [architecture](docs/system-design/architecture.md) | [agent_runtime](docs/system-design/agent_runtime.md) | [workflow](docs/system-design/workflow.md) | [memory](docs/system-design/memory.md) | [tracking](docs/system-design/tracking.md) | [ui](docs/system-design/ui.md) | [archive-index](docs/dev-plans/archive/INDEX.md)
ContextDoc: [harness](backend/src/main/java/jobapply/harness/CONTEXT.md) | [agents](backend/src/main/java/jobapply/agents/CONTEXT.md) | [workflow](backend/src/main/java/jobapply/workflow/CONTEXT.md) | [tools](backend/src/main/java/jobapply/tools/CONTEXT.md) | [frontend](frontend/src/CONTEXT.md) | [appbuild](appbuild/CONTEXT.md)

### Archived Baseline

- [x] **v1.0.0 全部历史计划（C000–C031）已完成并冻结归档** <!-- id: P001-T01 -->
  Context: 只读历史基线，禁止向本 Plan 追加任何新任务；新功能/重构从 P-002 起独立建 Plan。
  Code: docs/dev-plans/archive/INDEX.md
  Verify: v1.0.0 已发布，全部 62 份 C000–C031 历史计划归档至 docs/dev-plans/archive/。