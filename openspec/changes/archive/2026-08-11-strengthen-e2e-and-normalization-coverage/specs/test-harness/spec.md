## MODIFIED Requirements

### Requirement: Protocol, Configuration & Safety E2E Coverage

The integration suite SHALL include end-to-end coverage for MCP protocol output, ORT configuration discovery, and safety invariants. 

#### Scenario: show_active_config protocol output (P1)
- **WHEN** the `show_active_config` MCP tool is exercised end-to-end through the protocol
- **THEN** it SHALL return structured output with stable fields

#### Scenario: ORT configuration discovery (P2)
- **WHEN** a fixture provides an `.ort.yml` and/or sets `ORT_CONFIG_DIR`
- **THEN** sync/analyze SHALL observe the provided ORT configuration

#### Scenario: Secret handling — DROPPED (user decision)
- **WHEN** secret-like values are present in a sync/analyze flow
- **THEN** no secret-redaction e2e test is required in this change; implementations SHOULD avoid emitting raw secrets in user-visible output where feasible, but no automated e2e redaction test is mandated

#### Scenario: Manifest deserialization safety through a real flow (P4)
- **WHEN** a `manifest.json` or similar on-disk artifact is deserialized through the REAL sync/check flow and contains a UNC path, an overlong path, or a non-absolute-local path
- **THEN** the value SHALL be rejected
- **AND** error output SHALL contain NO client-visible absolute filesystem paths

## ADDED Requirements

### Requirement: Full-Path Assertion Helper Contract

`FullPathHelper` SHALL expose `assertFullPathWithFullNormalization` with single canonical signature (existing single-step helper `assertSingleStep(projectRoot, homeDir, expectedProjectType, expectedPackagePredicate)` RETAINED unchanged):

```kotlin
fun assertFullPathWithFullNormalization(
  projectRoot: Path,
  homeDir: Path? = null,           // NO IO in default args; effective homeDir/env derived INSIDE the body in a single try-finally (per #15), guard-validated per #17
  environment: SourcesMcpEnvironment? = null,
  expectedProjectType: String? = null,
  expectedDeps: Set<Identifier>? = null,
  expectedPackagePredicate: ((Package) -> Boolean)? = null,
  parallelism: Int = 4,
  extraChecks: (FullPathResult) -> Unit = {}
): FullPathResult

data class FullPathResult(
  val casKey: String,           // MUST satisfy casKey.startsWith("norm-v1-")
  val casRoot: Path,            // CAS materialized directory
  val viewRoot: Path,           // view directory containing junctions
  val manifest: ViewManifest,   // existing production manifest type (ViewManifest), parsed from manifest.json, guard-validated per #17
  val indexEntryPaths: List<String>  // filesystem-derived — listIndexEntryPaths(viewDir) = Files.walk(viewDir.resolve("index")).filter { Files.isRegularFile(it) }.map { viewDir.relativize(it).toString() }.toList(); fallback: manifest.dependencies.map { it.id.toCoordinates() } via CasStore if no index dir (real ViewManifest has NO indexEntries/relativePath — ViewModels.kt:42-53)
)
```

It SHALL wire exactly 7 prod steps in order: ExtractionFlatten → MonorepoIsolation → GlobalPruning → EcosystemDetection → VcsBlacklist → TargetedPruning → StructuralReorganization,
SHALL assert `casKey.startsWith("norm-v1-")` via Power Assert, verify view junctions point into CAS and `manifest.json` exists,
SHALL thread parallelism to downloadSources/normalization per design D-Parallelism — `DependencySourcesDownloader(parallelism: Semaphore(parallelism))` + `PipelineNormalizationService(parallelism via flatMapMerge(parallelism))` + `SourcesViewService(parallelism: Semaphore)` (#14 + #20; NOT #29),
SHALL construct the environment per design D-Env (from homeDir when not supplied) inside the single try-finally. At least one of `expectedDeps`/`expectedPackagePredicate` must be asserted when supplied. `assertFullPathWithFullNormalization` SHALL support VCS-only packages via `VcsInfo(type = VcsType.GIT, url, revision)` with no manager file (with an empty marker file in the project root used as discovery scaffolding if `findManagedFiles` requires a managed file).

`FullPathHelper` and all new `*SyncIntegrationTest` SHALL satisfy #14, #17, #18, #20, #21, #24, #25, #29. All `sync()` paths within `FullPathHelper` SHALL call `findManagedFiles()` exactly once per `sync()` — `val managedFiles: Analyzer.ManagedFileInfo = findProjectManagedFiles(projectRoot)` ONCE at helper entry (ORT `Analyzer.findManagedFiles` returns a SINGLE `Analyzer.ManagedFileInfo`, and `DependencyAnalyzer.findProjectManagedFiles` returns a single `Analyzer.ManagedFileInfo` — DependencyAnalyzer.kt:24, 158–210) — and share that single value via the `analyzeWithManagedFiles`/`syncWithManagedFiles` overloads, pinned to these EXACT signatures:
```kotlin
suspend fun syncWithManagedFiles(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo, scopes: Set<String> = emptySet(), mode: SyncMode = SyncMode.CACHED, options: DependencyRequestOptions = DependencyRequestOptions()): SessionView
fun analyzeWithManagedFiles(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo, options: DependencyRequestOptions = DependencyRequestOptions(), force: Boolean = false, scopes: Set<String> = emptySet(), sessionId: String? = null): AnalyzeResult
```
Neither overload SHALL call `findManagedFiles`/`findProjectManagedFiles` internally (#29). `syncWithManagedFiles` SHALL thread `scopes` into `ViewCacheKey.create(projectRoot, scopes)` and `scopeFilterService.filterPackagesByScopes(..., scopes)` (mirrors the real `SourcesViewService.sync`); `analyzeWithManagedFiles(..., options, force, scopes, sessionId)` SHALL skip the internal `findProjectManagedFiles` step (mirrors `DependencyAnalyzer.analyzeDependencies`). Verification SHALL include a test asserting the parallelism limit is honored (Semaphore permit count — owned by task T-V1) and a test that `createDirectories()` is inside try-scope (#15 — owned by task T-V2).

`assertIsolation` SHALL be pinned to a single signature: `assertIsolation(casKeys: Set<String>, casRoots: List<Path>, viewRoot: Path, manifests: List<ViewManifest>)` with the invariant `casKeys.size == casRoots.size == manifests.size` else `IllegalArgumentException` — N is implicit in the collection sizes (no `(N, ...)` parameter form). `isJunctionOrSymlink` SHALL be pinned as `isJunctionOrSymlink(p: Path): Boolean = try { Files.isSymbolicLink(p) || (Files.isOther(p) && canonicalTargetOrNull(p) != null) } catch (IOException) { false }` and `canonicalTargetOrNull(p): Path? = try { p.toRealPath() } catch (IOException) { null }` (no throw); Windows behavior: junctions report `Files.isOther`; the canonical target is compared via `toRealPath()` after `Path.normalize()`. `ViewManifest` SHALL be the existing production manifest type — `dev.rnett.sources.mcp.ViewManifest`, defined in `src/main/kotlin/dev/rnett/sources/mcp/ViewModels.kt` (Phase 0.1 §0.1 confirms/cites it; NOT `model/ViewManifest.kt`) — parsed from `manifest.json`, guard-validated per #17.

#### Scenario: Full-path helper wires the full pipeline
- **WHEN** a test calls `assertFullPathWithFullNormalization`
- **THEN** it SHALL run `findManagedFiles` → `downloadSources` → the seven-step `PipelineNormalizationService` in production order → view directory
- **AND** it SHALL assert every CAS key starts with `norm-v1-`
- **AND** it SHALL assert view junctions and `manifest.json` invariants

#### Scenario: Single-step helper remains for unit step tests
- **WHEN** a unit test exercises an individual normalization step
- **THEN** it SHALL use the existing single-step helper `assertSingleStep(projectRoot, homeDir, expectedProjectType, expectedPackagePredicate)` (RETAINED unchanged)
- **AND** the single-step helper SHALL NOT be used for FullPath/EndToEnd e2e claims (marked `@Deprecated` for e2e use)

### Requirement: Sync E2E CAS/View Assertions

`SourcesViewServiceIntegrationTest` sync e2e tests SHALL assert a fixture-specific dependency-count threshold, the `norm-v1-` CAS-key prefix, and a view junction count matching the CAS entry.

#### Scenario: Sync e2e dependency count threshold
- **WHEN** the Gradle sync e2e fixture (with transitive dependencies) is exercised
- **THEN** `dependencies.size` SHALL be at least the fixture-specific threshold (e.g., >= 3 for the Gradle fixture with transitive deps), proving transitive dependencies are not lost

#### Scenario: Sync e2e CAS/view invariants
- **WHEN** a sync e2e asserts the CAS and view
- **THEN** every CAS key SHALL start with `norm-v1-`
- **AND** the view junction count SHALL match the CAS entry

### Requirement: Normalization Golden Coverage

New normalization golden tests SHALL cover Go and Python pruning (Python conditional on toolchain), the ecosystem-detection priority matrix, structural-reorganization edge cases, and monorepo-KMP deduplication metadata. Golden fixtures SHALL be committed at the canonical paths `src/integrationTest/resources/normalization/golden/python-pruning/python-dist-prunable.tree`, `src/integrationTest/resources/normalization/golden/python-pruning/python-dist-retained.tree`, `src/integrationTest/resources/normalization/golden/go-sum-prunable/go-sum-prunable.tree`, `src/integrationTest/resources/normalization/golden/go-sum-prunable/go-sum-retained.tree` and SHALL be loaded via `javaClass.getResource("/normalization/golden/python-pruning/python-dist-prunable.tree")` (and the corresponding resource paths).

#### Scenario: Go and Python pruning golden coverage
- **WHEN** a Go fixture is normalized
- **THEN** the golden `.tree` diff SHALL be byte-exact and `go.sum` SHALL NOT be treated as source when `isPrunable(casRoot.resolve("go.sum"), casRoot)`; otherwise the golden `go-sum-retained.tree` documents the retained case
- **AND** a Python golden SHALL prune conditionally (skipped/gated when python-inspector is unavailable)

#### Scenario: Ecosystem-detection priority matrix
- **WHEN** multiple manifests are present (e.g., `package.json` vs `requirements.txt` vs `go.mod`)
- **THEN** the ecosystem-detection priority matrix SHALL be asserted in a unit test

#### Scenario: Structural-reorganization edge cases
- **WHEN** structural reorganization runs on edge-case fixtures
- **THEN** `+src/main/resources` SHALL be preserved, empty-directory pruning SHALL be idempotent, and symlinks SHALL be handled

#### Scenario: Monorepo-KMP deduplication metadata
- **WHEN** a KMP monorepo (`jvm`, `js(IR)`, `wasmWasi`) is normalized
- **THEN** the deduplication metadata SHALL be exact — content map plus `norm-v1-` key — with no suffix leakage

### Requirement: Bare-Git Fixture

`bareGitFixture(url: String = <default https url>, revision: String = <pinned 40-char SHA>)` SHALL return a `ProjectFixture` rooted at an empty temp `projectRoot` directory with `Identifier(type = "Git", ...)` and `VcsInfo(type = VcsType.GIT, url, revision, path = "")`. The default `revision` SHALL be a pinned 40-char SHA to avoid flake from a moving branch head, and the fixture SHALL be driven through `assertFullPathWithFullNormalization`.

#### Scenario: Bare-git fixture drives a VCS-only full-path sync
- **WHEN** a bare-git test uses `bareGitFixture(url, revision)`
- **THEN** the fixture SHALL root at an empty temp `projectRoot` and expose an `Identifier(type = "Git", ...)` plus `VcsInfo(type = VcsType.GIT, url, revision, path = "")` with a pinned 40-char revision
- **AND** it SHALL be driven through `assertFullPathWithFullNormalization(projectRoot, expectedPackagePredicate = { it.id.type == "Git" })`
- **AND** IF `findManagedFiles` requires a managed file, the fixture SHALL place an empty marker file in `projectRoot` as discovery scaffolding while still exercising the Git `VcsDownloader` path
