## 1. Critical Compilation Blockers

- [x] 1.1 Remove `cacheService` parameter from `SourcesViewService` constructor invocations in `CheckDependenciesIntegrationTest.kt:28, :55` and `SourcesViewServiceIntegrationTest.kt:29, :106`
- [x] 1.2 Verify `./gradlew compileIntegrationTestKotlin` succeeds and `./gradlew integrationTest` passes

## 2. Production Logic/Correctness Fixes

- [x] 2.1 Fix `forceRedownload = true` silently ignored in `DependencySourcesDownloader.kt` — check `forceRedownload` inside lock and `deleteRecursively()` before `downloadAndProcess`
- [x] 2.2 Fix `REDOWNLOAD_SOURCES` mode analysis cache eviction in `SourcesViewService.kt:82-83` — change eviction condition to only evict for `REFRESH_ANALYSIS` and `FULL_REFRESH`
- [x] 2.3 Fix `check()` scope filtering — add `scopes: Set<String> = emptySet()` parameter to `check()` and `check_dependencies` MCP tool
- [x] 2.4 Fix partial views with matching `depHash` — add `failedDependencies: List<String>` to `ViewManifest` and display in `check_dependencies` output
- [x] 2.5 Fix `CancellationException` swallowed — add `catch (e: CancellationException) { throw e }` before broad catch blocks in sync-related code
- [x] 2.6 Update `testRedownloadModeReDownloads` to assert correct analysis/download calls for REDOWNLOAD_SOURCES mode
- [x] 2.7 Verify all logic fixes via `./gradlew integrationTest`

## 3. Spec & Design Doc Updates

- [x] 3.1 Update `openspec/changes/view-directory-management/specs/view-directory-creation/spec.md` — fix `casKey` format, `sync()` signature, scope matching docs, error-handling scenarios
- [x] 3.2 Update `openspec/changes/view-directory-management/design.md` — remove `ViewServiceConfig` reference (Decision 14)
- [x] 3.3 Update `openspec/changes/view-directory-management/specs/view-cleanup/spec.md` — remove "configurable via environment" claim
- [x] 3.4 Update `docs/design/view-lifecycle-management.md` — align lifecycle diagrams with canonical design.md

## 4. Technical Debt & Improvements

- [x] 4.1 Fix duplicate `findManagedFiles` calls — return managed files from `analyzeDependencies()`
- [x] 4.2 Remove `syncMutexes` entry after `mutex.withLock` block
- [x] 4.3 Cache managed files with TTL instead of throwaway Analyzer in `computeDepHash`
- [x] 4.4 Wrap `downloadSources` in `withContext(Dispatchers.IO)` in `FileLockManager`
- [x] 4.5 Chunk coroutine execution with bounded parallelism limit
- [x] 4.6 Add 30s timeout + `destroyForcibly()` + `withContext(IO)` to `process.waitFor()` in junction creation
- [x] 4.7 Verify junction target after non-zero `mklink` exit code
- [x] 4.8 Consolidate duplicate `SourcesMcpEnvironment` instances — single `env` in `SourcesMcpServer`
- [x] 4.9 Add graceful shutdown — `server.close()` + shutdown hook in `SourcesMcpServer`
- [x] 4.10 Delete vendored MCP SDK files from `commonMain/`
- [x] 4.11 Replace `assertTrue(!x)` with `assertFalse(x)` (5 occurrences)
- [x] 4.12 Replace absolute filesystem paths in error messages with relative/dependency-level identifiers
- [x] 4.13 Rename `testCheckReturnsNoViewWhenNoAnalysisCache` test + add proper test
- [x] 4.14 Change `NoOpNormalizationService` from class to object
- [x] 4.15 Move `SyncMode` enum from service file to `ViewModels.kt`
- [x] 4.16 Rename `IS_WINDOWS` to `isWindows`
- [x] 4.17 Change `NormalizationService.normalize()` to `suspend fun` and update interface
- [x] 4.18 Delete dead dev comment in `ViewCleanupService.kt:11`
- [x] 4.19 Optimize `readTimestamp()` — extract only `timestamp` via `parseToJsonElement()` instead of full manifest deserialization
- [x] 4.20 Add manifest deserialization size validation (`MAX_MANIFEST_SIZE` + `maxDependencies`)
- [x] 4.21 Extract shared `createNpmProject` utility from duplicate test helpers
- [x] 4.22 Superseded by `bootstrap-mcp-server` tasks 3.1-3.16, which provide the MCP protocol-level integration test for `SyncCheckTools` (Invariant #13).
- [x] 4.23 Add dedicated tests for `computeDepHash()` (3+ test cases)
- [x] 4.24 Add parallelism limiter enforcement test (Invariant #14)
- [x] 4.25 Add malicious manifest deserialization safety tests (Invariant #17)

## 5. Add Invariants to AGENTS.md

- [x] 5.1 Add 14 proposed invariants (#18-#32) from the review-3 resolution plan to `AGENTS.md`
- [x] 5.2 Verify all invariants are correctly formatted and placed before the closing of the LOCAL PROJECT GUIDELINES section

## 6. Final Verification

- [x] 6.1 Verify `./gradlew test integrationTest` passes with all changes applied
- [x] 6.2 Verify all spec/design doc updates are consistent and no drift remains
