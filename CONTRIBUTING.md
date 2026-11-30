# Contributing to Sources MCP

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

> **Note:** The full Status Table (Table 1, with Reconciliation column) lives in [`README.md`](README.md).

## Setup

Clone the repository and build with the Gradle wrapper (JDK 25 toolchain):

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

[`AGENTS.md`](AGENTS.md) is the project memory for this repository. The design lives in [`design/`](design/README.md): one folder per feature with its stories and decisions, and [`design/invariants.md`](design/invariants.md), the implementation rules (including the numbered invariants #13–32) to follow before changing code. They are intentionally **not duplicated** in this guide — this file points at them to keep a single source of truth.

## Documentation

The documentation site is built with mkdocs-material + mike (`python -m mkdocs build --strict` must pass with zero warnings). After changing tool descriptions or structure in Kotlin source, run `./gradlew :updateToolsList` to regenerate the per-tool pages `docs/tools/<name>.md` from the tools the server registers. `:verifyToolsList`, wired into `check`, fails when a page drifts or when `mkdocs.yml` has no nav line for a served tool. A new tool's nav line is added by hand, and a removed tool's page is deleted by hand.

Documentation uses plain-markdown conventions: `H1 -> H2 -> H3` headings, `---` rules, heavy inline code for contracts, parameters and paths, blockquote callouts (`> **Note:**`), raw ` ```mermaid ` blocks only for diagrammable flows, and no auto-TOC.

## License

By contributing, you agree your contributions are licensed under the Apache License, Version 2.0 — see [`LICENSE`](LICENSE).
