# Sources MCP — Roadmap

> **Version**: 0.0.1-SNAPSHOT (bootstrapping phase — no backward compatibility)
>
> This roadmap identifies the remaining work to complete a v1 of the sources-mcp MCP server,
> organized into phases.
>
> **Status**: ✓ Phases 0, 1, 2a, and 2b complete; Phase 3 mostly complete (`read_sources` and scope-aware `check_dependencies` done, `search_sources` deferred); Phase 4 complete (CAS cleanup, error sanitization, improved diagnostics, cache boundedness done); Phase 5 complete (integration test robustness, parallelism enforcement tests, manifest deserialization safety tests, project-level documentation, `docs/tools/*.md` auto-generation done); Phase 6 current
>

---

## Phase 0: Fix Critical Review Findings (Round 3)

**Status**: COMPLETE (`dfa7b50`) — all 47 actionable issues from review round #3 were resolved.

| Priority | Items | Effort |
|----------|-------|--------|
| **Critical** (1) | Integration test compilation failure — `cacheService` removed from `SourcesViewService` constructor but 4 test call sites still pass it | 5 min |
| **Logic/Correctness** (5) | `forceRedownload = true` silently ignored (regression); wrong cache eviction for `REDOWNLOAD_SOURCES`; `check()` ignores scope filtering; failed downloads produce partial views with matching `depHash`; `CancellationException` swallowed | 2-3 hours |
| **Spec/Doc Updates** (10) | Update design docs and specs to match actual implementation — fix `casKey` format, `SyncMode` signature, scope suffix-matching documentation, error-handling scenarios, lifecycle diagram alignment | 1-2 hours |
| **Tech Debt** (26) | Duplicate `findManagedFiles` calls, unbounded mutex registry, missing `runBlocking` guards, unbounded coroutine objects, subprocess timeouts, vendored MCP SDK files, error messages exposing absolute paths, missing concurrency/deserialization tests, etc. | 4-6 hours |
| **Invariants** (14) | Add proposed invariants #18–#32 to `AGENTS.md` covering subprocess timeout, cancellation propagation, cache boundedness, etc. | 30 min |

**Completed scope**: 47 findings (~8-12 hours estimated)

---

## Phase 1: Bootstrap the MCP Server

**Status**: COMPLETE (`59dbb2d`)

The `SyncCheckTools` class registers the `sync_dependencies` and `check_dependencies` MCP tools,
and the server bootstrap wiring starts and serves them.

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

**Status**: COMPLETE (`6dd531c`)

The 8-step `NormalizationService` pipeline (steps 1-7, 9) from `NORMALIZATION.md` is implemented.
Step 8 (KMP cross-artifact deduplication) remains deferred to Phase 2b.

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

**OpenSpec change**: `normalization-pipeline` (archived at `openspec/changes/archive/2026-07-28-normalization-pipeline/`)

---

## Phase 2b: KMP Cross-Artifact Deduplication

**Status**: COMPLETE — Content-hash matching between `common` and platform artifacts is implemented.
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

1. **`read_sources`** — COMPLETE — Single-call tool: given a project root (and optional scopes, ecosystem
   filters), runs the full sync pipeline and returns the view path. From GAP_ANALYSIS Gap #5.

2. **`search_sources`** / query tool — DEFERRED — Search remains agent-side; the agent's own grep/tilth tools
   operating on the view directory are sufficient for now.

3. **Scope-aware `check_dependencies` with `scopes` param** — COMPLETE — `check_dependencies` is scope-aware at view-selection level: exact scope-set identity when scoped, newest view across cache and disk otherwise. From the `2026-08-03-scope-aware-check-dependencies` change.

**Design questions**:
- Should `read_sources` be a separate tool or just a convenience wrapper calling the existing
  two-step workflow?
- Do search tools belong in this server, or should they remain the domain of the agent's own
  grep/tilth tools on the view directory?

**Prerequisites**: Phase 1 (server must be running to serve tools)

---

## Phase 4: Cleanup & Diagnostics

### Items

1. **Cache boundedness** — COMPLETE — The `2026-08-04-cache-boundedness` change (archived at
   `openspec/changes/archive/2026-08-04-cache-boundedness/`) bounds every `ConcurrentHashMap` cache
   keyed by user-provided inputs (project roots, scopes) with max size or TTL-based eviction (Invariant #30).

2. **Background CAS cleanup** — COMPLETE — Periodically removes aged, unreferenced CAS entries and
   orphaned temp directories under a cross-process barrier shared with view synchronization.

3. **Error message sanitization** — COMPLETE — MCP-facing dependency synchronization errors are
   path-free: analyzer preconditions use exact safe messages, unexpected failures use a fixed fallback,
   and full project paths remain server-side only (Invariant #24 / Finding #22).

4. **Improved diagnostic output** — Structured error responses from tools with clear recovery
   hints (e.g., "Package X failed to download: no source available", "Dependency Y not found in
   scope Z").

---

## Phase 5: Test Infrastructure & Documentation

### Items

1. **Integration test robustness** — COMPLETE — The `2026-08-05-integration-test-robustness` change
   (archived at `openspec/changes/archive/2026-08-05-2026-08-05-integration-test-robustness/`) verified
   and implemented the previously-unverified `test-harness` claims:
   - `Unmanaged` package manager filtering in `DependencyAnalyzer`
   - `file.isFile` guard in `DependencyCacheService`
   - Multi-ecosystem integration tests (Gradle, NPM, Maven, Cargo, Go, Pip)

2. **Parallelism enforcement tests** — **COMPLETE** — The `2026-08-06-parallelism-enforcement-tests` change
   behaviorally verifies bounded download, materialize, and dedup hashing concurrency.

3. **Manifest deserialization safety tests** — **COMPLETE** — The `2026-08-06-manifest-deserialization-safety-tests`
   change tests malicious manifest handling (UNC `//` and `\\` prefix rejection, path-length and
   byte-size boundaries, schema-invalid JSON) per Invariant #17 / Finding #26.

4. **Project-level documentation** — COMPLETE — The `2026-08-06-2026-08-05-project-level-documentation` change
   (archived at `openspec/changes/archive/2026-08-06-2026-08-05-project-level-documentation/`) created the
   unified README, contribution guide, architecture overview, and license.

5. **`docs/tools/*.md` auto-generation** — COMPLETE — The `2026-08-07-tool-documentation-auto-generation` change
   (archived at `openspec/changes/archive/2026-08-07-tool-documentation-auto-generation/`) wires the `updateToolsList`
   Gradle task so tool documentation stays in sync with code changes.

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

## Blocked / On-Hold Work

Targeted work that is fully designed but blocked pending an upstream dependency
(the change remains drafted in `openspec/changes/`, not archived; the blocker must be
resolved before implementation can proceed).

- **`self-contained-tool-provisioning`** — **BLOCKED (blocked-on-upstream)**
  - **Intent**: Self-contained, vendor-free provisioning of helper tools — `python-inspector`,
    `nuget-inspector`, `mix_sbom`, `bombom`, and `buildozer` — into a CAS (`cas/tools/...`) and
    making them visible to ORT's dependency analysis, so Pip/NuGet/Mix/Rebar3/Bazel resolution is
    self-contained without bundling any native binary into the shadowJar.
  - **Blocker**: Making provisioned helpers visible requires a per-call PATH/tool-resolution
    override into ORT 92's subprocesses, but ORT 92 exposes no such seam reachable from
    `DependencyAnalyzer`/`PackageManager`. The project's hard invariant forbids global
    `PATH`/`ProcessEnvironment` mutation, ORT will not be forked, and no existing upstream ORT
    issue provides the needed hook.
  - **Unblocking dependency**: An upstream ORT issue/PR adding an explicit per-call tool-path or
    environment seam (e.g. an `Os.withPathOverride`/toolPath option) so provisioned helper tools
    can be found without global PATH mutation. Tracked upstream issue:
    [oss-review-toolkit/ort#12279](https://github.com/oss-review-toolkit/ort/issues/12279). A draft
    upstream issue exists: *"Feature request: per-call PATH / tool-resolution override for
    in-process (library) use so provisioned helpers can be found without global PATH mutation."*
    Blocked pending that support.
  - **OpenSpec change**: `self-contained-tool-provisioning` (BLOCKED, at
    `openspec/changes/self-contained-tool-provisioning/`)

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

**Phases 0, 1, 2a, 2b, and Phases 3–5 are complete.** Phase 3 items 1 and 3 (`read_sources`, scope-aware `check_dependencies`), Phase 4 items 1–4 (cache boundedness, background CAS cleanup, error message sanitization, improved diagnostic output), and Phase 5 items 1–5 (integration test robustness, parallelism enforcement tests, manifest deserialization safety tests, project-level documentation, `docs/tools/*.md` auto-generation) are done; Phase 6 remains.

The next OpenSpec proposal designation is **pending** — Phase 5 item 5 (`docs/tools/*.md` auto-generation) is now COMPLETE via the `2026-08-07-tool-documentation-auto-generation` change (archived at `openspec/changes/archive/2026-08-07-tool-documentation-auto-generation/`), so the previously recommended next proposal is no longer open; selecting the next proposal is a user decision. Note that server-side search (`search_sources`) has been deferred as search remains agent-side.
