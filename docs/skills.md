# Agent Skills

> **Bootstrapping — 0.0.1-SNAPSHOT — No backward compatibility.**

| Capability | Status | Evidence |
|---|---|---|
| Tool Metadata | Operational | `UpdateTools.kt` renders `docs/tools/{check_dependencies,read_dependency_sources,show_active_config,sync_dependencies}.md` from the served tools; `:verifyToolsList` (part of `check`) fails on drift; `design/agent-docs/README.md` |
| MCP Server | Operational | `SourcesMcpServer.kt` registers four tools and serves them over `StdioServerTransport`; `design/README.md` decision "Stdio only" |
| Skills | Evolving | one skill artifact (`src/main/skills/read-dependency-sources/SKILL.md`) describing the four-tool workflow; `zipSkills` packs it into `skills.zip` |
| CAS | Evolving | `DependencySourcesDownloader.kt` atomic moves; `norm-v1-<rawCasKey>` keys; `CasGarbageCollector.kt`; `design/cas/README.md`; no indices (see Virtual Searching) |
| Session View | Operational | `SourcesViewService.kt` `sessionId`/`viewsDir`/`manifest.json`/junctions; `design/source-views/README.md` |
| Immutable CAS Model | Evolving | `DependencySourcesDownloader.kt` temp-directory-then-move commit; `design/cas/README.md` "Atomic writes"; `manifest.json` written via temp file and atomic move |
| Virtual Searching | DEFERRED | `design/README.md` "Maybe, one day, search on the server"; `SKILL.md` "Search/index is unavailable" |
| Isolated State | Operational | each sync writes a new `cache/views/<uuid>/`; `viewCache` keyed by `(projectRoot, scopes)` and capped at 100 entries (`ViewCacheManager.kt`); invariants #16, #22, #23, #30 in `design/invariants.md` |
| `search_sources` | DEFERRED | `design/README.md` "Maybe, one day, search on the server"; `SKILL.md`; `ReadSourcesTools.kt` |

---

> **Note:** Each tool also has a generated reference page under [Tools](tools/read_dependency_sources.md).

The current skill surface is a single skill artifact, [`src/main/skills/read-dependency-sources/SKILL.md`](https://github.com/rnett/sources-mcp/blob/main/src/main/skills/read-dependency-sources/SKILL.md), which coordinates the four MCP tools (`read_dependency_sources`, `check_dependencies`, `sync_dependencies`, `show_active_config`) into the workflow described on the [two-tool workflow](tools/two-tool-workflow.md) page.

The exhaustive Status Table (Table 1, with Reconciliation column) lives in [`README.md`](https://github.com/rnett/sources-mcp/blob/main/README.md).
