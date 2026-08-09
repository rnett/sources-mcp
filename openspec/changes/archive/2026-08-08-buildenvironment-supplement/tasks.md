# Tasks: BuildEnvironment Supplement

> Sequencing: this change depends on `dependency-analysis-foundations` for the dependency-analysis options/config plumbing (`DependencyRequestOptions` and the single shared `RepositoryConfiguration`/`AnalyzerConfiguration` passthrough). It supersedes the archived `build-provenance-supplement` Phase-1 regex approach and its `includeBuildProvenance` gating. Reconcile the `dependency-analysis` spec deltas (including the error-surface delta that scopes `INTERNAL_ERROR` to fatal failures only) before syncing/archiving.

## 1. Fixtures & Parser Unit Harness

- [x] 1.1 Add golden `buildEnvironment` outputs as test resources: Gradle 7.6, 8.10, and 9.6.1 tree formats, including `-> selected` substitutions, `(c)`/`(*)` markers, online download (`Downloading ...`) log lines, and config-cache warnings.
- [x] 1.2 Implement `BuildEnvironmentRegexParserTest` covering nested trees, `->` substitutions, dedup by `group:name:version`, output caps, empty/invalid input, `Downloading ...` log lines and config-cache warnings ignored.
- [x] 1.3 Mark the transitive-closure claim as a research risk: golden samples for 7.6/8.10/9.6.1 are captured pre-implementation, and acceptance is validated on the project's own Gradle wrapper version (broad version coverage is not guaranteed).

## 2. Executable Resolution + Subprocess Safety (online)

- [x] 2.1 Implement `GradleExecutableResolver.findGradleExecutable(projectRoot): Path?` preferring `projectRoot/gradlew[.bat]` when `file.isFile`, else `gradle` on PATH.
- [x] 2.2 Implement `runBuildEnvironment()` via ProcessBuilder with online args `buildEnvironment --console=plain --quiet`, `withContext(Dispatchers.IO)`, timed `waitFor(timeout, MILLISECONDS)` + `destroyForcibly()` (90s default via `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS`), `CancellationException` rethrow (Invariants #18, #21, #25).
- [x] 2.3 Enforce UNC rejection and length (< 260) validation on `projectRoot` before `ProcessBuilder.directory()` (Invariant #17).
- [x] 2.4 Sanitize error messages: strip absolute filesystem paths, use `projectRoot.name` for client-visible text; full paths server-side logs only (Invariant #24).
- [x] 2.5 Support the offline env override `SOURCES_MCP_BUILD_ENV_OFFLINE=true` (adds `--offline`); default is online.
- [x] 2.6 Cap subprocess output per root (2 MiB / 20k lines / 500 coordinates) and bound the per-root timeout.

## 3. Parser + Package Mapping

- [x] 3.1 Implement `RegexTreeParser` (and the `ParseStrategy` interface) using the tree-line regex `^\s*(?:\+---|\\---|\|).*?\b([a-zA-Z0-9._-]+):([a-zA-Z0-9._-]+):([a-zA-Z0-9._.\-+]+)` handling `-> selected` and stripping `(c)`/`(*)` (line prefix includes a leading `|` nesting bar for transitive children).
- [x] 3.2 Implement `toPackageFromCoordinate`: `Identifier(type="Maven", namespace=group, name=name, version=selected)`, `purl="pkg:maven/${group}/${name}@${version}"`, EMPTY `binaryArtifact`/`sourceArtifact`/`vcs`, description `Gradle buildscript classpath (supplementary, buildEnvironment)`; dedup by `group:name:version`.
- [x] 3.3 Enforce the per-root 500-coordinate cap in the parser/accumulation path.
- [x] 3.4 Implement `ToPackageTest` verifying Maven purl generation, absence of fabricated `1.0.0` versions, and EMPTY artifact fields.

## 4. Unconditional Integration + Flag Deletion

- [x] 4.1 Rename `GradlePluginSupplementService.discover` → `resolve` (or keep an overload) and add `GradleBuildEnvironmentResolver` with suspend `resolve(projectRoot, managedFiles): List<Package>`.
- [x] 4.2 Delete `parsePluginsBlock`, `parseBuildscriptClasspath`, and `collectGradleFiles` (or gate them behind the fallback flag `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX=true`).
- [x] 4.3 `SourcesViewService.sync` calls `gradlePluginSupplementService.resolve(projectRoot, managedFiles)` UNCONDITIONALLY when ORT `findManagedFiles` reports one or more Gradle-managed files; delete the `if (options.includeBuildProvenance)` guard at `SourcesViewService.kt:107`.
- [x] 4.4 Delete the `DependencyRequestOptions.includeBuildProvenance` field and all its call sites/if-branches (`DependencyAnalyzer.kt`, `SourcesViewService.kt:107,127,219`).
- [x] 4.5 Preserve the merge path: `filteredPackages += supplementary` and `supplementaryIds` for `ViewDependency.isSupplementary`; pass existing `managedFiles` with no second `findManagedFiles` (Single-Scan Invariant #29).
- [x] 4.6 Short-circuit to empty with NO subprocess, NO warning, NO synthesized scope when ORT detects zero Gradle-managed files (trigger = ORT detection only; `PackageManagerFactory.ALL` minus `Unmanaged`).
- [x] 4.7 When Gradle is detected but `buildEnvironment` yields zero coordinates, do NOT synthesize an empty scope — `build:gradlePlugins` is ABSENT (absent-vs-empty by scope presence).
- [x] 4.8 Verify `ecosystemFor("Maven") -> JVM` in `DependencySourcesDownloader` (no code change expected; CAS keys now correct via Maven type/purl).

## 5. Non-Fatal Error-Surface & Config

- [x] 5.1 Model `sealed BuildEnvironmentResult { Success(packages), Failure(reason: NO_GRADLE|TIMEOUT|NETWORK|PARSE, sanitizedMessage) }`; callers always receive empty on `Failure`; distinguish `NETWORK` vs `TIMEOUT` for observability; no retry.
- [x] 5.2 Degrade to empty on non-zero exit / timeout / no wrapper / network or daemon failure with `isError=false`: sync succeeds, view produced, manifest written, full ORT analysis preserved (supplementary discovery is best-effort and non-fatal; NOT `INTERNAL_ERROR`).
- [x] 5.3 Surface a sanitized warning in BOTH `structuredContent.warning` (machine-readable) and human text above the view output (`Warning: Gradle build dependencies unavailable (<reason>): <sanitized>`); `build:gradlePlugins` is ABSENT and the `failedDependencies:` block is NOT populated (reserved for materialization failures).
- [x] 5.4 Keep the regex parser fallback behind `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX=true` (default false); no automatic fallback (documented degraded/incorrect).
- [x] 5.5 Wire env config via constructor/env wrapper: `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS` (default 90000), `SOURCES_MCP_BUILD_ENV_OFFLINE` (default false), `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX` (default false).
- [x] 5.6 MODIFY the `Path-Free Error Surface for sync_dependencies` spec requirement to scope `isError=true` + `INTERNAL_ERROR` to fatal view-creation failures only (manifest write / CAS / indexing / Analyzer crash) and to route supplementary build-dependency failures to the `isError=false` + warning contract.

## 6. Test Migration & Fixtures

- [x] 6.1 Migrate `ProjectFixture.kotlinJvm` expectation from the single-heuristic result to a transitive `buildEnvironment` fixture (real `gradlew`; `kotlinJvm 1.9.22`).
- [x] 6.2 Update `BuildProvenanceAlwaysOnTest` scenarios: (a) default `sync()` on Gradle `plugins { id("org.jetbrains.kotlin.jvm") version "1.9.22" }` via real gradlew → `build:gradlePlugins` contains transitives (`kotlin-stdlib`) with correct `pkg:maven/...` CAS key; (b) Gradle non-plugin project (empty buildscript classpath) → `build:gradlePlugins` ABSENT, sync succeeds, no warning; (c) non-Gradle project (NPM fixture) → no subprocess, absent, succeeds; (d) mocked resolver `NETWORK`/`TIMEOUT` → `isError=false`, `structuredContent.warning` present, no `failedDependencies:` block, single `findManagedFiles` count via mocked `Analyzer`.
- [x] 6.3 Migrate `SupplementSafetyTest` to assert `isError=false` + sanitized warning + UNC/length rejection + `CancellationException` propagation + bounded truncation for supplementary failure instead of `isError=true`; add `Dispatchers.IO` thread-name check.
- [x] 6.4 Delete `BuildProvenanceIntegrationTest` gating cases (`includeBuildProvenanceFalseExcludesSupplements`, `includeBuildProvenanceTrueIncludesSupplements`).

## 7. Verification & Spec-Sync

- [x] 7.1 Run `openspec validate` (this repo's validation convention) and confirm this change passes; pre-existing unrelated failures (e.g., `2026-06-manifest`) are acceptable.
- [x] 7.2 Run `./gradlew test integrationTest` and `compileIntegrationTestKotlin` to confirm no regressions; keep regex tests only if the fallback flag is retained.
- [x] 7.3 Spec-sync reconciles the MODIFIED requirements (Dependency Analysis Execution, Path-Free Error Surface, Synthetic Build Scopes, Supplementary Manifest Tagging, Partial Sync Failure Reporting) with the untouched error-surface wording; `DownloadAndSearchIntegrationTest` passes with Maven-typed supplementary packages.
- [x] 7.4 Run the always-on scenario on a real `gradlew` fixture cold-cache online to confirm the full transitive closure.

## 8. Follow-up Hardening (tracked, OUT of scope)

- [ ] 8.1 Track a bounded TTL cache for `buildEnvironment` results if needed.
- [ ] 8.2 Track scope-filter UX for hiding `build:` scopes.
