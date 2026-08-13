# Design: Strengthen e2e and normalization coverage

## Context

The e2e and normalization integration suite currently has 466 tests (459 passing, 7 skipped). Research shows a bimodal assertion profile: strong tests (KMP suffixing/hardening/view, `truncationAt200Boundary` 200/201 + marker, `downloadParallelismEnforcedWithSemaphore` maxObserved<=parallelism, `CasGarbageCollectionIntegrationTest` norm-v1- + RAN + GC lifecycle, `manifestDeserializationSafety`, `CheckDependenciesIntegrationTest`, `ConditionalStepsGoldenFileTest` byte-exact `.tree`, `PipelineIntegrationTest` exact prod step order, `failedStepRestoresOriginalDirectoryTree` rollback) coexist with weak/vacuous tests (enumerated in proposal.md — Why). `FullPathHelper.assertFullPath` currently wires only `ExtractionFlatteningStep()` — a 1-step abbreviated pipeline — so no e2e test exercises the full production normalization pipeline. Production wiring (`SourcesMcpServer.kt`) defines the sealed 7-step order: ExtractionFlattening → MonorepoIsolation → GlobalPruning → EcosystemDetection → VcsBlacklist → TargetedPruning → StructuralReorganization. This change is test-only; it extends the `e2e-coverage` and `test-harness` specs via delta (no new capability).

## Goals / Non-Goals

**Goals:**
- Make every e2e/normalization assertion non-vacuous (deterministic counts/presence; no `a || b` with both sides vacuous; byte-exact golden `.tree`).
- Give FullPath/EndToEnd tests real full-pipeline coverage: `findManagedFiles` → `downloadSources` → 7-step `PipelineNormalizationService` → view-dir, with a `norm-v1-` CAS-key assertion.
- Promote Go to ungated full e2e; add gated full e2e for Bundler, Composer, Pub, SBT, Stack with per-ecosystem noise-absence assertions.
- Strengthen sync e2e (count threshold + CAS/view invariants) and semantics (supplementary/direct-transitive) assertions.

**Non-Goals:**
- No production behavior change except the behavior-preserving `analyzeWithManagedFiles`/`syncWithManagedFiles` single-scan overloads (D-Scan); the 7-step pipeline order stays sealed.
- No Python full-download+CAS (blocked upstream by ORT #12279) — stays Analysis-Only with a TODO marker.
- No new ecosystems beyond the five plus Go/Python/Npm/Gradle/Maven.
- No tool-description changes, so `./gradlew :updateToolsList` is not expected.

## Decisions

### D1: New `FullPathHelper.assertFullPathWithFullNormalization`; single-step helper kept for unit tests
- Add `assertFullPathWithFullNormalization` with the single canonical IO-free signature:
  ```kotlin
  fun assertFullPathWithFullNormalization(
    projectRoot: Path,
    homeDir: Path? = null,
    environment: SourcesMcpEnvironment? = null,
    expectedProjectType: String? = null,
    expectedDeps: Set<Identifier>? = null,
    expectedPackagePredicate: ((Package) -> Boolean)? = null,
    parallelism: Int = 4,
    extraChecks: (FullPathResult) -> Unit = {}
  ): FullPathResult
  ```
  `homeDir` and `environment` SHALL default to `null` — there is NO IO in default arguments (no `Files.createTempDirectory(...)` and no `SourcesMcpEnvironment(...)` constructor call in a default arg). effectiveHomeDir and effectiveEnv are derived INSIDE the body within a single `try { ... } finally { if (homeDir==null && environment==null) deleteRecursively(effectiveHomeDir) }` per #15; `SourcesMcpEnvironment` is constructed inside the try with `Path.of()` inputs guard-validated per #17 (reject UNC, length <= 260, absolute-only); `FullPathResult` construction and junction checks SHALL occur inside the same try.
- It SHALL wire exactly the 7 prod steps in order: ExtractionFlatten → MonorepoIsolation → GlobalPruning → EcosystemDetection → VcsBlacklist → TargetedPruning → StructuralReorganization; assert `casKey.startsWith("norm-v1-")` via Power Assert; verify view junctions point into CAS and `manifest.json` exists; thread parallelism per D-Parallelism; construct the environment per D-Env.
- Keep the existing single-step `assertSingleStep(projectRoot, homeDir, expectedProjectType, expectedPackagePredicate)` for unit step tests unchanged; mark it `@Deprecated` for e2e use.
- Pin the isolation helper to a single signature: `assertIsolation(casKeys: Set<String>, casRoots: List<Path>, viewRoot: Path, manifests: List<ViewManifest>)` with the invariant `casKeys.size == casRoots.size == manifests.size` else `IllegalArgumentException` — N is implicit in the collection sizes (replaces any `(N, ...)` parameter forms).
- Pin `isJunctionOrSymlink(p: Path): Boolean = try { Files.isSymbolicLink(p) || (isOther(p) && canonicalTargetOrNull(p) != null) } catch (IOException) { false }` where `isOther(p)` is `Files.readAttributes(p, BasicFileAttributes::class.java).isOther` (via `BasicFileAttributes.isOther`), and `canonicalTargetOrNull(p): Path? = try { p.toRealPath() } catch (IOException) { null }` (no throw). Windows behavior: junctions report `BasicFileAttributes.isOther`; the canonical target is compared via `toRealPath()` after `Path.normalize()`.
- Pin `typealias ViewManifest = <existing production manifest type>`: the existing production manifest type is `dev.rnett.sources.mcp.ViewManifest` (defined in `src/main/kotlin/dev/rnett/sources/mcp/ViewModels.kt`, NOT `model/ViewManifest.kt`); Phase 0.1 §0.1 confirms/cites it. `FullPathResult` is pinned as `FullPathResult(casKey: String, casRoot: Path, viewRoot: Path, manifest: ViewManifest, indexEntryPaths: List<String>)` where `indexEntryPaths = listIndexEntryPaths(viewDir)` — a filesystem-derived source walking the view's `index/` directory (`Files.walk(viewDir.resolve("index")).filter { Files.isRegularFile(it) }.map { viewDir.relativize(it).toString() }.toList()`), with fallback to `manifest.dependencies.map { it.id.toCoordinates() }` via CasStore when no index directory exists — NOT from the manifest's index entries (the real `ViewManifest` exposes no such field; ViewModels.kt:42-53).
- Invariant obligations: manifest deserialization MUST validate `Path.of()` inputs against UNC/length/absolute-local constraints (#17); all `sync()` paths within `FullPathHelper` MUST call `findProjectManagedFiles()` exactly once per `sync()` and share the single `Analyzer.ManagedFileInfo` result via the `analyzeWithManagedFiles`/`syncWithManagedFiles` overloads (#29 — see D-Scan); `FullPathHelper` and all new `*SyncIntegrationTest` SHALL satisfy #14, #17, #18, #20, #21, #24, #25, #29; verification SHALL include a test asserting the parallelism limit is honored (Semaphore permit count — task T-V1) and a test that `createDirectories()` is inside try-scope (#15 — task T-V2).
- Rationale: the single-step pipeline silently skips 6 of 7 production steps, making *FullPath*/*EndToEnd* claims false; alternatives (renaming or deleting the old helper) would break unit step tests that legitimately exercise one step.

### D2: Go ungated full e2e; Python stays Analysis-Only
- Promote `testGoAnalysis` → `testGoFullPathDownloadAndCasNormalization` (ungated, `go { moduleName, require }` fixture + `go mod tidy` via TestToolchains), asserting CAS/view.
- Python tests remain Analyzer-only, gated by `pythonInspectorAvailable`, with an explicit TODO referencing ORT #12279; no FullPath claim.
- Rationale: Go is provisioned on CI with no assumption gate; Python full download+CAS is blocked upstream (`self-contained-tool-provisioning` / ORT #12279).

### D3: Five new gated `*SyncIntegrationTest` classes
- `BundlerSyncIntegrationTest`, `ComposerSyncIntegrationTest`, `PubSyncIntegrationTest`, `SbtSyncIntegrationTest`, `StackSyncIntegrationTest` under `src/integrationTest/kotlin`, using ProjectFixture + EcosystemBuilders + `assertFullPathWithFullNormalization`; `assumeTrue(bundlerAvailable())` etc. — skip locally, run on CI (Phase 0 provisioning already done).
- Each asserts absence of its ecosystem noise (Bundler `vendor/`/`bundle`, Composer `vendor/`, Pub `.dart_tool/`, sbt `target/`, Stack `.stack-work/`).
- For each gated `*SyncIntegrationTest` the noise-absence assertion SHALL also pin the pruned path at all three levels: `Files.notExists(casRoot.resolve(prunedRelPath)) && indexEntryPaths.none { it.endsWith(prunedRelPath) } && Files.notExists(viewRoot.resolve(prunedRelPath))`.

### D4: Workspace/KMP isolation at CAS/view level
- Extend `npmWorkspacesIsolation` and `multiModuleGradleIsolation` from analyzer-only to `sync()` + CAS/view: assert distinct CAS dirs per subproject and no junction leakage.
- `realKmpWithThreeTargets` keeps its DSL pre-assertion and adds a toolchain-conditional branch: ORT resolution of jvm+js(IR)+wasmWasi when the Kotlin toolchain is available, else DSL-check fallback (prevents false failures locally). The fallback test SHALL be named `*FullPathGatedFallbackSyncIntegrationTest` (single pinned suffix), annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`, carry the comment `// COVERAGE:fallback-not-counted`, and SHALL NOT call `assertIsolation` (EXCLUDED from FullPath coverage accounting, see D10).

### D5: Semantics assertions strengthened
- `supplementaryBuildDependenciesGradleAndMaven`: `assertTrue(any { isSupplementary })` + expected supplementary id (wagon-ssh for Maven; buildSrc/plugin id for Gradle).
- `directVsTransitiveClassification`: `any { !isTransitive } && any { isTransitive }` with `directCount >= 2`.

### D6: Secret redaction — DROPPED (user decision)
- The secret-redaction regression (`secretRedactionNeverLeaksRawSecrets`) and the 4-channel harness (T-V3) were removed by user decision. No `TestSecretConfig` production hook is added and no secret-injection test is implemented. This section is retained as a placeholder to preserve numbering.

### D7: Sync e2e CAS/view assertions
- `SourcesViewServiceIntegrationTest.testSyncEndToEnd` / `testSyncGradleEndToEnd`: `dependencies.size >= threshold` (>= 3 for the Gradle fixture with transitive deps), `casKey` starts with `norm-v1-`, junction count matches the CAS entry.

### D8: NPM/Gradle normalization non-vacuous
- `testNpmNormalization`: `packageJsonExists && hoistedCount >= 1 && fileCount > threshold` + conditional `dist/` absence via `Files.walk` — `prunable(dist) := evaluate isPrunable(distPath, distDir)` pinned as `fun isPrunable(distPath: Path, distDir: Path): Boolean = distPath.normalize().toString().replace('\\','/').trimStart('/').startsWith(distDir.normalize().toString().replace('\\','/').trimStart('/')+"/", ignoreCase=isWindows)`; for the CAS assertion `distDir = casRoot.resolve("dist")`; for the pre-check `distDir = projectRoot.resolve("dist")` — both pinned. The fixture `package.json` SHALL declare that `dist/` is NOT reachable — `files[]` does not list a `"dist"` entry, `main`/`bins`/`exports` do not resolve to a path whose normalized prefix is `"dist/"`, and `.npmignore` does not whitelist `"dist/"`; when prunable, after `FullPathHelper.assertFullPathWithFullNormalization()` the CAS entry SHALL NOT contain `dist/`, verified by BOTH `Files.notExists(casRoot.resolve("dist"))` AND `indexEntryPaths.none { it.contains("/dist/") }`; a negative counter-fixture where `prunable(dist)==false` SHALL assert `Files.isDirectory(casRoot.resolve("dist"))`. Committed golden fixtures: `src/integrationTest/resources/normalization/golden/python-pruning/python-dist-prunable.tree` and `src/integrationTest/resources/normalization/golden/python-pruning/python-dist-retained.tree` (retained = `prunable(dist)==false`); Go fixtures: `src/integrationTest/resources/normalization/golden/go-sum-prunable/go-sum-prunable.tree` and `src/integrationTest/resources/normalization/golden/go-sum-prunable/go-sum-retained.tree`; verified via `materialize()` golden `.tree` diff (byte-exact); Phase 0.1 SHALL validate/create these fixture `.tree` files. Go `go.sum` pruning is CONDITIONAL: if `isPrunable(casRoot.resolve("go.sum"), casRoot)` then the spec SHALL require `Files.notExists(casRoot.resolve("go.sum")) && indexEntryPaths.none { it == "go.sum" } && Files.notExists(viewRoot.resolve("go.sum"))`; otherwise golden `go-sum-retained.tree` documents the retained case. Both goldens are retained; there is no unconditional "MAY remain in download cache" sentence.
- `testGradleNormalization`: hoisted classes/resources at CAS root via `Files.exists`; `.git/` absence via VcsBlacklist; remove the unrelated META-INF gate.

### D9: Normalization golden coverage
- New golden tests: Go pruning golden + conditional Python pruning golden (via `TargetedPruningStep`) — committed golden fixtures `src/integrationTest/resources/normalization/golden/python-pruning/python-dist-prunable.tree`, `src/integrationTest/resources/normalization/golden/python-pruning/python-dist-retained.tree`, `src/integrationTest/resources/normalization/golden/go-sum-prunable/go-sum-prunable.tree`, `src/integrationTest/resources/normalization/golden/go-sum-prunable/go-sum-retained.tree` (byte-exact `materialize()` diff; `NormalizationGoldenTest` loads fixtures by these spec-named paths — `javaClass.getResource("/normalization/golden/python-pruning/python-dist-prunable.tree")` and the corresponding resource paths; Phase 0.1 validates/creates them); ecosystem-detection priority matrix unit test (`package.json` vs `requirements.txt` vs `go.mod`); structural-reorg edge unit test (`+src/main/resources` preservation, empty-dir pruning idempotence, symlink handling); monorepo-KMP dedup metadata unit test (exact content map + `norm-v1-` key, no suffix leakage).
- Golden files regenerated only via the materialize helper — no hand-editing of `.tree` files.

### D10: FullPath coverage accounting (machine-checkable)
- Fallback tests MUST use the single pinned suffix: `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`. FullPath coverage for a run = the set of tests tagged `@Tag("full-path-coverage")` AND named `*FullPath*SyncIntegrationTest` that wire the 7 steps, assert casKey `norm-v1-` prefix, view junctions, and a non-empty manifest, MINUS the tests tagged `@Tag("gated-fallback")`.
- The count is computed by the new Gradle task `countFullPathCoverage` (type Exec, dependsOn `integrationTest`) running the new script `scripts/count-full-path.sh [--expected N] [--results-dir ...]`: it counts `executed = @Tag("full-path-coverage")` tests where JUnit `executed == true` (NOT discovered / skipped-by-`assumeTrue`), writes `build/coverage/full-path-count.json` shaped `{ "executed": int, "skipped": int, "gatedFallback": int, "threshold": int }`, and fails when `executed < 9` OR `executed != expectedCoveredInThisRun`; it runs with `--info` logging. CI runs `countFullPathCoverage` after `integrationTest`. `expectedCoveredInThisRun` SHALL equal the count of executed `@Tag("full-path-coverage")` cases in the integrationTest run, with this precedence: (1) `-PfullPathExpectedCount` / `FULL_PATH_EXPECTED` env if supplied; else (2) parsed `build/test-results/integrationTest/TEST-*.xml` testcase count; else (3) `grep -r '@Tag("full-path-coverage")'` over the integrationTest sources — the Gradle task SHALL pass the property to the script.
- Exclusion is proven: the new test `FullPathCoverageExclusionVerificationTest` asserts `countWithExclude == countWithoutExclude - gatedFallback && gatedFallback >= 1` else fails; CI runs the script twice (with/without `--exclude-tag gated-fallback`) and fails if the two counts are equal.
- The realKmp fallback test SHALL be named `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`, carry the comment `// COVERAGE:fallback-not-counted`, and SHALL NOT call `assertIsolation`.
- Rationale: the prior prose ("not counted toward FullPath coverage", "SHALL NOT claim CAS isolation coverage") was not machine-checkable; tags + naming + a CI-reported count make coverage claims verifiable.

### D11: Secret-injection scope — DROPPED (user decision)
- Phase 0.4 records that the secret-injection scope was removed by user decision: no `SOURCES_MCP_TEST_SECRET` env-read hook is added (`TestSecretConfig` not created) and no secret test is implemented. `SourcesMcpEnvironment.fromEnv()` reads only `SOURCES_MCP_WORKING_DIR` (see `src/main/kotlin/dev/rnett/sources/mcp/SourcesMcpEnvironment.kt:30-33`), cited in `phase0-findings.md` §0.4. The 7-step pipeline and behavior remain unchanged; no production hook is added.

### D12: Bare-Git VCS download e2e
- Add a dedicated bare-git VCS download E2E test covering a pure `git+https` source with no package manager, proving `findManagedFiles` → `downloadSources` (`VcsDownloader` Git plugin) → the seven-step pipeline → view directory, reusing `FullPathHelper.assertFullPathWithFullNormalization` with a `VcsInfo(type = VcsType.GIT, url, revision)` source.
- Add a `bareGitFixture()` builder in `EcosystemBuilders.kt`/`ProjectFixture` returning a fixture rooted at an empty `projectRoot` temp dir with `Identifier(type = "Git", ...)` + `VcsInfo(type = VcsType.GIT, url = <https url>, revision = <pinned 40-char SHA>, path = "")`; driven via `assertFullPathWithFullNormalization(projectRoot, expectedPackagePredicate = { it.id.type == "Git" })`. DEFAULT/ASSUMPTION: if `findManagedFiles()` requires at least one managed file, the fixture SHALL place an empty marker file in `projectRoot` as scaffolding (still exercises the Git VcsDownloader path); confirm during implementation grounding.
- One primary ungated `GitFullPathSyncIntegrationTest` (no `assumeTrue`) + one `GitFullPathGatedFallbackSyncIntegrationTest` annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`, gated by reuse of the canonical egress probe (timed `ProcessBuilder("curl", ...)` with `withContext(Dispatchers.IO)`, `waitFor(timeout)`, `destroyForcibly()`, rethrow `CancellationException` per #18/#21/#25) plus `TestToolchains.gitAvailable()` as a second gate — mirroring D2/B1 (Go).
- Assertions via `FullPathResult` + `extraChecks`: `casKey.startsWith("norm-v1-")`; CAS dir exists; view junction linked; `manifest.entries.single().casKey == casKey` and `indexEntryPaths` matches; `indexEntryPaths.isNotEmpty()`; no `.git` dir anywhere in CAS or view (`Files.walk(...).noneMatch { it.fileName.toString() == ".git" }`), no `.git/objects` or `.git/HEAD` paths; source content present (e.g. README exists).
- Git is a DOWNLOAD MECHANISM, not a package-manager ecosystem: the ecosystem matrix gains a git mechanism row (Full E2E) plus a cross-cutting note; it does NOT add a new ecosystem taxonomy category.
- Coverage accounting: the primary test counts toward FullPath coverage (`*FullPath*SyncIntegrationTest` + `@Tag("full-path-coverage")`, not `gated-fallback`); the fallback is excluded. The `countFullPathCoverage` threshold SHALL be bumped from 8 to 9.
- Rationale: today no test proves a pure VCS-URL source (no package manager) traverses the full pipeline; existing git hits are only via package-manager+git variants (Bundler/Composer/Stack) and GitHub tarballs. A single pinned-https case isolates `VcsDownloader(Git)` → 7-step → view with deterministic coverage impact (+1), reusing existing conventions rather than adding a new mechanism family.

### D-Phase0-Gate: Phase 0 time-box and findings artifact
- Phase 0 SHALL complete within a 2h budget — documented as a HUMAN time-box (CI does NOT enforce wall-clock) — and produce `phase0-findings.md` at the repo root containing `## §0.1 Grounding` and `## §0.4 Decision` sections. Dependent tasks (A2, A3, B1, B2, B3, T-V1, T-V2) MUST NOT start until `phase0-findings.md` exists.
- Machine enforcement: the new Gradle task `verifyPhase0Gate` asserts `phase0-findings.md` exists at the repo root with sections `## §0.1 Grounding` + `## §0.4 Decision`; CI runs `verifyPhase0Gate` before A2, A3, B1-3, T-V1, T-V2 (via `dependsOn`). The 2h time-box remains a human box; CI enforces the artifact presence only, not wall-clock.
- Rationale: Phase 0 resolves the grounding questions (Manifest type, helper signature, fixture trees) that all dependent tasks assume; the time-box prevents unbounded research.

### D-Parallelism: parallelism threading
- `parallelism` SHALL thread through three construction sites: `DependencySourcesDownloader(parallelism: Semaphore(parallelism))` + `PipelineNormalizationService(parallelism via flatMapMerge(parallelism))` + `SourcesViewService(parallelism: Semaphore)`. Batch I/O MUST enforce the limit via Semaphore permits or `flatMapMerge(parallelism)` — `chunked(N)` alone is insufficient.
- Invariants: #14 (Concurrency Limiter Verification) + #20 (`async`-per-item bounded chunking via `chunked(limit)`/`flatMapMerge(limit)`). #29 is cited ONLY for single-scan (see D-Scan), NOT for parallelism.

### D-Env: environment derivation inside try-finally
- effectiveEnv/effectiveHome derivation order (INSIDE the single `try`-`finally` per D1):
  ```
  if (environment != null) {
      effectiveEnv = environment
      effectiveHome = effectiveEnv.workingDir
  } else if (homeDir != null) {
      effectiveHome = homeDir
      effectiveEnv = SourcesMcpEnvironment(workingDir = homeDir)
  } else {
      effectiveHome = Files.createTempDirectory("sources-mcp-fullpath-")
      effectiveEnv = SourcesMcpEnvironment(workingDir = effectiveHome)
  }
  ```
  finally: `if (homeDir==null && environment==null) deleteRecursively(effectiveHome)`.
- Tests sharing a view reuse the same effectiveEnv instance; isolated tests get a fresh temp.

### D-Scan: single `findProjectManagedFiles()` per sync (#29)
- Per sync: `val managedFiles: Analyzer.ManagedFileInfo = findProjectManagedFiles(projectRoot)` ONCE at helper entry (ORT `Analyzer.findManagedFiles` returns a SINGLE `Analyzer.ManagedFileInfo`, and `DependencyAnalyzer.findProjectManagedFiles` returns a single `Analyzer.ManagedFileInfo` — DependencyAnalyzer.kt:24, 158–210); then `analyzer.analyzeWithManagedFiles(projectRoot, managedFiles, ...)` + `sourcesViewService.syncWithManagedFiles(projectRoot, managedFiles, ...)` — add overloads `analyzeWithManagedFiles` / `syncWithManagedFiles` accepting a single precomputed `Analyzer.ManagedFileInfo` with these EXACT signatures:
  ```kotlin
  suspend fun syncWithManagedFiles(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo, scopes: Set<String> = emptySet(), mode: SyncMode = SyncMode.CACHED, options: DependencyRequestOptions = DependencyRequestOptions()): SessionView
  fun analyzeWithManagedFiles(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo, options: DependencyRequestOptions = DependencyRequestOptions(), force: Boolean = false, scopes: Set<String> = emptySet(), sessionId: String? = null): AnalyzeResult
  ```
  Neither overload may call `findManagedFiles`/`findProjectManagedFiles` internally (#29). No code path within one `sync()` calls `findManagedFiles()` more than once (#29).
- Overload knob threading (mirrors the real `SourcesViewService.sync` and `DependencyAnalyzer.analyzeDependencies`): `syncWithManagedFiles` SHALL thread `scopes` into `ViewCacheKey.create(projectRoot, scopes)` and `scopeFilterService.filterPackagesByScopes(..., scopes)`; `analyzeWithManagedFiles(..., options, force, scopes, sessionId)` SHALL skip the internal `findProjectManagedFiles` step.
- Citation fixes: parallelism = #14/#20 (D-Parallelism); single-scan = #29 here only.

## Assumptions

- Go download egress is verified by the canonical preflight egress probe, invoked at the TEST ENTRY (first line of each Go `*FullPath*SyncIntegrationTest` and `*FullPathGatedFallbackSyncIntegrationTest`), NOT inside the helper: `withContext(Dispatchers.IO){ val proc = ProcessBuilder("curl","--max-time","5","https://proxy.golang.org/direct").start(); try { if(!proc.waitFor(6, TimeUnit.SECONDS)){ proc.destroyForcibly(); false } else proc.exitValue()==0 } catch(e: CancellationException){ proc.destroyForcibly(); throw e } }` (#18/#21/#25). Gate separation: `if(!egressProbeSuccess) assumeTrue(false, "go egress gated — fallback path")` is INDEPENDENT of `TestToolchains.goAvailable()`, which remains a SECOND gate. `go mod tidy` uses a separate `waitFor(60, SECONDS)` + `destroyForcibly()` on `Dispatchers.IO`; distinct constants are pinned: `GO_MOD_TIDY_TIMEOUT=60s` vs `EGRESS_PROBE_TIMEOUT=6s`. The gated fallback test class SHALL be named `*FullPathGatedFallbackSyncIntegrationTest`, annotated BOTH `@Tag("full-path-coverage")` AND `@Tag("gated-fallback")`, and is EXCLUDED from FullPath coverage accounting (see D10/F04) — the ungated path remains primary and the gated path is fallback-only.
- Cargo.lock / package-lock.json flattening is correct in the existing pipeline.
- Golden comparator is stable; `.tree` diffs are byte-exact.
- Bundler/composer/dart/sbt/stack are provisioned on CI per the already-implemented Phase 0 toolchain setup + version-smoke gate.

## Risks / Trade-offs

- [CI Go egress] → confirm CI network policy; if blocked, re-gate Go and note it.
- [Toolchain-gated skips locally] → the 5 new ecosystem classes skip when toolchains are absent (`assumeTrue`); the CI version-smoke gate (already implemented) prevents silent skips.
- [Golden comparator stability] → byte-exact `.tree` diffs; regenerate only via the materialize helper.
- [Flakiness from real downloads] → minimal fixtures, aggressive timeouts (invariant #18), and gating keep runs stable.
- [Vacuity regression] → verification re-checks the removed weak patterns (see Verification).

## Verification

- Non-vacuous npm/gradle e2e fails if the `||` disjunction or the META-INF gate is restored.
- The new full-path helper fails if any of the 7 steps is dropped; `PipelineIntegrationTest` guards the exact prod step order.
- Per-ecosystem noise: golden `.tree` byte-exact + `Files.walk` absence assertions.
- Go CAS/view passes on CI, skip-tolerant locally; supplementary/transitive count+id catches a lost-plugin regression; KMP resolution verified on CI, DSL fallback avoids false failures locally.
- Coverage counting: the new Gradle task `countFullPathCoverage` (type Exec, dependsOn `integrationTest`) runs `scripts/count-full-path.sh [--expected N] [--results-dir ...]` (new script), counting `executed = @Tag("full-path-coverage")` tests where JUnit `executed == true` (NOT discovered / skipped-by-`assumeTrue`); it writes `build/coverage/full-path-count.json` shaped `{ "executed": int, "skipped": int, "gatedFallback": int, "threshold": int }` and fails when `executed < 9` OR `executed != expectedCoveredInThisRun` (`expectedCoveredInThisRun` provenance per D10: `-PfullPathExpectedCount`/`FULL_PATH_EXPECTED` if supplied → parsed `build/test-results/integrationTest/TEST-*.xml` → `grep -r '@Tag("full-path-coverage")'` over the integrationTest sources); it runs with `--info` logging; CI runs `countFullPathCoverage` after `integrationTest`. Exclusion is proven by `FullPathCoverageExclusionVerificationTest` (`countWithExclude == countWithoutExclude - gatedFallback && gatedFallback >= 1`), and CI runs the script twice (with/without `--exclude-tag gated-fallback`), failing if the two counts are equal.
- Phase 0 gate is machine-enforceable: `verifyPhase0Gate` asserts `phase0-findings.md` exists at the repo root with `## §0.1 Grounding` + `## §0.4 Decision`; CI runs it before A2, A3, B1-3, T-V1, T-V2 (via `dependsOn`).
- Commands that must pass: `./gradlew test integrationTest` (466 + new, 0 vacuous passes), `./gradlew compileIntegrationTestKotlin` (gate #26), `./gradlew countFullPathCoverage`, `./gradlew verifyPhase0Gate`, `openspec validate --strict`.
- Power Assert style: max 2 nesting levels stays an advisory style guideline (CONTRIBUTING snippet), NOT a CI fail; assert final re-rendered `Project: :path` / `CAS: norm-v1-` formats.

## Migration Plan

Test-only change; no production migration. Rollback = revert test/helper changes; the single-step helper remains functional, so nothing breaks mid-flight.

## Open Questions (resolved in Phase 0)

- Exact `FullPathHelper` signature/callsites for deprecation vs rename of the single-step helper.
- Secret-redaction hook — removed by user decision (no hook, no test).
- The exact `SourcesViewServiceIntegrationTest` casKey-assertion gap location.
- Exact `TestToolchains` probe names for the new ecosystems (bundlerAvailable/composerAvailable/dartAvailable/sbtAvailable/stackAvailable are confirmed present).
- CI Go network policy — if blocked, re-gate Go like the 5 others and note.

## Blockers

- Python full-download+CAS is blocked by `self-contained-tool-provisioning` / ORT #12279; the proposal MUST NOT claim Full E2E for Python — document the TODO, keep gated Analysis-Only.
