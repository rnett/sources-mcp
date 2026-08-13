# E2E Coverage Spec

## Purpose

Defines the supported E2E ecosystem matrix and the CI toolchain-availability contract for verifying full-path resolution (detect → download → CAS-normalize) across all promoted ecosystems.

## Requirements

### Requirement: Supported E2E Ecosystem Matrix

The system SHALL maintain an authoritative matrix of E2E resolution support levels: Full E2E, Analysis-Only, Deferred-Blocked, Deferred-macOS, and Deferred-later-easy. The taxonomy SHALL be: Full E2E — baseline Gradle, Maven, NPM, Cargo plus the add-now Go, Bundler, Composer, Pub, SBT, and Stack once their full-path integration tests land and the `git`/VCS download mechanism (a pure `git+https` URL with no package manager, via ORT `VcsDownloader`) once the bare-git FullPath integration test lands — `git` denotes download-mechanism coverage ORTHOGONAL to package-manager ecosystems: it reuses the same seven-step pipeline, `norm-v1-` CAS keys, and FullPath helper, and does NOT introduce a new ecosystem taxonomy category; Analysis-Only — Python/PIP (existing analysis-only integration test; full download+CAS promotion blocked until `self-contained-tool-provisioning` / ORT #12279); Deferred-Blocked — NuGet, Mix, ReBar3, Bazel (no coverage claim; require helper binaries via `self-contained-tool-provisioning`); Deferred-macOS — Carthage, CocoaPods, SwiftPM; Deferred-later-easy — Bower (overlaps the NPM/JS toolchain), Conan (download support experimental), Gleam (download support unknown). The matrix SHALL NOT claim "all ecosystems except Unmanaged". Promoting an ecosystem to "Full E2E" SHALL require successful detect → download → CAS-normalize integration tests. A test named *FullPath* or *EndToEnd* SHALL exercise the full pipeline — `findManagedFiles` → `downloadSources` → the seven-step `PipelineNormalizationService` in production step order → view directory (junctions + `manifest.json`) — and SHALL assert that every CAS key starts with `norm-v1-`; a single-step abbreviated pipeline SHALL NOT be treated as FullPath. Normalization e2e assertions SHALL be non-vacuous: when a normalization e2e asserts CAS content it SHALL assert a deterministic count/presence (a hoisted file at the CAS root, conditional pruned-directory absence) and SHALL NOT use a disjunction (`a || b`) in which both sides can be vacuously true; golden `.tree` diffs SHALL be byte-exact. The suite SHALL assert absence of ecosystem-specific noise after full normalization: Bundler `vendor/`/`bundle`, Composer `vendor/`, Pub `.dart_tool/`, sbt `target/`, Stack `.stack-work/`, Go `go.sum` not treated as source when prunable (conditional); NPM `dist/` absence is conditional on prunability.

#### Scenario: Full E2E promotion
- **WHEN** an ecosystem is promoted to Full E2E (e.g., Go, Bundler, Composer, Pub, SBT, Stack)
- **THEN** it SHALL have integration coverage for the complete resolution path and assert correct CAS normalization

#### Scenario: Python remains Analysis-Only
- **WHEN** the supported-e2e matrix is consulted for Python/PIP
- **THEN** it SHALL be listed as Analysis-Only with its existing analysis-only integration test
- **AND** it SHALL NOT be claimed as Full E2E until promotion is unblocked by `self-contained-tool-provisioning` / ORT #12279

#### Scenario: Deferred-Blocked ecosystems carry no coverage claim
- **WHEN** the supported-e2e matrix is consulted for NuGet, Mix, ReBar3, or Bazel
- **THEN** they SHALL be listed as Deferred-Blocked pending helper binaries via `self-contained-tool-provisioning`
- **AND** they SHALL NOT claim analysis-only or full e2e coverage

#### Scenario: Deferred-later-easy ecosystems
- **WHEN** the supported-e2e matrix is consulted for Bower, Conan, or Gleam
- **THEN** they SHALL be listed as Deferred-later-easy with their rationale: Bower overlaps the NPM/JS toolchain (low incremental value); Conan download support is experimental (analysis-first later); Gleam download support is unknown (spike later)

#### Scenario: FullPath tests exercise the full pipeline
- **WHEN** a test is named *FullPath* or *EndToEnd*
- **THEN** it SHALL exercise `findManagedFiles` → `downloadSources` → the seven-step `PipelineNormalizationService` in production order → view directory (junctions + `manifest.json`)
- **AND** it SHALL assert every CAS key starts with `norm-v1-`
- **AND** a single-step abbreviated pipeline SHALL NOT qualify as FullPath

#### Scenario: Normalization assertions are non-vacuous
- **WHEN** a normalization e2e asserts CAS content
- **THEN** it SHALL assert a deterministic count/presence — a hoisted file at the CAS root and conditional pruned-directory absence
- **AND** it SHALL NOT use an `a || b` disjunction in which both sides can be vacuously true
- **AND** golden `.tree` diffs SHALL be byte-exact

#### Scenario: Per-ecosystem noise is removed after full normalization
- **WHEN** a full normalization e2e runs for Bundler, Composer, Pub, SBT, Stack, Go, or NPM
- **THEN** the suite SHALL assert absence of ecosystem-specific noise — Bundler `vendor/`/`bundle`, Composer `vendor/`, Pub `.dart_tool/`, sbt `target/`, Stack `.stack-work/`
- **AND** WHEN the fixture `package.json` satisfies `prunable(dist) := evaluate isPrunable(distPath, distDir)` — pinned as `fun isPrunable(distPath: Path, distDir: Path): Boolean = distPath.normalize().toString().replace('\\','/').trimStart('/').startsWith(distDir.normalize().toString().replace('\\','/').trimStart('/')+"/", ignoreCase=isWindows)`; for the CAS assertion `distDir = casRoot.resolve("dist")`; for the pre-check `distDir = projectRoot.resolve("dist")` (both pinned); the fixture `package.json` SHALL declare that `dist/` is NOT reachable — `files[]` does not list a `"dist"` entry, `main`/`bins`/`exports` do not resolve to a path whose normalized prefix is `"dist/"`, and `.npmignore` does not whitelist `"dist/"` — THEN after `FullPathHelper.assertFullPathWithFullNormalization()` the CAS entry SHALL NOT contain `dist/` — verified by BOTH `Files.notExists(casRoot.resolve("dist"))` AND `indexEntryPaths.none { it.contains("/dist/") }`. A negative counter-fixture where `prunable(dist)==false` SHALL assert `Files.isDirectory(casRoot.resolve("dist"))`. The two committed golden fixtures SHALL be `src/integrationTest/resources/normalization/golden/python-pruning/python-dist-prunable.tree` and `src/integrationTest/resources/normalization/golden/python-pruning/python-dist-retained.tree` (retained = `prunable(dist)==false`); the Go fixtures SHALL be `src/integrationTest/resources/normalization/golden/go-sum-prunable/go-sum-prunable.tree` and `src/integrationTest/resources/normalization/golden/go-sum-prunable/go-sum-retained.tree`; all SHALL be loaded via `javaClass.getResource("/normalization/golden/python-pruning/python-dist-prunable.tree")` (and the corresponding resource paths), verified via `materialize()` golden `.tree` diff (byte-exact), and Phase 0.1 SHALL validate/create these fixture `.tree` files.
- **AND** WHEN a Go fixture contains `go.sum` at repo root, THEN after GlobalPruning+TargetedPruning (within FullPath) `go.sum` pruning is CONDITIONAL: if `isPrunable(casRoot.resolve("go.sum"), casRoot)` — with `isPrunable` pinned as `fun isPrunable(distPath: Path, distDir: Path): Boolean = distPath.normalize().toString().replace('\\','/').trimStart('/').startsWith(distDir.normalize().toString().replace('\\','/').trimStart('/')+"/", ignoreCase=isWindows)` — then `go.sum` SHALL NOT be treated as source, verified by `Files.notExists(casRoot.resolve("go.sum"))` AND `indexEntryPaths.none { it == "go.sum" }` AND `Files.notExists(viewRoot.resolve("go.sum"))`; otherwise the golden `go-sum-retained.tree` documents the retained case (both goldens retained).

### Requirement: Go Full Download is Ungated with Egress-Gated Fallback; Python Remains Analysis-Only

The Go e2e test SHALL exercise full download → CAS → view (`downloadSources` → `PipelineNormalizationService` → view junctions + manifest) WITHOUT an `assumeTrue` skip, by running `go mod tidy` under TestToolchains (invariants #18/#21). UNLESS the canonical preflight egress probe fails — `withContext(Dispatchers.IO){ val proc = ProcessBuilder("curl","--max-time","5","https://proxy.golang.org/direct").start(); try { if(!proc.waitFor(6, TimeUnit.SECONDS)){ proc.destroyForcibly(); false } else proc.exitValue()==0 } catch(e: CancellationException){ proc.destroyForcibly(); throw e } }`, invoked at the TEST ENTRY (first line of each Go `*FullPath*SyncIntegrationTest` and `*FullPathGatedFallbackSyncIntegrationTest`), NOT inside the helper (#18/#21/#25); success predicate `exitCode==0`; failure on timeout, `IOException`, or `exitCode!=0`; if curl is absent on Windows (`TestToolchains.isToolAvailable("curl")==false`) gate as if the probe failed; same predicate on local and CI — THEN it SHALL be gated behind `TestToolchains.goAvailable()` with skip reason "CI network policy blocks go mod download". Gate separation: `if(!egressProbeSuccess) assumeTrue(false, "go egress gated — fallback path")` is INDEPENDENT of `TestToolchains.goAvailable()`, which remains a SECOND gate; `go mod tidy` uses a separate `waitFor(60, SECONDS)` + `destroyForcibly()` on `Dispatchers.IO` with pinned distinct constants `GO_MOD_TIDY_TIMEOUT=60s` vs `EGRESS_PROBE_TIMEOUT=6s`. The gated fallback test class SHALL be named `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`, and is EXCLUDED from FullPath coverage (see Requirement: FullPath Coverage Accounting). The ungated path remains primary; gated path is fallback-only. Python/PIP full-path e2e SHALL remain explicitly deferred behind ORT #12279, with its tests staying Analyzer-only, gated by `pythonInspectorAvailable`, and carrying a TODO marker referencing the blocker.

#### Scenario: Go FullPath runs ungated with egress-gated fallback and covers CAS/view
- **WHEN** the Go full-path e2e test runs and the canonical preflight egress probe succeeds — `withContext(Dispatchers.IO){ val proc = ProcessBuilder("curl","--max-time","5","https://proxy.golang.org/direct").start(); try { if(!proc.waitFor(6, TimeUnit.SECONDS)){ proc.destroyForcibly(); false } else proc.exitValue()==0 } catch(e: CancellationException){ proc.destroyForcibly(); throw e } }` at the test entry (#18/#21/#25)
- **THEN** it SHALL NOT be skipped via `assumeTrue` and SHALL run `go mod tidy` under TestToolchains (invariants #18/#21)
- **AND** it SHALL assert the full download → CAS → view path with `norm-v1-` CAS keys
- **AND** WHEN the canonical preflight egress probe fails, it SHALL be gated behind `TestToolchains.goAvailable()` with skip reason "CI network policy blocks go mod download" — via `if(!egressProbeSuccess) assumeTrue(false, "go egress gated — fallback path")`, INDEPENDENT of `TestToolchains.goAvailable()` (a SECOND gate); the gated fallback test class SHALL be named `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`, and is EXCLUDED from FullPath coverage (see Requirement: FullPath Coverage Accounting)
- **AND** the ungated path remains primary; the gated path is fallback-only

#### Scenario: Python FullPath is deferred behind ORT #12279
- **WHEN** a Python/PIP e2e test is authored
- **THEN** it SHALL remain Analyzer-only and gated by `pythonInspectorAvailable`
- **AND** it SHALL carry a TODO marker referencing `self-contained-tool-provisioning` / ORT #12279
- **AND** it SHALL NOT claim full download + CAS coverage

### Requirement: Workspace/KMP Isolation is CAS/View-Level

npm workspaces and multi-module Gradle isolation tests SHALL assert distinct CAS directories per subproject and view-junction isolation, not merely Analyzer graph shape; the real KMP test SHALL assert ORT resolution of all three targets when the Kotlin toolchain is available, with a DSL-text fallback otherwise.

For fixtures with N subprojects (N=2 npm workspaces, N≥2 multiModuleGradle, N=3 realKmp): (a) Existence: `Files.isDirectory(casRoot_i)` for each i 1..N; (b) Distinctness: `casKey_i != casKey_j` for all i≠j; (c) Manifest cardinality: `manifest.entries.size == N` with each entry `casKey == casKey_i`; (d) Junction parity: `Files.list(viewRoot).filter{isJunctionOrSymlink}.count()==N` AND each junction canonical target == `casRoot_i`; (e) No leakage: no junction target outside the CAS store and no extra junctions beyond manifest entries. All five SHALL be asserted together; (b) without (a) SHALL NOT satisfy. For realKmp, if `TestToolchains.kmpAvailable()==false`, fallback DSL-text assertions run; the fallback test SHALL be named `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")` and carry the comment `// COVERAGE:fallback-not-counted`, and SHALL NOT call `assertIsolation` — it is EXCLUDED from FullPath coverage (see Requirement: FullPath Coverage Accounting).

#### Scenario: NPM workspace CAS/view isolation
- **WHEN** the npm workspaces isolation test runs a full sync
- **THEN** each subproject SHALL resolve to a distinct CAS directory
- **AND** the view junctions SHALL be isolated with no cross-subproject junction leakage
- **AND** the CAS/view isolation SHALL satisfy all five measurable predicates (a)–(e) for N=2

#### Scenario: Multi-module Gradle CAS/view isolation
- **WHEN** the multi-module Gradle isolation test runs a full sync
- **THEN** each module SHALL resolve to a distinct CAS directory
- **AND** the view junctions SHALL be isolated
- **AND** the CAS/view isolation SHALL satisfy all five measurable predicates (a)–(e) for N≥2

#### Scenario: Real KMP ORT resolution with toolchain fallback
- **WHEN** the Kotlin toolchain is available
- **THEN** the real KMP test SHALL assert ORT resolves dependencies for `jvm()`, `js(IR)`, and `wasmWasi` and SHALL assert CAS isolation via all five measurable predicates (a)–(e) for N=3
- **AND** when the toolchain is unavailable, it SHALL fall back to the DSL text assertion instead of failing
- **AND** WHEN the toolchain is unavailable, the fallback test SHALL be named `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")` and carry the comment `// COVERAGE:fallback-not-counted`, and SHALL NOT call `assertIsolation` — it is EXCLUDED from FullPath coverage (see Requirement: FullPath Coverage Accounting)

### Requirement: Supplementary/Direct-Transitive Semantics

Supplementary build-dependency e2e SHALL assert at least one dependency with `isSupplementary` plus the expected supplementary id; direct-vs-transitive e2e SHALL assert both transitive and non-transitive dependencies with a direct count of at least 2.

#### Scenario: Supplementary build-dependency assertion
- **WHEN** a Gradle project with plugins or a Maven project with extensions is exercised
- **THEN** the e2e SHALL assert at least one dependency reports `isSupplementary`
- **AND** it SHALL assert the expected supplementary id (wagon-ssh for Maven; buildSrc/plugin id for Gradle)

#### Scenario: Direct vs transitive classification assertion
- **WHEN** a fixture contains both direct and transitive dependencies
- **THEN** the e2e SHALL assert at least one `isTransitive` dependency and at least one non-transitive dependency
- **AND** the direct dependency count SHALL be at least 2

### Requirement: FullPath Coverage Accounting

FullPath coverage for a run SHALL be the set of tests tagged `@Tag("full-path-coverage")` AND named `*FullPath*SyncIntegrationTest` that wire the 7 steps, assert casKey `norm-v1-` prefix, view junctions, and non-empty manifest, MINUS the tests tagged `@Tag("gated-fallback")`. Fallback tests MUST use the single pinned suffix `*FullPathGatedFallbackSyncIntegrationTest` and be annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`. CI SHALL count `@Tag("full-path-coverage")` tests via the Gradle task `countFullPathCoverage` (type Exec, dependsOn `integrationTest`) running the new script `scripts/count-full-path.sh [--expected N] [--results-dir ...]`: it counts `executed = @Tag("full-path-coverage")` tests where JUnit `executed == true` (NOT discovered / skipped-by-`assumeTrue`), writes `build/coverage/full-path-count.json` shaped `{ "executed": int, "skipped": int, "gatedFallback": int, "threshold": int }`, and fails when `executed < 9` OR `executed != expectedCoveredInThisRun`; it runs with `--info` logging. `expectedCoveredInThisRun` SHALL equal the count of executed `@Tag("full-path-coverage")` cases in the integrationTest run, with this precedence: (1) `-PfullPathExpectedCount` / `FULL_PATH_EXPECTED` env if supplied; else (2) parsed `build/test-results/integrationTest/TEST-*.xml` testcase count; else (3) `grep -r '@Tag("full-path-coverage")'` over the integrationTest sources — the Gradle task SHALL pass the property to the script. CI runs `countFullPathCoverage` after `integrationTest` and runs the script twice (with/without `--exclude-tag gated-fallback`), failing if the two counts are equal.

#### Scenario: Coverage count is machine-checkable
- **WHEN** a FullPath coverage claim is made for a run
- **THEN** it SHALL be computed as the set of `@Tag("full-path-coverage")` tests named `*FullPath*SyncIntegrationTest` that wire the 7 steps, assert `norm-v1-` CAS-key prefix, view junctions, and a non-empty manifest, MINUS the tests tagged `@Tag("gated-fallback")`
- **AND** tests in the gated fallback (suffix `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`) SHALL be EXCLUDED from the count
- **AND** CI SHALL count `@Tag("full-path-coverage")` tests via `countFullPathCoverage`/`scripts/count-full-path.sh` (`executed == true`, NOT discovered / skipped-by-`assumeTrue`), writing `build/coverage/full-path-count.json` (`{ "executed": int, "skipped": int, "gatedFallback": int, "threshold": int }`), failing when `executed < 9` or `executed != expectedCoveredInThisRun`, running after `integrationTest` with `--info` logging
- **AND** the new test `FullPathCoverageExclusionVerificationTest` SHALL assert `countWithExclude == countWithoutExclude - gatedFallback && gatedFallback >= 1` else fail
- **AND** CI SHALL run the script twice (with/without `--exclude-tag gated-fallback`) and fail if the two counts are equal
- **AND** the realKmp fallback test SHALL be named `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`, carry the comment `// COVERAGE:fallback-not-counted`, and SHALL NOT call `assertIsolation`

### Requirement: Bare-Git VCS Download Coverage

The suite SHALL include a dedicated bare-git VCS download e2e test that resolves a pure `git+https` source with no package manager through the full pipeline — `findManagedFiles` → `downloadSources` (ORT Git `VcsDownloader`) → the seven-step `PipelineNormalizationService` in production order → view directory (junctions + `manifest.json`) — and SHALL assert a `norm-v1-` CAS key, absence of `.git` (and `.git/objects`, `.git/HEAD`) in both CAS and view, view-junction linkage, and non-empty `indexEntryPaths`. A primary ungated test (`*FullPath*SyncIntegrationTest`, `@Tag("full-path-coverage")`, not `gated-fallback`) SHALL run by default and count toward FullPath coverage; a fallback (`*FullPathGatedFallbackSyncIntegrationTest`, BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`) SHALL be excluded. Git is a download mechanism, not a package-manager ecosystem; it SHALL NOT introduce a new ecosystem matrix category.

#### Scenario: Bare git https source is fully normalized and view-linked
- **WHEN** a bare-git e2e runs a full sync on a `git+https` source pinned to a 40-char revision
- **THEN** the source SHALL be downloaded via ORT's Git `VcsDownloader` and processed through all seven normalization steps
- **AND** the CAS key SHALL start with `norm-v1-`
- **AND** `.git` (and `.git/objects`, `.git/HEAD`) SHALL be absent from both the CAS entry and the view
- **AND** a view junction SHALL be created and `manifest.json` SHALL contain the CAS key with non-empty `indexEntryPaths`

#### Scenario: Git fallback is gated and excluded from coverage
- **WHEN** the canonical egress probe or `TestToolchains.gitAvailable()` fails
- **THEN** the `GitFullPathGatedFallbackSyncIntegrationTest` SHALL be skipped via `assumeTrue` (per invariants #18/#21/#25)
- **AND** it SHALL be excluded from FullPath coverage accounting (`@Tag("gated-fallback")`)

### Requirement: CI Toolchain Availability Contract

The CI pipeline SHALL provision required toolchains (Go, Ruby, PHP, Dart, SBT, Stack) and SHALL fail via a version-smoke gate if any required binary is absent, preventing silent test skips due to environment drift.

#### Scenario: CI version-smoke gate fails
- **WHEN** a required toolchain binary is missing on the CI runner
- **THEN** the CI job SHALL fail at the version-smoke step before running tests.
