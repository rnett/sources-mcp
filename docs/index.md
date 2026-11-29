# Sources MCP

> **Bootstrapping — 0.0.1-SNAPSHOT — No backward compatibility.**

| Capability | Status | Evidence | Reconciliation |
|---|---|---|---|
| Tool Metadata | Operational | `UpdateTools.kt` renders `docs/tools/{check_dependencies,read_dependency_sources,show_active_config,sync_dependencies}.md` from the tools `SourcesMcpServer` registers; `:verifyToolsList` (part of `check`) fails on drift or a missing `mkdocs.yml` nav line; `design/agent-docs/README.md` | `docs/tools/two-tool-workflow.md` stays hand-written |
| MCP Server | Operational | `SourcesMcpServer.kt` registers four tools and serves them over `StdioServerTransport`; `design/README.md` decision "Stdio only" | — |
| Skills | Evolving | one skill artifact, `src/main/skills/read-dependency-sources/SKILL.md`, describing the four-tool workflow; `design/agent-docs/README.md`; `zipSkills` packs it into `skills.zip` | One skill artifact |
| CAS | Evolving | `DependencySourcesDownloader.kt` atomic moves; `getCasKey`/`getNormalizedCasKey` (`norm-v1-<rawCasKey>`); `CasGarbageCollector.kt`; `design/cas/README.md` | Sources half built; no indices (see Virtual Searching) |
| Session View | Operational | `SourcesViewService.kt` `sessionId`/`viewsDir`/`manifest.json`/junctions; `design/source-views/README.md` | — |
| Immutable CAS Model | Evolving | `DependencySourcesDownloader.kt` writes each entry to a temp directory and moves it into place; `design/cas/README.md` "Atomic writes"; `manifest.json` goes through a temp file and an atomic move (`FileUtils.writeTextAtomically`) | Sources are immutable once committed; there is no index to version |
| Virtual Searching | DEFERRED | `design/README.md` "Maybe, one day, search on the server"; `SKILL.md` "Search/index is unavailable"; no `MultiReader` use in `src` | Search stays agent-side |
| Isolated State | Operational | each sync writes a new `cache/views/<uuid>/` (`SourcesViewService.kt`); `viewCache` keyed by `(projectRoot, scopes)` and capped at 100 entries, `syncMutexes` reference-counted (`ViewCacheManager.kt`); invariants #16, #22, #23 and #30 in `design/invariants.md` | Isolation is per sync, not per call: a current view is reused |
| `search_sources` | DEFERRED | `design/README.md` "Maybe, one day, search on the server"; `SKILL.md`; `ReadSourcesTools.kt` | Search stays agent-side |

---

> **Note:** See [`README.md`](https://github.com/rnett/sources-mcp/blob/main/README.md) for the GitHub-rendered version.

This is the documentation site landing page for **Sources MCP**, an MCP server in Kotlin for dependency sources. The site is built with mkdocs-material and deployed with mike; the repository-root `README.md` is the canonical GitHub-rendered document, and this page deliberately duplicates the bootstrapping banner and Status Table so the bootstrapping-truthfulness contract is auditable from either surface.

## Site Pages

- [Agent Skills](skills.md) — skills stub and link to the skill artifact
- [Tools](tools/two-tool-workflow.md) — the dependency-source tool workflow
- [Architecture](architecture.md) — architecture overview

## Quick Facts

- **Version**: `0.0.1-SNAPSHOT`
- **Status**: bootstrapping — no backward compatibility
- **MCP tools**: `read_dependency_sources`, `check_dependencies`, `sync_dependencies`, `show_active_config`
- **Transport**: stdio
