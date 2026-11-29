# Sources MCP — Architecture Overview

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

> **Note:** The full Status Table (Table 1, with Reconciliation column) lives in [`README.md`](https://github.com/rnett/sources-mcp/blob/main/README.md).

## 1. Purpose & Bootstrapping Status

`Sources MCP` is an MCP server in Kotlin for dependency sources: it analyzes a project's dependencies, downloads and normalizes their sources into an immutable CAS, and materializes ephemeral session views that agents search with their own filesystem tools. The project is **bootstrapping** (version `0.0.1-SNAPSHOT`): features marked not built in the [design pages](https://github.com/rnett/sources-mcp/blob/main/design/README.md), or Planned or DEFERRED in the table above (e.g., `search_sources`), are **not** complete.

## 2. System Context

The server is an MCP server built with the **MCP Kotlin SDK** running over the configured **stdio transport** (`StdioServerTransport`), with main class `SourcesMcpServerKt`; ORT (OSS Review Toolkit) is used **as a library**, not a CLI. Stdio is the only transport (the "Stdio only" decision in `design/README.md`), and there is **no HTTP/SSE listener**.

## 3. CAS (Content-Addressable Storage)

Immutable global cache for dependency sources and indices, keyed by content hash: raw and normalized entries under `getCasKey` / `getNormalizedCasKey` (`norm-v1-<rawCasKey>`), committed with atomic moves (`DependencySourcesDownloader.kt:115,146`). The **sources half is implemented**; the **indices half is deferred** — Virtual Searching over Lucene `MultiReader` is deferred, and search remains agent-side.

## 4. Session View

Ephemeral, project-level directory under `cache/views/` containing junctions/symlinks into CAS entries plus a `manifest.json`. `SourcesViewService` manages `sessionId`/`viewsDir`, per-sync unique sessions, and in-memory caches (`viewCache`/`syncMutexes`) keyed by `(projectRoot, scopes)`.

## 5. ORT Integration

ORT components (analyzer, downloader, package-manager plugins) are used as libraries. Prefer `gradle-inspector` over the legacy `gradle` package manager, and ALWAYS filter out the `Unmanaged` package manager from `PackageManagerFactory.ALL` to ensure reliable detection of real projects (`design/invariants.md`, ORT).

## 6. Tools & Skills Surface

Four MCP tools are registered (`SourcesMcpServer.kt`): `read_dependency_sources`, `check_dependencies`, `sync_dependencies`, and `show_active_config`. The skill surface is a single artifact, [`src/main/skills/read-dependency-sources/SKILL.md`](https://github.com/rnett/sources-mcp/blob/main/src/main/skills/read-dependency-sources/SKILL.md), coordinating the four-tool workflow. Each tool has a reference page under `docs/tools/`, generated from the served tools by `./gradlew :updateToolsList` and checked by `:verifyToolsList`.

## 7. View Lifecycle & Normalization

The **external view directory** decision (views in `cache/views/{uuid}/sources/` under the working directory, time-based pruning) is recorded in [`design/source-views/`](https://github.com/rnett/sources-mcp/blob/main/design/source-views/README.md). Source normalization follows the 9-step pipeline (extraction & flattening, monorepo isolation, global pruning, ecosystem detection, VCS blacklist, targeted pruning, structural reorganization, KMP cross-artifact deduplication, finalization) described in [`design/normalization/`](https://github.com/rnett/sources-mcp/blob/main/design/normalization/README.md).

## Flow

```mermaid
flowchart TB
    CAS --> SessionView
    SessionView --> ToolCall
```
