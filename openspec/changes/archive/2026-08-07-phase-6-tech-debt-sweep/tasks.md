# Tasks: Phase 6 Tech Debt Sweep

## Phase 0 — Change Scaffolding

- [ ] 0.1 Change scaffolding: change directory `openspec/changes/phase-6-tech-debt-sweep/` with `.openspec.yaml` (`schema: spec-driven`, `created: 2026-08-07`), `proposal.md`, `design.md`, `tasks.md`, and the delta specs `specs/dependency-analysis/spec.md` (exactly 3 MODIFIED requirements, full-block replacements) and `specs/read-sources/spec.md` (exactly 1 MODIFIED requirement, editorial).
  **Maps to:** the change itself (no requirement; validates the artifact set).
  **Acceptance:** complete at proposal materialization; `openspec validate phase-6-tech-debt-sweep --strict` passes with no errors, exactly 3 MODIFIED requirements in the `dependency-analysis` delta and exactly 1 in the `read-sources` delta.

## Phase 1 — `ViewCacheManager` (D2, D4)

- [ ] 1.1 Create `src/main/kotlin/dev/rnett/sources/mcp/ViewCacheManager.kt`; move `viewCache` (`SourcesViewService.kt:76`) and `syncMutexes` (`SourcesViewService.kt:77`) with `SyncMutexEntry` (`SourcesViewService.kt:71-74`) into it. Keys remain scope-keyed `ViewCacheKey(projectRoot, scopes)` (Invariant #16; `ViewCacheKey.create` at `ViewModels.kt:71-75`).
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry`.
  **Acceptance:** no code path keys a cache by project root alone; same project with different scope selections stores separate entries.
- [ ] 1.2 Move `getValidCachedView` (`SourcesViewService.kt:734-740`), `getView` (`SourcesViewService.kt:628-631`), `evictView` (`SourcesViewService.kt:640-643`), and `evictCacheIfNecessary` (`SourcesViewService.kt:749-766`) into `ViewCacheManager`, exposing `putView`, `keysSnapshot`, `getValidCachedView`/`isValid`, and `evictBothCaches(key)` as the SINGLE eviction API: atomically remove `viewCache[key]` and, if `syncMutexes[key]` is idle (users == 0 and unlocked), remove the mutex entry too; if in-flight, retain the mutex for holder cleanup (Inv. #22/#23). Implement `withPerViewMutex(key) { }` with cleanup and `evictCacheIfNecessary()` (bounded, Inv. #14/#30). Keys remain scope-keyed `ViewCacheKey(projectRoot, scopes)` (Inv. #16). The injectable `capacityEvictionVictimSelectorForTest` (`SourcesViewService.kt:79`) moves with it, keeping its exact-count/known-victim validation.
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry`.
  **Acceptance:** every eviction path funnels through the single paired-eviction API; idle/in-flight branching applies uniformly; no view removal without the paired idle-only registry rule.
- [ ] 1.3 Move the counting registration (`SourcesViewService.kt:118-120`), counting deregistration (`SourcesViewService.kt:205-214`), and the test seams `syncMutexKeysSnapshot`, `syncMutexUsersForTest`, `installIdleSyncMutexHolderForTest` (`SourcesViewService.kt:645-664`) into `ViewCacheManager`; `withPerViewMutex(key) { }` is the registration → `withLock` → deregistration wrapper with cleanup (Invariant #22 ownership-limited removal). Wire ALL eviction triggers THROUGH `evictBothCaches`: capacity overflow, explicit `evictView`, `getValidCachedView` stale removal, and `sync()` stale-view removal. Remove every direct `viewCache.remove`-only path so NO eviction category is view-cache-only. Add `SourcesViewService` delegating forwarders for test compat.
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry`.
  **Acceptance:** every exit path (success, failure, cancellation) decrements; only the last departing caller removes the holder; `sync()` calls `withPerViewMutex` and owns no registry internals; no code path removes a view entry except through `evictBothCaches`.

## Phase 2 — `ScopeFilterService` (D3, D9)

- [ ] 2.1 Create `src/main/kotlin/dev/rnett/sources/mcp/ScopeFilterService.kt`; move `filterPackagesByScopes` (`SourcesViewService.kt:217-233`), `extractDependenciesWithScopes` (`SourcesViewService.kt:720-730`), `collectScopeDeps` (`SourcesViewService.kt:709-718`), and `matchesScopeRule` (`SourcesViewService.kt:562-563`) into it. Keep the suffix predicate `depScope == userScope || depScope.endsWith(":$userScope")` (`SourcesViewService.kt:226-229`) and the exact-set view-selection rule verbatim.
  **Maps to:** `View Selection Uses Exact Scope-Set Identity`.
  **Acceptance:** sync-time inclusion and check-time view selection keep their distinct predicates; empty requested set = no filtering.
- [ ] 2.2 Move `validateDependencyIdentifiers` (`SourcesViewService.kt:235-259`) into `ScopeFilterService`; `sync()` calls it as pre-flight validation before the CAS barrier (currently invoked at `SourcesViewService.kt:149`).
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry` (sync orchestration contract; identifier pre-flight remains terminal).
  **Acceptance:** allowlist regex, path-separator rejection, and escape-check behavior unchanged; message strings byte-identical.

## Phase 3 — `ViewStalenessChecker` (D6, D8)

- [ ] 3.1 Create `src/main/kotlin/dev/rnett/sources/mcp/ViewStalenessChecker.kt`; move `check` (`SourcesViewService.kt:468-554`), `scanViewManifests` (`SourcesViewService.kt:565-618`), `computeAge` (`SourcesViewService.kt:556-557`), and `parseTimestamp` (`SourcesViewService.kt:559-560`) into it, keeping the public signature `suspend fun check(projectRoot: Path, scopes: Set<String> = emptySet()): StalenessCheck` and the `(timestamp, sessionId)` winner rule.
  **Maps to:** `Scope-Aware Staleness Check via check_dependencies`.
  **Acceptance:** signature and `StalenessCheck` shape unchanged; candidate collapse (on-disk authoritative), `Instant.EPOCH` fallback, and `sessionId` tiebreak preserved; `CancellationException` rethrow before any error mapping (Invariant #25).
- [ ] 3.2 Extract `validateManifestPath` (Invariant #17 guard currently at `SourcesViewService.kt:594-607`: `MAX_PROJECT_ROOT_LENGTH = 4096` from `ProjectRootValidation.kt:10`, `isUncPathPrefix` from `ProjectRootValidation.kt:20-21`, absolute-local-path check) as the single shared guard called before any `Path.of`/`Files.list`/`resolve` in every manifest-scanning path. If the checker exceeds ~200 lines, carve a dedicated `ViewManifestService` instead (structural gate).
  **Maps to:** `Scope-Aware Staleness Check via check_dependencies`.
  **Acceptance:** no scan path constructs filesystem operations from unvalidated manifest data; `ViewStalenessChecker` ≤ 200 lines (or `ViewManifestService` carved).
- [ ] 3.3 Wire the checker to `ScopeFilterService.matchesScopeRule` and `ViewCacheManager.getValidCachedView`; hash computation reuses `DependencyAnalyzer.computeDepHash` (`DependencyAnalyzer.kt:131-134`), preserving the single `findManagedFiles()` per operation (Invariant #29).
  **Maps to:** `Scope-Aware Staleness Check via check_dependencies`.
  **Acceptance:** `check()` performs exactly one discovery/hash computation per call; cache scan uses the manager's validity recheck; on-disk scan uses the shared guard.

## Phase 4 — `PlatformLinkService` (D5, D7)

- [ ] 4.1 Create `src/main/kotlin/dev/rnett/sources/mcp/PlatformLinkService.kt`; move `createLink` (`SourcesViewService.kt:666-674`), `createJunction` (`SourcesViewService.kt:676-707`), `createPerFileLink` (`SourcesViewService.kt:435-447`), `materializeArtifactInternal` (`SourcesViewService.kt:401-414`), `materializeConstructedDirectory` (`SourcesViewService.kt:416-433`), `createArtifactLinkPlans` (`SourcesViewService.kt:348-395`), `dependencyLinkDir` (`SourcesViewService.kt:397-399`), `manifestDependency` (`SourcesViewService.kt:449-457`), and `cleanupPartialLink` (`SourcesViewService.kt:337-346`) into it. Preserve the subprocess contract exactly: `ProcessBuilder` under `withContext(Dispatchers.IO)` (Invariant #21), `waitFor(30, TimeUnit.SECONDS)` timed variant (Invariant #18), `destroyForcibly()` on timeout.
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry` (sync orchestration contract; link/materialize stage).
  **Acceptance:** junction creation, per-file symlink→copy fallback, plan construction, and partial-link cleanup behavior unchanged; no blocking wait without timeout + forced destroy; PlatformLinkService exposes single-artifact primitives only and takes no `parallelism` argument.
- [ ] 4.2 Move the `materializeFn` injectable hook (`SourcesViewService.kt:80-82`) into `PlatformLinkService` as `var materializeFn`; retain `SourcesViewService.materializeFn` as a delegating var forwarder for test compat. Keep `downloadAndLinkDependencies()` and BOTH bounded loops IN `SourcesViewService` (thin orchestrator retains `sync()` + `downloadAndLinkDependencies()` per user scope); loops use `chunked(parallelism)` + `Semaphore(parallelism)` or `flatMapMerge(parallelism)` with `withContext(Dispatchers.IO)` (Inv. #20/#21). `parallelism` is passed as a constructor parameter (resolved once via `resolveParallelism` at `SourcesViewService.kt:41-43`) and `downloadAndLinkDependencies` is its sole receiver; `PlatformLinkService` does NOT take `parallelism`. Keep the private `DownloadedArtifact` (`SourcesViewService.kt:261-264`) in `SourcesViewService`; the loop calls the injected `platformLinkService.materializeFn`.
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry` (sync orchestration contract; bounded parallelism).
  **Acceptance:** peak concurrency ≤ parallelism in both phases (behaviorally asserted); `SOURCES_VIEW_PARALLELISM` read nowhere outside the single `resolveParallelism` resolution point; `PlatformLinkService` has no batch loop and no parallelism parameter.

## Phase 5 — Thin Orchestrator and Wiring (D9, D4)

- [ ] 5.1 Strip `SourcesViewService` to `sync()` (`SourcesViewService.kt:99-215`), `downloadAndLinkDependencies()` (`SourcesViewService.kt:266-335`), and wiring; `check()`/`getView()` become one-line delegates to `ViewStalenessChecker`/`ViewCacheManager`; the `FileLockManager` CAS barrier and `SERVER_BUSY` mapping stay in `sync()` (currently `SourcesViewService.kt:151-159`, `36-39`).
  **Maps to:** `Scope-Aware Staleness Check via check_dependencies`; `Bounded View Cache with Transient Sync-Mutex Registry`.
  **Acceptance:** structural gate `SourcesViewService` ≤ 250 lines; `sync()` keeps barrier acquisition, `SERVER_BUSY` on `LockAcquisitionException`, and the manifest-write/cleanup flow.
- [ ] 5.2 Add exactly four defaulted constructor seams — `viewCacheManager`, `scopeFilterService`, `viewStalenessChecker`, `platformLinkService` — so every existing call site compiles unchanged (Invariant #26): `SourcesMcpServer.kt:46`, `SourcesViewServiceTest.kt`, `SourcesViewServiceConcurrencyTest.kt`, `KmpConcurrencyHardeningTest.kt`, `SourcesViewServiceIntegrationTest.kt`, `CheckDependenciesIntegrationTest.kt`, `KmpHardeningIntegrationTest.kt`, `KmpSuffixingIntegrationTest.kt`, `CasGarbageCollectionIntegrationTest.kt`. `FileLockManager` is NOT a constructor seam; `sync()` calls the `object FileLockManager` singleton directly (`FileLockManager.kt:29`, `SourcesViewService.kt:151-159`).
  **Maps to:** the change itself (invariant #26; no requirement).
  **Acceptance:** the regression suite SHALL compile and pass without required production call-site edits via the four defaulted seams plus delegating forwarders; `rg -n "fileLockManager" src/main/kotlin/dev/rnett/sources/mcp/SourcesViewService.kt` shows only direct `FileLockManager.` singleton calls, no constructor field; new per-service tests target owners directly; forwarder removal is a separate follow-up.

## Phase 6 — Residual Fixes (Finding #21; D10)

- [ ] 6.1 Replace the 2 `assertTrue(!x)` occurrences with `assertFalse(x)` in `src/test/kotlin/dev/rnett/sources/mcp/DependencySourcesDownloaderTest.kt:281-282` (`assertTrue(!result.resolve("stale-normalized.txt").exists(), ...)` and `assertTrue(!rawEntry.resolve("stale-raw.txt").exists(), ...)`).
  **Maps to:** roadmap Phase 6 item (Finding #21); no requirement.
  **Acceptance:** `rg -n "assertTrue\(\s*!" src/test` yields zero; the two tests still pass.
- [ ] 6.2 Reconcile `roadmap.md` status markers (docs-only): line 8 status line (drop "cache boundedness remaining"; reflect Phase 4 and Phase 5 complete), Phase 4 item 1 (lines 148-149) marked `**COMPLETE**` with the archived change reference `openspec/changes/archive/2026-08-04-cache-boundedness/`, Phase 5 item 4 (lines 182-184) marked `**COMPLETE**` with `openspec/changes/archive/2026-08-06-2026-08-05-project-level-documentation/`, and the "Recommended Next OpenSpec Proposal" paragraph (line 227) updated so only Phase 6 remains.
  **Maps to:** roadmap.md reconciliation (D10); no requirement.
  **Acceptance:** no roadmap marker claims cache boundedness or project-level documentation is open; both reference their archived changes.
- [ ] 6.3 Extend delta to include `specs/read-sources/spec.md` MODIFIED — full-block replacement of canonical `View Manifest Deserialization Safety` (`openspec/specs/read-sources/spec.md:92`). Edit canonical scenarios to re-point STRICT manifest scanning from `SourcesViewService.scanViewManifests` / `SourcesViewService.kt:59` to `ViewStalenessChecker.scanViewManifests` (new `ViewStalenessChecker.kt` file:line at HEAD); RETAIN `CasGarbageCollector.collectUnderBarrier` at `CasGarbageCollector.kt:84` with lenient `Json { ignoreUnknownKeys = true }` at `CasGarbageCollector.kt:51` as the lenient side of the `Unknown-field extension — intentional divergence` scenario (do NOT re-point `collectUnderBarrier` to `ViewCacheManager`/`PlatformLinkService`; `CasGarbageCollector` is out of scope per design.md:18). Refresh all file:line citations against HEAD (Inv. #27).
  **Maps to:** `View Manifest Deserialization Safety` (Inv. #27 parity; no behavior change).
  **Acceptance:** delta file `specs/read-sources/spec.md` exists with exactly 1 MODIFIED requirement named `View Manifest Deserialization Safety` containing the full 8 scenarios; divergence scenario truthfully cites both owners; `rg -n "Read-sources view references" openspec/changes/phase-6-tech-debt-sweep/specs` zero; `openspec validate phase-6-tech-debt-sweep --strict` passes with BOTH capabilities.

## Phase 7 — Tests (Verification Plan T1-T23)

- [ ] 7.1 `ViewCacheManagerTest` — scope-keyed isolation (T1, #16), size bound (T2, #30), dual eviction via the single API (T3, #23), keyed-mutex cleanup (T4, #22), injectable victim selector (T5). Power Assert; deterministic synchronization; no sleeps.
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry`.
  **Acceptance:** each scenario maps to a passing test; cap enforcement and paired idle-only removal asserted without asserting production victim order.
- [ ] 7.2 `ScopeFilterServiceTest` — suffix transparency (T6, #32), exact-set view-selection rule (T7), empty set = no filtering (T8), identifier validation (T9).
  **Maps to:** `View Selection Uses Exact Scope-Set Identity`.
  **Acceptance:** `app:implementation` matches `implementation`; `implementationx` does not; `matchesScopeRule` exact-equality semantics pinned.
- [ ] 7.3 `ViewStalenessCheckerTest` — manifest path guard (T10, #17: UNC `\\`/`//`, 4097 chars, non-local path rejected before `Path.of`/`Files.list`/`resolve`), candidate collapse + on-disk authoritative (T11), deterministic winner (T12), hash-failure empty-hash + `CancellationException` rethrow (T13, #25), single `findManagedFiles()` per operation (T14, #29).
  **Maps to:** `Scope-Aware Staleness Check via check_dependencies`.
  **Acceptance:** every guard rejection is proven pre-resolution; chronological (not lexicographic) timestamp comparison proven with mixed-precision instants.
- [ ] 7.4 `PlatformLinkServiceTest` — subprocess timeout + `destroyForcibly()` (T15, #18), IO-dispatcher wrapping (T16, #21), per-file symlink→copy fallback (T17), `materializeFn` hook (T18), `cleanupPartialLink` best-effort (T19).
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry` (sync orchestration contract; link/materialize stage).
  **Acceptance:** timeout path throws after forced destroy; fallback path copies when symlink creation fails.
- [ ] 7.5 Extend `SourcesViewServiceConcurrencyTest` — bounded parallelism actually enforced (T20, #20/#14), overlapping same-key syncs share one mutex including the eviction race (T21, #22/#23), `CancellationException` propagates (T22, #25). Keep existing scenarios as regression.
  **Maps to:** `Bounded View Cache with Transient Sync-Mutex Registry`.
  **Acceptance:** `maxConcurrent <= parallelism` asserted; existing concurrency scenarios unchanged and passing.

## Phase 8 — Verification and Closeout

- [ ] 8.1 Run `./gradlew test integrationTest` (both, per `AGENTS.md`).
  **Maps to:** change-level regression gate (no requirement).
  **Acceptance:** BUILD SUCCESSFUL.
- [ ] 8.2 Run `./gradlew check` (lint + all tests).
  **Maps to:** change-level quality gate (no requirement).
  **Acceptance:** BUILD SUCCESSFUL.
- [ ] 8.3 Run `openspec validate phase-6-tech-debt-sweep --strict`.
  **Maps to:** change artifact validity (no requirement).
  **Acceptance:** zero errors; the `dependency-analysis` delta contains exactly 3 MODIFIED requirements and the `read-sources` delta exactly 1 (both capabilities validated).
- [ ] 8.4 Structural gates: `SourcesViewService` ≤ 250 lines; each of `ViewCacheManager`, `ScopeFilterService`, `ViewStalenessChecker`, `PlatformLinkService` ≤ 200 lines.
  **Maps to:** the change itself (structural gate; no requirement).
  **Acceptance:** wc/rg line counts within limits.
- [ ] 8.5 Do NOT run `openspec sync` or `openspec archive`; do NOT commit or push (per project mandates).
  **Maps to:** the change itself (no requirement).
  **Acceptance:** no archive/sync performed; working tree contains only this change's artifacts, `roadmap.md`, and the implementation/test files.

## Verification

**rg-based gates:**
- `rg -n "assertTrue\(\s*!" src/test` — zero (Finding #21 fixed).
- `rg -n "cache boundedness remaining" roadmap.md` — zero (stale status marker removed).
- `rg -n "Currently unbounded" roadmap.md` — zero (Phase 4 item 1 no longer claims unboundedness).
- `rg -n "2026-08-04-cache-boundedness" roadmap.md` — non-zero (Phase 4 item 1 references its archived change).
- `rg -n "2026-08-06-2026-08-05-project-level-documentation" roadmap.md` — non-zero (Phase 5 item 4 references its archived change).
- `rg -n "SOURCES_VIEW_PARALLELISM" src/main/kotlin` — exactly one resolution site (`resolveParallelism`, `SourcesViewService.kt:41-43` or its new home); no service body reads it.
- `rg -n "ProcessBuilder" src/main/kotlin/dev/rnett/sources/mcp/PlatformLinkService.kt` — every `waitFor` is the timed variant with `destroyForcibly()` on timeout and `withContext(Dispatchers.IO)`.
- `rg -n "scanViewManifests|collectUnderBarrier|SourcesViewService.kt:59" openspec/specs/read-sources/spec.md` — strict side re-pointed to `ViewStalenessChecker.scanViewManifests` with refreshed line; lenient side remains `CasGarbageCollector.collectUnderBarrier` / `CasGarbageCollector.kt:51`; no `ViewCacheManager`/`PlatformLinkService` citation for `collectUnderBarrier` (Inv. #27).
- `openspec validate phase-6-tech-debt-sweep --strict` — zero errors covering BOTH capability deltas (`dependency-analysis` + `read-sources`).

**Negative gates (must be zero):**
- `rg -n "view-service" openspec/changes/phase-6-tech-debt-sweep/specs` — zero (no new capability).
- `rg -n "assertTrue\(\s*!" src/test` — zero (no residual occurrences).
- `rg -n "Phase 4 item 1 \(cache boundedness\) and Phase 6 remain" roadmap.md` — zero (stale recommendation removed).
- `rg -n "remain view-cache-only" openspec/changes/phase-6-tech-debt-sweep/specs` — zero (legacy view-only eviction wording removed; Finding 1).
