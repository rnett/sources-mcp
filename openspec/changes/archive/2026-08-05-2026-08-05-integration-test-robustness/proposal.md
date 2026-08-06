# Integration Test Robustness

## Why

The archived `test-harness` change (`2026-04-02-test-harness`) was archived with all 13 tasks unchecked, yet three features are treated as "done": (a) the Unmanaged package-manager filter implemented at `DependencyAnalyzer.kt:164-168` but only indirectly covered by `DependencyAnalyzerTest.testAnalyzeEmptyDirectory` (an empty directory cannot discriminate the filter); (b) the `file.isFile` guard in `DependencyCacheService.calculateCacheKey` (hashes only when `file.isFile`) with no test constructing a `ManagedFileInfo` containing a directory entry, so the skip branch never runs; (c) multi-ecosystem integration tests that pass for Gradle, NPM (single), Maven, and Cargo, while the Go and Pip tests ASSERT FAILURE (they pass only because the toolchain is absent) and NPM workspaces has only a failure test using `skipLockFile()` (violating the package-lock.json-per-sub-package mandate). The goal is to make all three "done" claims machine-verified by executable tests: direct assertions for the filter and guard, real passing multi-ecosystem coverage (Gradle, NPM incl. workspaces, Maven, Cargo, Go, Pip) with Go/Pip toolchain-gated, and completion of the shared-fixture wiring (the testFixtures source set is wired in `build.gradle.kts` but empty).

## What Changes

- **Unmanaged filter verification**: extract an internal `supportedPackageManagers()` seam in `DependencyAnalyzer.kt` (refactor-only; `findProjectManagedFiles` calls it). Direct unit assertion: the seam is set-equal to `PackageManagerFactory.ALL` minus the `Unmanaged` factory (no hardcoded ecosystem list), plus a readability assertion that the suite still contains key ecosystem factories. Behavioral negative test: a directory with only non-manifest files (e.g., `README.txt`) → `ProjectAnalysisException.NoSupportedProjects` with the exact message `projectRoot contains no supported projects`. Positive control: the same directory plus a `build.gradle` → Gradle project detected.
- **`file.isFile` guard verification**: new `DependencyCacheServiceTest.kt` calling `DependencyCacheService.calculateCacheKey` directly with `ManagedFileInfo` built from real `@TempDir` files/directories and mockk-created `PackageManager` keys, asserting four properties: (1) directory entries skipped — `key([files..., dirEntry]) == key([files...])`; (2) directory-only equivalence — `key([dirEntry]) == key([])`; (3) content sensitivity — changing file bytes changes the key; (4) order invariance — a reversed file list produces the same key. The empty-input baseline (`e3b0c442...`) is kept as regression context.
- **NPM workspaces coverage**: a positive integration test with a root `npm { addWorkspace("packages/*") }` and at least two `npmSubproject(...)` sub-packages that do NOT call `skipLockFile()` (the DSL already writes `package-lock.json` by default), asserting analysis succeeds and each sub-package is detected as an individual NPM project (`id.type == "NPM"`). The existing lockfile-skipping test is renamed (e.g., `testNpmWorkspacesWithoutSubpackageLockFilesFail`) and kept as the explicit negative.
- **Go/Pip happy-path coverage**: all four expected-failure tests (`testGoModIntegration`, `testPipIntegration` in `src/test`; `testGoAnalysisFailureBecauseMissingBinary`, `testPythonAnalysisFailureBecauseMissingInspector` in `src/integrationTest`) are replaced with toolchain-gated happy-path tests that assert ORT detects the Go/Pip project and resolves the declared dependency (`github.com/pkg/errors v0.9.1`; `requests==2.31.0`). Missing toolchain → skipped/aborted (JUnit 5 assumptions), never failed; present → must pass.
- **Toolchain gating helper**: new `TestToolchains.kt` in the testFixtures source set providing `goToolchainAvailable()` and `pythonInspectorAvailable()` probes; probes run the tool via `ProcessBuilder` with a timed `waitFor(timeout, unit)` and `destroyForcibly()` on timeout, returning `false` on any error, timeout, or non-zero exit; the gating mechanism itself gets an environment-independent unit test (a probe for a guaranteed-absent binary returns `false`).
- **Shared fixture wiring completed**: `ProjectFixture.kt` is relocated to the already-wired testFixtures source set so the DSL is consumable from both the `test` and `integrationTest` suites without duplication.

## Out of Scope

- Roadmap Phase 5 items 2-5.
- Deduplicating the duplicated `src/integrationTest` scaffold helpers (Phase 6 Finding #39).
- Go/Pip source download/normalization coverage.
- Production behavior changes (at most one testability seam).
- MCP tool metadata changes (`:updateToolsList` not required).
- No modification of `openspec/specs/` main specs — the deltas live only inside this change directory (sync/apply happens later, in a different workflow).

## Modified Capabilities

- `dependency-analysis`: two MODIFIED requirements — `Dependency Analysis Execution` (the supported package-manager factory selection is verified set-equal to ALL minus Unmanaged; a non-empty root with no supported manifests is rejected with the exact path-free message `projectRoot contains no supported projects`, with a Gradle positive control) and `Caching Dependency Results` (the cache key hashes only actual files — directory entries in `ManagedFileInfo` MUST NOT affect the key — and is invariant to input ordering).
- `test-harness`: one MODIFIED requirement — `Test Harness Fixture` (the DSL lives in the testFixtures source set and is consumable from both the `test` and `integrationTest` suites without duplication; the NPM builder writes a `package-lock.json` for every scaffolded package unless a test explicitly opts out via `skipLockFile()`) — and two ADDED requirements — `Multi-Ecosystem Analysis Coverage` (passing analyzer-level coverage for Gradle, NPM incl. workspaces, Maven, Cargo; NPM workspaces positive/negative; Go/Pip toolchain-gated happy paths) and `External Toolchain Gating` (JUnit 5 assumption gating; bounded probes; environment-independent probe unit coverage).

## Impact

- `src/test/kotlin/dev/rnett/sources/mcp/ProjectFixture.kt` → relocated to `src/testFixtures/kotlin/dev/rnett/sources/mcp/ProjectFixture.kt` (package `dev.rnett.sources.mcp`, API unchanged; `java-test-fixtures` already wired; `src/test` sees testFixtures automatically; `integrationTest` already consumes `testFixtures(project)`).
- `src/main/kotlin/dev/rnett/sources/mcp/DependencyAnalyzer.kt` — extract `internal fun supportedPackageManagers()`; `findProjectManagedFiles` calls it (refactor-only).
- `src/test/kotlin/dev/rnett/sources/mcp/DependencyAnalyzerTest.kt` — seam set-equality assertion, non-manifest-directory negative test, Gradle positive control.
- `src/test/kotlin/dev/rnett/sources/mcp/DependencyCacheServiceTest.kt` — new; the four cache-key properties.
- `src/testFixtures/kotlin/dev/rnett/sources/mcp/TestToolchains.kt` — new; toolchain probes plus the environment-independent probe unit test.
- `src/test/kotlin/dev/rnett/sources/mcp/DependencyAnalyzerIntegrationTest.kt` — NPM workspaces positive test; existing test renamed as the explicit negative; Go/Pip tests converted to gated happy paths.
- `src/integrationTest/kotlin/dev/rnett/sources/mcp/NormalizationIntegrationTest.kt` — the Go/Pip expected-failure tests replaced with gated happy paths.
- Tests — see the design's Verification Plan; final gate `./gradlew test integrationTest`.
