# Sources MCP

> **Bootstrapping — 0.0.1-SNAPSHOT — No backward compatibility.**

| Capability | Status | Evidence | Reconciliation |
|---|---|---|---|
| Tool Metadata (`AGENTS.md:15`) | Operational | ToolRegistry.kt + UpdateTools.kt deterministic render/verify/write, docs/tools/{sync_dependencies,check_dependencies,read_dependency_sources}.md, mkdocs.yml explicit nav, AGENTS.md:15 wording | No stale marker; Operational reflects current state |
| MCP Server (`AGENTS.md:22`) | Operational | `roadmap.md:31` Phase 1 COMPLETE; `openspec/specs/mcp-server-bootstrap/spec.md:9` stdio transport; `roadmap.md:168` integration test robustness COMPLETE; `SourcesMcpServerKt` + tool registration | Reconciles stale `AGENTS.md:22 [todo]`; canonical evidence governs |
| Skills (`AGENTS.md:23`) | Evolving | `src/main/skills/read-dependency-sources/SKILL.md` exists and describes the coordinated three-tool workflow (`read_dependency_sources`, `check_dependencies`, `sync_dependencies`); only one skill artifact exists; per-skill/per-tool reference pages deferred to Phase 5 item 5; `build.gradle.kts:52` typo `src/mainskills` | Accurate framing: one skill artifact; describes three-tool workflow |
| CAS (`AGENTS.md:24`) | Evolving | `DependencySourcesDownloader.kt:115,146` atomic moves; `getCasKey`/`getNormalizedCasKey` (`norm-v1-<rawCasKey>`); `openspec/specs/source-downloading/spec.md`; `openspec/specs/cas-garbage-collection/spec.md`; `NORMALIZATION.md:83-84,96`; `roadmap.md:58,96` Phase 2a/2b COMPLETE; `roadmap.md:151` CAS cleanup COMPLETE | Sources half implemented; indices half deferred (Virtual Searching); overall Evolving |
| Session View (`AGENTS.md:25`) | Operational | `roadmap.md:126` `read_sources` COMPLETE; `roadmap.md:132` scope-aware `check_dependencies` COMPLETE; `SourcesViewService.kt` `sessionId`/`viewsDir`/`manifest.json`/junctions; `viewCache` keyed by `(projectRoot, scopes)` | — |
| Immutable CAS Model (`AGENTS.md:34`) | Evolving | `DependencySourcesDownloader.kt:115,146` immutable generational commit; `NORMALIZATION.md:96`; `openspec/specs/source-downloading/spec.md` atomic extraction; `AGENTS.md:34` [todo] framing | Sources immutability done; generational-index framing unverifiable; Evolving |
| Virtual Searching (`AGENTS.md:35`) | DEFERRED | `roadmap.md:129-130` `search_sources` DEFERRED "search remains agent-side"; `SKILL.md:16` "Search/index is unavailable"; `ReadSourcesTools.kt:31-32`; zero `MultiReader` usage in `src` | Correctly DEFERRED |
| Isolated State (`AGENTS.md:36`) | Evolving | `SourcesViewService.kt` per-sync unique `sessionId`; `viewCache`/`syncMutexes` keyed by `(projectRoot, scopes)`; `roadmap.md:148-149` cache boundedness not COMPLETE (remaining work); Invariants #16,22,23 | Wording "each tool call unique view" overstated; reuse via viewCache; Evolving |
| `search_sources` (`roadmap.md:129-130`) | DEFERRED | `roadmap.md:129-130` DEFERRED rationale "search remains agent-side"; `SKILL.md:16`; `ReadSourcesTools.kt:31-32` | — |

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
- **MCP tools**: `sync_dependencies`, `check_dependencies`, `read_dependency_sources`
- **Transport**: stdio
