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

## What Is This?

This repository contains a Model Context Protocol (MCP) server written in Kotlin, providing access and searching for dependency sources. The server analyzes a project's dependencies, downloads their source artifacts, normalizes them, and materializes an ephemeral "session view" — a directory of junctions/symlinks into an immutable content-addressable store — that an agent searches with its own filesystem tools.

The project is **bootstrapping**: it is not complete, does not do everything the documentation describes, and does not care about backward compatibility. Features marked not built in [`design/`](design/README.md), or Planned or DEFERRED in the table above (such as `search_sources`), are **not** complete; search remains agent-side.

## Coordinates

- **Group**: `dev.rnett.sources-mcp`
- **Project**: `sources-mcp`
- **Version**: `0.0.1-SNAPSHOT`

## Installation Quickstart

Consumers can depend on the Maven coordinates `dev.rnett.sources-mcp:sources-mcp:0.0.1-SNAPSHOT` (published to Maven Central), or build the runnable fat jar yourself:

```
./gradlew shadowJar
```

The shadow jar is produced at `build/libs/sources-mcp-0.0.1-SNAPSHOT.jar`. Then point an MCP client at it with a stdio transport, for example in `mcp.json`:

```json
{
  "mcpServers": {
    "sources-mcp": {
      "command": "java",
      "args": ["-jar", "build/libs/sources-mcp-0.0.1-SNAPSHOT.jar"]
    }
  }
}
```

The server speaks MCP over stdio; there is no HTTP/SSE listener.

## Build & Test

- **Build All**: `./gradlew build`
- **Run Fast Tests**: `./gradlew test`
- **Run All Tests**: `./gradlew test integrationTest`
- **Quality Check**: `./gradlew check`

## Documentation

- [`docs/index.md`](docs/index.md) — documentation site landing page (rendered at https://sources-mcp.rnett.dev)
- [`docs/architecture.md`](docs/architecture.md) — architecture overview
- [`CONTRIBUTING.md`](CONTRIBUTING.md) — contribution guide
- [`docs/skills.md`](docs/skills.md) — agent skills stub
- [`design/README.md`](design/README.md) — the product, its features and its decisions

## License

Apache License, Version 2.0 — see [`LICENSE`](LICENSE).
