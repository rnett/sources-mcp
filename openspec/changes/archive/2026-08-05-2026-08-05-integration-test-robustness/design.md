# Design: Integration Test Robustness

## Scope & Design Intent

The archived `test-harness` change (`2026-04-02-test-harness`) was archived with all 13 tasks unchecked, yet three features are treated as "done": (a) the Unmanaged filter implemented at `DependencyAnalyzer.kt:164-168` but only indirectly covered by `DependencyAnalyzerTest.testAnalyzeEmptyDirectory` (an empty directory cannot discriminate the filter — any factory set yields an empty `ManagedFileInfo`); (b) the `file.isFile` guard implemented in `DependencyCacheService.calculateCacheKey` (`DependencyCacheService.kt:38-52`, hashing only when `file.isFile`) with no test constructing a `ManagedFileInfo` with a directory entry, so the skip branch never runs; (c) multi-ecosystem integration tests exist and pass for Gradle, NPM (single), Maven, and Cargo, but the Go and Pip tests ASSERT FAILURE (they pass only because the toolchain is absent) and NPM workspaces has only a failure test using `skipLockFile()` (violating the package-lock.json-per-sub-package mandate). The goal is to make all three "done" claims machine-verified by executable tests: direct assertions for the filter and guard, real passing multi-ecosystem coverage (Gradle, NPM incl. workspaces, Maven, Cargo, Go, Pip) with Go/Pip toolchain-gated, and completion of the shared-fixture wiring (the testFixtures source set is wired in `build.gradle.kts` but empty).

Non-goals (explicitly out of scope):
- Roadmap Phase 5 items 2-5.
- Deduplicating the duplicated `src/integrationTest` scaffold helpers (Phase 6 Finding #39).
- Go/Pip source download/normalization coverage.
- Production behavior changes (at most one testability seam).
- MCP tool metadata changes (`:updateToolsList` not required).

## Capability Delta Target

Deltas in two existing capabilities:
- `dependency-analysis` — two MODIFIED requirements: `Dependency Analysis Execution` and `Caching Dependency Results`.
- `test-harness` — one MODIFIED requirement (`Test Harness Fixture`) and two ADDED requirements (`Multi-Ecosystem Analysis Coverage`, `External Toolchain Gating`).

## Design (a): Unmanaged Filter Verification

Extract an internal seam in `DependencyAnalyzer.kt` (refactor-only):

```kotlin
internal fun supportedPackageManagers(): List<PackageManagerFactory> =
    PackageManagerFactory.ALL.values.filter { it.descriptor.id != "Unmanaged" }
```

`findProjectManagedFiles` calls the seam instead of inlining the filter expression. Direct unit assertion in `DependencyAnalyzerTest`: the seam returns a set equal to `PackageManagerFactory.ALL` minus the `Unmanaged` factory — with no hardcoded ecosystem list — plus a readability assertion that the suite still contains key ecosystem factories (e.g., Gradle, NPM, Maven, Cargo, Go, Pip). Behavioral negative test: a directory containing only non-manifest files (e.g., `README.txt`) throws `ProjectAnalysisException.NoSupportedProjects` with the exact message `projectRoot contains no supported projects`. Positive control: the same directory plus a `build.gradle` yields a detected Gradle project.

Rationale: the empty-directory test cannot discriminate the filter, so a direct seam assertion plus a non-manifest-directory negative and a manifest positive control close the coverage gap. The seam is `internal` (not public API); the change is refactor-only — the filter expression moves verbatim.

## Design (b): `file.isFile` Guard Verification

New `src/test/kotlin/dev/rnett/sources/mcp/DependencyCacheServiceTest.kt` calling `DependencyCacheService.calculateCacheKey` directly with `Analyzer.ManagedFileInfo` built from real `@TempDir` files and directories plus mockk-created `PackageManager` keys (stubbing only `descriptor.id`, which is all the key hashes). Four asserted properties:

1. **Directory entries skipped**: `key([files..., dirEntry]) == key([files...])`.
2. **Directory-only equivalence**: `key([dirEntry]) == key([])`.
3. **Content sensitivity**: changing a file's bytes changes the key.
4. **Order invariance**: a reversed file list produces the same key.

The empty-input baseline (`e3b0c442...`, the SHA-256 of empty input) is kept as regression context. Rationale: no existing test constructs a `ManagedFileInfo` with a directory entry, so the `file.isFile` skip branch never executes; these four properties pin the documented contract ("MUST only hash actual files, ignoring any directories") directly at the function boundary.

## Design (c): Ecosystem Coverage

**NPM workspaces positive test** in `DependencyAnalyzerIntegrationTest`: a root `npm { addWorkspace("packages/*") }` plus two `npmSubproject(...)` sub-packages WITHOUT `skipLockFile()` (the DSL already writes `package-lock.json` by default for the root and each sub-package). Assert analysis succeeds and `pkg1`/`pkg2` are detected as individual NPM projects (`id.type == "NPM"`). The existing failure test (`testNpmWorkspacesIntegration`) is renamed (e.g., `testNpmWorkspacesWithoutSubpackageLockFilesFail`) and kept as the explicit negative.

**Go/Pip**: replace all four expected-failure tests — `testGoModIntegration`, `testPipIntegration` (src/test) and `testGoAnalysisFailureBecauseMissingBinary`, `testPythonAnalysisFailureBecauseMissingInspector` (src/integrationTest) — with toolchain-gated happy-path tests: `Assumptions.assumeTrue(goToolchainAvailable())` / `Assumptions.assumeTrue(pythonInspectorAvailable())`, then assert ORT detects the Go/Pip project and resolves the declared dependency (`github.com/pkg/errors v0.9.1`; `requests==2.31.0`). Missing toolchain → skipped/aborted, never failed; present → must pass.

**New `TestToolchains.kt`** next to the fixture DSL in the testFixtures source set with the two probes. Probes run the tool via `ProcessBuilder` with a timed `waitFor(timeout, unit)` and `destroyForcibly()` on timeout (Invariant #18), returning `false` on any error, timeout, or non-zero exit. The gating mechanism itself gets an environment-independent unit test: a probe for a guaranteed-absent binary returns `false`.

## Decision D1: Relocate `ProjectFixture` to the testFixtures Source Set

Relocate `ProjectFixture.kt` to `src/testFixtures/kotlin/dev/rnett/sources/mcp/` (package `dev.rnett.sources.mcp`, API unchanged). `java-test-fixtures` is already wired in `build.gradle.kts` (`testFixturesApi(project)` plus the ORT/JUnit/mockk dependencies); `src/test` sees testFixtures automatically; the `integrationTest` suite already consumes `testFixtures(project)`. Task 1 is therefore a pure relocation verified by compilation — `compileTestKotlin` and `compileIntegrationTestKotlin` green with no test edits.

Alternatives considered: leaving the DSL in `src/test` and duplicating helpers into `integrationTest` (rejected — it perpetuates the duplication flagged as Phase 6 Finding #39) and moving it into a separate Gradle module (rejected — overkill when the testFixtures source set is already wired).

## Decision D2: Go/Pip Toolchain Gating via JUnit 5 Assumptions

Gated via JUnit 5 assumptions (not hard-required — no CI configuration exists in the repo; not status-quo tolerance — a test that always asserts failure verifies nothing and breaks if the toolchain is later installed). Acceptance requires: (1) at least one recorded passing run of the enabled Go/Pip happy path, (2) documented enablement steps (install Go; `pip install python-inspector`), and (3) a flagged follow-up to provision both toolchains in CI.

## Decision D3: NPM Workspace Lockfiles Mandatory per Sub-Package

A `package-lock.json` per sub-package is mandatory (project mandate, archived spec scenario, and ORT behavior); the DSL emits lockfiles by default and the positive test must NOT call `skipLockFile()`. A sub-package omitting its lockfile remains the explicit negative (`ProjectAnalysisFailedException`).

## Service & Test Changes (Architecture)

- `src/testFixtures/kotlin/dev/rnett/sources/mcp/ProjectFixture.kt` — relocated unchanged (API identical).
- `src/testFixtures/kotlin/dev/rnett/sources/mcp/TestToolchains.kt` — new; `goToolchainAvailable()`, `pythonInspectorAvailable()`.
- `src/main/kotlin/dev/rnett/sources/mcp/DependencyAnalyzer.kt` — `supportedPackageManagers()` seam (refactor-only).
- `src/test/kotlin/dev/rnett/sources/mcp/DependencyAnalyzerTest.kt` — seam set-equality + readability assertion, non-manifest-directory negative test, Gradle positive control.
- `src/test/kotlin/dev/rnett/sources/mcp/DependencyCacheServiceTest.kt` — new; the four cache-key properties.
- `src/test/kotlin/dev/rnett/sources/mcp/DependencyAnalyzerIntegrationTest.kt` — NPM workspaces positive; renamed negative; Go/Pip gated happy paths.
- `src/integrationTest/kotlin/dev/rnett/sources/mcp/NormalizationIntegrationTest.kt` — the Go/Pip expected-failure tests replaced by gated happy paths.

## Verification Plan

Always-run new tests on every `./gradlew test`:
- Factory set-equality (seam == ALL minus Unmanaged) + readability assertion.
- Non-manifest-directory rejection with the exact message + Gradle positive control.
- The four cache-key properties (`DependencyCacheServiceTest`).
- Toolchain-probe mechanism test (guaranteed-absent binary → false).
- NPM workspaces positive and negative.

Gated tests are skipped by default and must pass when enabled, with at least one recorded enabled passing run. Full-suite gate: `./gradlew test integrationTest`. No production behavior change (refactor-only seam). Spec parity — every SHALL/MUST clause maps to at least one named test:
- "supported factory selection set-equal to ALL minus Unmanaged" → `DependencyAnalyzerTest` seam set-equality assertion.
- "non-empty root with no supported manifests rejected with the exact path-free message; Unmanaged must not report a project" → non-manifest-directory negative test; Gradle positive control.
- "cache key hashes only actual files; directory entries must not affect the key" → `DependencyCacheServiceTest` properties 1-2.
- "cache key invariant to input ordering" → `DependencyCacheServiceTest` property 4.
- "DSL lives in testFixtures, consumable from both suites" → Task 1 compilation gates; all fixture-based tests.
- "NPM builder writes package-lock.json unless skipLockFile()" → NPM workspaces positive and negative tests.
- "passing multi-ecosystem coverage" → the retained Gradle/NPM/Maven/Cargo integration tests plus the new workspace/Go/Pip tests.
- "Go/Pip gated on JUnit 5 assumptions; never failed when the toolchain is absent; assert success when present" → the four converted gated tests.
- "probe bounds subprocess; returns false on error/timeout/non-zero exit" → `TestToolchains` implementation plus the probe mechanism unit test.

## Risks / Trade-offs

- [Go/Pip gated tests will be skipped wherever the toolchain is absent — including CI unless provisioned] → D2 records an enabled passing run and enablement steps and flags CI provisioning as an external follow-up (Q1).
- [NPM workspace analysis might require the npm CLI despite A1] → Task 5 contingency: apply the D2 gating pattern rather than weakening the assertions.
- [Exact ORT project-type identifiers, `go.mod` sufficiency, and the python-inspector probe command/version are unverified until implementation] → Q2: the spec is phrased behaviorally; the implementer pins exact values empirically.
- [Relocation could break compilation if a fixture helper references test-scoped dependencies] → Task 1 acceptance requires `compileTestKotlin` and `compileIntegrationTestKotlin` green without test edits; testFixtures already depends on the ORT/JUnit/mockk artifacts the DSL uses.

## Open Questions & Assumptions

- Q1 (external follow-up): there is no CI configuration in the repo; unless CI provisions Go and python-inspector, the gated tests will be skipped there — CI provisioning is tracked as an external follow-up.
- Q2 (implementation-time, non-blocking): the exact ORT project-type identifiers for Go/Pip results, whether Go analysis needs more than `go.mod`, and the exact python-inspector probe command/version — the spec is phrased behaviorally and the implementer pins exact values empirically.
- Q3 (out of scope): whether ORT supports Go/Pip source downloading — relevant only to future normalization coverage.
- A1: NPM analysis requires no npm CLI (current tests pass unprovisioned).
- A2: `java-test-fixtures` makes testFixtures visible to `src/test` automatically; `integrationTest` already consumes `testFixtures(project)` — Task 1 is a pure relocation verified by compilation.
- A3: the Power Assert plugin is currently commented out in `build.gradle.kts`; new tests follow the live convention (kotlin.test assertions + JUnit 5); re-enabling Power Assert is out of scope.
