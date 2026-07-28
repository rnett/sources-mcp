## ADDED Requirements

### Requirement: Fix critical compilation blocker

The system SHALL compile integration tests successfully after removing the `cacheService` parameter from the `SourcesViewService` constructor.

#### Scenario: Integration tests compile
- **WHEN** `./gradlew compileIntegrationTestKotlin` is run
- **THEN** all integration test source files compile without errors

#### Scenario: Integration tests pass
- **WHEN** `./gradlew integrationTest` is run
- **THEN** all integration tests pass

### Requirement: Fix forceRedownload silently ignored

The system SHALL ensure that `forceRedownload = true` causes a redownload of dependency sources even when the CAS already contains an entry for that dependency hash, by deleting the existing entry inside the lock before proceeding with download.

#### Scenario: forceRedownload replaces existing CAS entry
- **WHEN** a dependency is already in the CAS and `forceRedownload = true` is passed
- **THEN** the existing CAS entry is deleted and the source is re-downloaded and re-extracted

#### Scenario: forceRedownload does not affect normal downloads
- **WHEN** a dependency is already in the CAS and `forceRedownload = false` (default) is passed
- **THEN** the existing CAS entry is returned without re-downloading

### Requirement: Fix REDOWNLOAD_SOURCES mode eviction

The system SHALL only evict the analysis cache for modes that require re-analysis (`REFRESH_ANALYSIS`, `FULL_REFRESH`), not for `REDOWNLOAD_SOURCES` mode which should reuse the cached analysis result.

#### Scenario: REDOWNLOAD_SOURCES reuses analysis cache
- **WHEN** `SyncMode.REDOWNLOAD_SOURCES` is used
- **THEN** the cached `OrtResult` is reused and only download is re-executed

#### Scenario: REDOWNLOAD_SOURCES downloads again
- **WHEN** `SyncMode.REDOWNLOAD_SOURCES` is used
- **THEN** dependency sources are re-downloaded even if already present in CAS

### Requirement: Fix check() scope filtering

The `check()` method SHALL accept an optional `scopes` parameter and filter views by scope when provided, falling back to deterministic timestamp-based selection when no scopes are given.

#### Scenario: check() with scopes returns matching view
- **WHEN** a scoped view exists for the given project root and scopes
- **THEN** `check()` returns that view's path

#### Scenario: check() without scopes returns latest view
- **WHEN** `check()` is called without `scopes`
- **THEN** it returns the most recently created view for that project root

### Requirement: Fix partial views with matching depHash

The system SHALL track failed dependencies in the `ViewManifest` and display them in `check_dependencies` tool output, preventing a view from appearing complete when dependencies failed to download.

#### Scenario: Partial view has failedDependencies in manifest
- **WHEN** one of three packages fails to download during sync
- **THEN** the manifest contains a `failedDependencies` list with the failed package identifier

#### Scenario: check_dependencies shows failures
- **WHEN** a view has non-empty `failedDependencies`
- **THEN** the `check_dependencies` tool output lists the failed dependencies

### Requirement: Fix CancellationException swallowing

The system SHALL re-throw `CancellationException` in all `catch (e: Exception)` blocks before handling other exceptions, ensuring coroutine cancellation propagates correctly and partial state is not committed.

#### Scenario: CancellationException propagates
- **WHEN** a coroutine scope is cancelled during download
- **THEN** the `CancellationException` is re-thrown and not swallowed by the catch block

#### Scenario: Cancelled sync cleans up partial view
- **WHEN** a sync operation is cancelled mid-download
- **THEN** the partially created view directory is cleaned up

### Requirement: Add AGENTS.md invariants

The system SHALL add 14 proposed invariants (#18-#32) to `AGENTS.md` covering subprocess timeout, no-runBlocking-in-utility-code, async-per-item bounded chunking, subprocess-withContext(IO), keyed-mutex registry cleanup, dual-cache coordination, error message sanitization, cancellation propagation, integration test compilation gate, spec-signature parity, configuration transparency, single-scan rule, cache boundedness, vendor-free workspace, and scope matching transparency.

#### Scenario: All 14 invariants present in AGENTS.md
- **WHEN** `AGENTS.md` is read
- **THEN** all 14 invariants (#18-#32) from the review-3 resolution plan are present