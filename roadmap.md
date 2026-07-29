# Sources MCP — Roadmap

> **Version**: 0.0.1-SNAPSHOT (bootstrapping phase — no backward compatibility)
>
> This roadmap identifies the remaining work to complete a v1 of the sources-mcp MCP server,
> organized into phases.
>
> **Status**: ✓ Phase 0 complete
>

---

## Phase 0: Fix Critical Review Findings (Round 3)

**Before any new work, fix the 47 remaining actionable issues from review round #3.**

| Priority | Items | Effort |
|----------|-------|--------|
| **Critical** (1) | Integration test compilation failure — `cacheService` removed from `SourcesViewService` constructor but 4 test call sites still pass it | 5 min |
| **Logic/Correctness** (5) | `forceRedownload = true` silently ignored (regression); wrong cache eviction for `REDOWNLOAD_SOURCES`; `check()` ignores scope filtering; failed downloads produce partial views with matching `depHash`; `CancellationException` swallowed | 2-3 hours |
| **Spec/Doc Updates** (10) | Update design docs and specs to match actual implementation — fix `casKey` format, `SyncMode` signature, scope suffix-matching documentation, error-handling scenarios, lifecycle diagram alignment | 1-2 hours |
| **Tech Debt** (26) | Duplicate `findManagedFiles` calls, unbounded mutex registry, missing `runBlocking` guards, unbounded coroutine objects, subprocess timeouts, vendored MCP SDK files, error messages exposing absolute paths, missing concurrency/deserialization tests, etc. | 4-6 hours |
| **Invariants** (14) | Add proposed invariants #18–#32 to `AGENTS.md` covering subprocess timeout, cancellation propagation, cache boundedness, etc. | 30 min |

**Total**: ~8-12 hours (47 findings)

---

## Phase 1: Bootstrap the MCP Server

The `SyncCheckTools` class that registers `sync_dependencies` and `check_dependencies` MCP tools
exists, but the server bootstrap wiring to actually start and serve them isn't complete.

### Items

1. **Wire server bootstrap** — Ensure `SourcesMcpServer.start()` fully initializes all components,
   registers tools via `SyncCheckTools.registerAll(server)`, and starts listening on the configured
   transport (stdio/stdout).

2. **Wire cleanup scheduler** — The `ViewCleanupService` background coroutine (startup scan +
   60min interval pruning of views older than 24h) is implemented but its scheduling isn't triggered.
   Task 1.3 from view-directory-management.

3. **Graceful shutdown** — Add `server.close()` + shutdown hook to cleanly release resources
   (Finding #16 from review 3).

4. **Add MCP protocol-level integration test** — Invoke `sync_dependencies` and `check_dependencies`
   through the MCP protocol to verify end-to-end wiring (Finding #23 / Invariant #13).

**Prerequisites**: Phase 0 (critical/logic fixes first)

---

## Phase 2a: Normalization Pipeline

The `NormalizationService` exists as a no-op placeholder. The 8-step normalization pipeline
(steps 1-7, 9) from `NORMALIZATION.md` needs implementation. Step 8 (KMP cross-artifact
deduplication) is deferred to Phase 2b.

### Scope (from NORMALIZATION.md, excluding deferred step 8)

1. **Global exclusion rules** — Strip `.git/`, `.idea/`, CI/CD files, compiled bytecode, minified
   JS, sourcemaps, media, `node_modules/`, coverage reports.

2. **VCS extraneous file blacklist** — Aggressively prune documentation, examples, test fixtures,
   scripts, design assets, lockfiles from repository-sourced packages.

3. **Original source preference** — Keep `.ts` over transpiled `.js`; keep `src/` over `dist/`.

4. **Ecosystem-specific rules**:
   - **NPM**: Strip `package/` top-level dir; exclude `dist/`/`lib/` when `src/` or `tsconfig.json` present; monorepo isolation.
   - **Python**: Strip `<pkg>-<ver>/` prefix for sdists; filter `*.egg-info`, `*.dist-info/`.
   - **JVM (Maven/Gradle)**: Hoist `src/main/java`, `src/main/kotlin` to root on VCS repos.
   - **Cargo**: Strip `.crate` top-level dir; exclude `target/`.
   - **Go**: Strip module zip top-level dir.

### Key Decisions

- Pure per-dependency normalization during CAS download (not per-view)
- Normalized output cached in CAS under `norm-v1-<rawCasKey>` key format
- Composable `NormalizationStep` interface with `PipelineNormalizationService` runner
- Mandatory normalization — no optional bypass
- Per-step golden-file testing per ecosystem type

**Prerequisites**: Phase 0, Phase 1

**OpenSpec proposal**: `normalization-pipeline` (created and validated)

---

## Phase 2b: KMP Cross-Artifact Deduplication

Deferred from Phase 2a. Step 8 of the NORMALIZATION.md pipeline: content-hash matching
between `common` and platform artifacts to remove duplicates from the view.
Also covers KMP platform suffixing (`Actuals.jvm.kt`).

### Scope

1. **Cross-artifact deduplication** — After all dependencies for a view are available, identify
   KMP common artifacts and their corresponding platform (jvm, js, native) artifacts.
   Compare content hashes and deduplicate files present in both common and platform artifacts.

2. **Platform suffixing** — Rename platform-specific files from common+platform collisions
   using suffix patterns like `Actuals.jvm.kt`.

### Key Challenges

- Requires cross-dependency knowledge (not per-dependency like Phase 2a)
- Must integrate with the view-assembly phase (post-symlink creation)
- Caching strategy: keyed on `(commonNormalized, targetNormalized)` pair

**Prerequisites**: Phase 2a

---

## Phase 3: Integrated `read_sources` / Search Tools

Currently two MCP tools exist (`sync_dependencies`, `check_dependencies`), but no tool that
combines the full "analyze → download → create view → return path" flow in a single call,
or that provides query-based access to sources.

### Candidate Tools

1. **`read_sources`** — Single-call tool: given a project root (and optional scopes, ecosystem
   filters), runs the full sync pipeline and returns the view path. From GAP_ANALYSIS Gap #5.

2. **`search_sources`** / query tool — Search across dependency sources within the current view
   for symbols or text. Could leverage Lucene indexes over the dependency graph.

3. **Scope-aware `check_dependencies` with `scopes` param** — Already spec'd from Finding #5;
   extends the existing tool rather than creating a new one.

**Design questions**:
- Should `read_sources` be a separate tool or just a convenience wrapper calling the existing
  two-step workflow?
- Do search tools belong in this server, or should they remain the domain of the agent's own
  grep/tilth tools on the view directory?

**Prerequisites**: Phase 1 (server must be running to serve tools)

---

## Phase 4: Cleanup & Diagnostics

### Items

1. **Cache boundedness** — All `ConcurrentHashMap` caches keyed by user-provided inputs (project
   roots, scopes) need bounded max size or TTL-based eviction. Currently unbounded (Invariant #30).

2. **Background CAS cleanup** — Remove unreferenced CAS entries that are no longer linked by any
   view directory (beyond current time-based view pruning).

3. **Error message sanitization** — Ensure no absolute filesystem paths leak into MCP-facing
   exception messages (Invariant #24 / Finding #22). Use dependency identifiers or session-relative
   paths instead.

4. **Improved diagnostic output** — Structured error responses from tools with clear recovery
   hints (e.g., "Package X failed to download: no source available", "Dependency Y not found in
   scope Z").

---

## Phase 5: Test Infrastructure & Documentation

### Items

1. **Integration test robustness** — The `test-harness` openspec change was archived with zero
   tasks completed. Formally verify that key features claimed as "done" are actually implemented:
   - `Unmanaged` package manager filtering in `DependencyAnalyzer`
   - `file.isFile` guard in `DependencyCacheService`
   - Multi-ecosystem integration tests (Gradle, NPM, Maven, Cargo, Go, Pip)

2. **Parallelism enforcement tests** — Verify that the configurable parallelism limit is actually
   honored (Semaphore or `flatMapMerge` enforcement) as per Invariant #14 / Finding #25.

3. **Manifest deserialization safety tests** — Test malicious manifest handling (UNC paths,
   excessively long strings, very large manifests) per Invariant #17 / Finding #26.

4. **Project-level documentation** — Unified README, contribution guide, architecture overview.
   Currently the project vision must be assembled from `GAP_ANALYSIS.md`, individual specs, and
   project memory.

5. **`docs/tools/*.md` auto-generation** — Wire the `updateToolsList` Gradle task so tool
   documentation stays in sync with code changes (marked `[todo]` in project memory).

---

## Phase 6: Tech Debt Sweep

Lower-priority cleanup items from review round 3:

- Extract `SourcesViewService` God Object into dedicated agents (Finding #33 — deferred from review)
- Remove vendored MCP SDK files from `commonMain/` (Finding #20)
- Fix `IS_WINDOWS` → `isWindows` naming (Finding #30)
- Move `SyncMode` enum to `ViewModels.kt` (Finding #29)
- Fix `assertTrue(!x)` → `assertFalse(x)` in tests (Finding #21)
- Delete dead dev comments (Finding #34)
- Optimize `readTimestamp()` to avoid deserializing full manifest (Finding #35)
- Deduplicate `createNpmProject` test helper (Finding #39)

---

## Dependency Graph

```mermaid
flowchart TD
    P0[Phase 0: Fix Critical Review Issues] --> P1[Phase 1: Bootstrap MCP Server]
    P1 --> P2[Phase 2: Normalization Pipeline]
    P1 --> P3[Phase 3: read_sources / Search Tools]
    P1 --> P4[Phase 4: Cleanup & Diagnostics]
    P0 --> P5[Phase 5: Test Infrastructure & Docs]
    P0 --> P6[Phase 6: Tech Debt Sweep]
    P5 -.-> P6
```

**Note**: Phases 2–6 can proceed in parallel after Phase 1 is complete, though Phase 5 has
dependencies on Phase 0 for correct compilation of integration tests.

---

## Recommended Next OpenSpec Proposal

**Start with Phase 0** — the review-resolution fixes. These block all further work by:

1. Preventing integration tests from compiling (#1)
2. Making core features (`forceRedownload`, `REDOWNLOAD_SOURCES`, `check()` scope filtering)
   non-functional (#2, #3, #5)
3. Leaving correctness holes like swallowed `CancellationException` (#15) and partial views
   with matching `depHash` (#13)

Once the critical and logic/correctness fixes from Phase 0 are merged, propose **Phase 1**
(MCP server bootstrap) to enable the remaining features.
