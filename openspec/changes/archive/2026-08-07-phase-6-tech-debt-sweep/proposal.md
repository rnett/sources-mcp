# Phase 6: Tech Debt Sweep

## Why

Roadmap Phase 6 (review round 3 Finding #33, marked "Deferred") requires extracting the `SourcesViewService` God Object — currently ~767 lines (`src/main/kotlin/dev/rnett/sources/mcp/SourcesViewService.kt`) mixing sync orchestration, view caching, scope filtering, staleness checking, and platform linking — into cohesive, individually testable services. Two residuals complete the sweep: 2 `assertTrue(!x)` occurrences in `DependencySourcesDownloaderTest.kt:281-282` (Finding #21), and stale `roadmap.md` status markers claiming cache boundedness and project-level documentation are still open when both are archived/implemented. The sweep is behavior-preserving: it moves code and codifies invariants, not changes semantics.

## What Changes

- Extract cohesive services from `SourcesViewService` (`src/main/kotlin/dev/rnett/sources/mcp/SourcesViewService.kt`, 767 lines), leaving `SourcesViewService` as a thin orchestrator with only `sync()`, `downloadAndLinkDependencies()`, and wiring:
  - `ViewCacheManager` — owns the dual caches (`viewCache`, `syncMutexes`), scope-keyed `ViewCacheKey(projectRoot, scopes)` keys (Invariant #16), a single eviction API that removes both structures atomically (Invariant #23), keyed-mutex registry cleanup (Invariant #22), the injectable capacity-victim selector, and `withPerViewMutex(key)`.
  - `ScopeFilterService` — owns scope filtering (`filterPackagesByScopes`, `extractDependenciesWithScopes`, `collectScopeDeps`, `matchesScopeRule`) and dependency-identifier pre-flight validation; documents suffix semantics explicitly (Invariant #32: `depScope == userScope || depScope.endsWith(":$userScope")`, case-sensitive, not exact equality; empty requested set = no filtering).
  - `ViewStalenessChecker` — single `check` entry point (`check`, `scanViewManifests`, `computeAge`, `parseTimestamp`), reusing `computeDepHash` from `DependencyAnalyzer`, with the manifest path guard validated centrally before any `Path.of`/`Files.list`/`resolve` on deserialized manifest data (Invariant #17).
  - `PlatformLinkService` — owns single-artifact platform linking (`createLink`, `createJunction`, `createPerFileLink`, artifact-link plans, materialize, `cleanupPartialLink`) with `ProcessBuilder.waitFor(timeout)` + `destroyForcibly()` + `withContext(Dispatchers.IO)` (Invariants #18/#21); `materializeFn` becomes its injectable hook; the bounded batch loops stay in `SourcesViewService`.
- `SourcesViewService.check()`/`getView()` become one-line delegates to the new services; `validateDependencyIdentifiers` moves to `ScopeFilterService`; the `FileLockManager` CAS barrier (`SERVER_BUSY`) stays owned by `SourcesViewService.sync()`.
- Bounded chunking in `downloadAndLinkDependencies()` (`chunked(parallelism)`/`flatMapMerge(parallelism)`, Invariants #20/#14); `parallelism` is passed as a parameter and never read from the environment inside services.
- Residual test fix (Finding #21): 2 `assertTrue(!x)` → `assertFalse(x)` in `src/test/kotlin/dev/rnett/sources/mcp/DependencySourcesDownloaderTest.kt:281-282`.
- Documentation-only `roadmap.md` marker reconciliation: cache boundedness and project-level documentation marked archived/`[x]` with references to their archived changes (lines ~8, ~148, ~182-184, ~227).

## Out of Scope

- No new `view-service` capability; the deltas MODIFY existing Requirements in `dependency-analysis` (3) and `read-sources` (1 — full-block replacement of `View Manifest Deserialization Safety` with editorial ownership correction: strict to `ViewStalenessChecker`, lenient retained as `CasGarbageCollector`) — nothing is moved between capabilities.
- No behavior/semantics change: the sweep is a structural refactor plus invariant codification; tool outputs, error surfaces, and scope semantics are unchanged.
- No production `src/` edits as part of this proposal change; implementation happens after approval.
- No archive/sync of specs, no `openspec archive`, no git commit/push.
- No `source-downloading` delta: bounded-concurrency and parallelism-wiring requirements already live there from the archived `2026-08-06-parallelism-enforcement-tests` change, and download/materialize behavior is unchanged.
- Roadmap Phase 6 items outside this sweep (vendored MCP SDK removal, `IS_WINDOWS` naming, `readTimestamp()` optimization, `createNpmProject` test-helper dedup, dead comment deletion) are not addressed here.

## Modified Capabilities

- `dependency-analysis`: MODIFIED Requirements — "Bounded View Cache with Transient Sync-Mutex Registry" (scope-keyed keys #16, single atomic paired-eviction API `evictBothCaches` #23, keyed-mutex cleanup #22, injectable victim selector, `withPerViewMutex`), "Scope-Aware Staleness Check via check_dependencies" (single `check` entry point; centrally validated manifest path guard #17), and "View Selection Uses Exact Scope-Set Identity" (suffix-matching transparency made normative, #32). Behavior is preserved; the deltas codify the internal ownership and invariant guarantees.
- `read-sources`: MODIFIED Requirement — `View Manifest Deserialization Safety` (editorial, full-block replacement) — strict scanning ownership moves from `SourcesViewService.scanViewManifests` to `ViewStalenessChecker.scanViewManifests`; lenient side remains `CasGarbageCollector.collectUnderBarrier` (`CasGarbageCollector.kt:51/84`, `ignoreUnknownKeys=true`) preserving the intentional strict/lenient divergence; file:line refreshed against HEAD (Inv. #27); `CasGarbageCollector` not restructured.

## Impact

- New production files: `ViewCacheManager.kt`, `ScopeFilterService.kt`, `ViewStalenessChecker.kt`, `PlatformLinkService.kt` (all `src/main/kotlin/dev/rnett/sources/mcp/`).
- `SourcesViewService.kt` shrinks from 767 lines to a thin orchestrator (structural gate: ≤250 lines).
- Constructor seams defaulted so all ~20 existing call sites compile unchanged (Invariant #26): `SourcesMcpServer.kt:46`, `SourcesViewServiceTest.kt`, `SourcesViewServiceConcurrencyTest.kt`, `SourcesViewServiceIntegrationTest.kt`, `CheckDependenciesIntegrationTest.kt`, `KmpHardeningIntegrationTest.kt`, `KmpSuffixingIntegrationTest.kt`, `CasGarbageCollectionIntegrationTest.kt`, `KmpConcurrencyHardeningTest.kt`.
- Tests: new per-service unit tests (`ViewCacheManagerTest`, `ScopeFilterServiceTest`, `ViewStalenessCheckerTest`, `PlatformLinkServiceTest`) plus `SourcesViewServiceConcurrencyTest` extended for bounded parallelism; residual assertion fixes in `DependencySourcesDownloaderTest.kt:281-282`.
- `roadmap.md`: documentation-only status marker reconciliation (lines ~8, ~148, ~182-184, ~227).
- `openspec/changes/phase-6-tech-debt-sweep/`: `.openspec.yaml`, `proposal.md`, `design.md`, `tasks.md`, `specs/dependency-analysis/spec.md` (delta), `specs/read-sources/spec.md` (delta).
