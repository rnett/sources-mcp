# Contributing to Sources MCP

> **Bootstrapping — 0.0.1-SNAPSHOT — No backward compatibility.**

| Capability | Status | Evidence |
|---|---|---|
| Tool Metadata | Operational | ToolRegistry.kt + UpdateTools.kt deterministic render/verify/write; docs/tools/{sync_dependencies,check_dependencies,read_dependency_sources}.md; mkdocs.yml explicit nav; AGENTS.md:15 wording |
| MCP Server | Operational | `roadmap.md:31` Phase 1 COMPLETE; stdio transport per `openspec/specs/mcp-server-bootstrap/spec.md:9`; `SourcesMcpServerKt` + tool registration |
| Skills | Evolving | one skill artifact (`src/main/skills/read-dependency-sources/SKILL.md`) describing the three-tool workflow; per-skill/per-tool pages deferred to Phase 5 item 5 |
| CAS | Evolving | `DependencySourcesDownloader.kt:115,146` atomic moves; `norm-v1-<rawCasKey>` keys; `roadmap.md:58,96,151` Phase 2a/2b + CAS cleanup COMPLETE; indices deferred (Virtual Searching) |
| Session View | Operational | `roadmap.md:126,132` `read_sources` + scope-aware `check_dependencies` COMPLETE; `SourcesViewService.kt` `sessionId`/`viewsDir`/`manifest.json`/junctions |
| Immutable CAS Model | Evolving | `DependencySourcesDownloader.kt:115,146` immutable commit; `AGENTS.md:34` [todo] framing; generational-index framing unverifiable |
| Virtual Searching | DEFERRED | `roadmap.md:129-130` `search_sources` DEFERRED "search remains agent-side"; `SKILL.md:16` "Search/index is unavailable" |
| Isolated State | Evolving | `SourcesViewService.kt` per-sync `sessionId`; `viewCache` keyed by `(projectRoot, scopes)`; `roadmap.md:148-149` cache boundedness not COMPLETE |
| `search_sources` | DEFERRED | `roadmap.md:129-130` DEFERRED "search remains agent-side"; `SKILL.md:16`; `ReadSourcesTools.kt:31-32` |

---

> **Note:** The full Status Table (Table 1, with Reconciliation column) lives in [`README.md`](README.md).

## Setup

Clone the repository and build with the Gradle wrapper (JDK 21 toolchain):

```
./gradlew build
```

The main class is `dev.rnett.sources.mcp.SourcesMcpServerKt`; the server runs over stdio.

## Build, Test, and Quality Commands

- **Build All**: `./gradlew build`
- **Run Fast Tests**: `./gradlew test`
- **Run All Tests**: `./gradlew test integrationTest`
- **Quality Check**: `./gradlew check`

Run the full suite (`test integrationTest`) together for any change; integration tests catch issues unit tests cannot.

## Branching

- Work on a feature branch off `main`; keep changes small and focused — one concern per change.
- Stage changes with `git add` for persistence, but do not create commits or push unless explicitly asked.

## Relationship to AGENTS.md

[`AGENTS.md`](AGENTS.md) is the project memory and the normative contract for this repository. The numbered **View Service Invariants #13–32** there are normative for view/CAS/concurrency work: follow them when touching `SourcesViewService`, view lifecycle, CAS, or concurrency code. They are intentionally **not duplicated** in this guide — this file points at them to keep a single source of truth.

## Documentation

The documentation site is built with mkdocs-material + mike (`python -m mkdocs build --strict` must pass with zero warnings). After changing tool descriptions or structure in Kotlin source, run `./gradlew :updateToolsList` (verified by `:verifyToolsList`, wired into `check` via `build.gradle.kts:47-49`) to sync `docs/tools/*.md`.

## License

By contributing, you agree your contributions are licensed under the Apache License, Version 2.0 — see [`LICENSE`](LICENSE).
