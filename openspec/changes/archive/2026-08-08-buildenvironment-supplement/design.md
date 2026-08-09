# Design: BuildEnvironment Supplement

## Context

The existing `GradlePluginSupplementService` discovers supplementary build dependencies by regex-scraping `plugins { ... }` blocks and `buildscript.classpath` (`plugins\{[^}]*\}`, last-dot `pluginId -> group:name` inference, fabricated `1.0.0` versions when none is parsed). These heuristics produce wrong `purl-` CAS keys in `DependencySourcesDownloader.getCasKey`, miss transitive dependencies, and mishandle nested braces, comments, `kotlin("jvm")` aliases, and `apply` usage. This change replaces the regex scraper with parsing the output of the Gradle `buildEnvironment` task so supplementary build deps have real `group:name:version`, full transitive closure, and correct CAS keys.

This change depends on `dependency-analysis-foundations` (the unblocked change owning the `DependencyRequestOptions` data class and the single shared `RepositoryConfiguration`/`AnalyzerConfiguration` passthrough). It is a distinct, new change modeled on the archived `build-provenance-supplement` change, and it supersedes that change's Phase-1 regex approach and its `includeBuildProvenance` gating.

This revision reconciles the error-surface/partial-failure contract with the current main spec and tightens the spec deltas: `isError=true` + `INTERNAL_ERROR` are re-scoped to fatal view-creation failures only, best-effort supplementary discovery is non-fatal with a sanitized warning surfaced in both `structuredContent.warning` and human text, the trigger is ORT detection only (absent-vs-empty `build:gradlePlugins` observability), the coordinate cap is per-root, and the transitive-closure acceptance criterion is the project's own Gradle wrapper version.

## Goals

- **Real coordinates**: supplementary build dependencies carry real `group:name:version` from `buildEnvironment`, never fabricated versions.
- **Full transitive closure**: a fixture with `org.jetbrains.kotlin.jvm:1.9.22` yields >=3 packages in `build:gradlePlugins` (vs the current 1 from the regex scraper), validated on the project's own Gradle wrapper version.
- **Correct CAS keys**: `getCasKey` resolves via `pkg:maven/...@version` and download succeeds.
- **Robustness**: parsing is robust to nested braces, comments, `kotlin("jvm")` aliases, and `apply`, with bounded output and no mutation of the target build.
- **Always-on**: any `sync` on an ORT-Gradle-detected project populates `build:gradlePlugins` without opt-in or flag; the trigger is ORT detection only.
- **Online default**: a cold-cache `sync` yields the full transitive closure, not a truncated offline graph (env override `SOURCES_MCP_BUILD_ENV_OFFLINE=true`).
- **Non-fatal error surface**: supplementary discovery failure is best-effort and non-fatal — `isError=false`, view produced, sanitized warning surfaced (never `INTERNAL_ERROR`).

## Technical Architecture

### 1. Approach

- **Primary**: ProcessBuilder stdout scrape of `gradle buildEnvironment` — the resolved buildscript classpath is parsed directly from its stdout with a single regex tree parser; no init script is used.
- **Not used as primary**: the Gradle Tooling API.

**Rationale**: the ProcessBuilder approach fits the existing `runGradleVersionCheck` subprocess invariants (timed `waitFor` + `destroyForcibly`, `Dispatchers.IO`), preserves wrapper fidelity, avoids Gradle Tooling API 9.6.1-vs-wrapper version skew and daemon lifecycle cost, and adds minimal new dependencies.

### 2. Output / Parsing & Package Mapping

- **Executable resolution**: prefer `projectRoot/gradlew[.bat]` if `file.isFile`, else `gradle` on PATH (`GradleExecutableResolver.findGradleExecutable(projectRoot): Path?`).
- **Invocation args**: `buildEnvironment --console=plain --quiet` — ONLINE by default (no `--offline` unless env `SOURCES_MCP_BUILD_ENV_OFFLINE=true`). Timeout `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS` default 90000 ms (higher because online) via `waitFor(timeout, MILLISECONDS)` + `destroyForcibly` in `withContext(Dispatchers.IO)`; rethrow `CancellationException`; cap output 2 MiB / 20k lines; cap coordinates at 500 PER-ROOT (bounded per-subprocess; the total is bounded by roots * 500 and is tied to per-root concurrency).
- **Parsing**: regex `^\s*(?:\+---|\\---| \|).*?\b([a-zA-Z0-9._-]+):([a-zA-Z0-9._-]+):([a-zA-Z0-9._.\-+]+)` handling `-> selected` substitutions and stripping `(c)`/`(*)`; strip Gradle `Downloading ...` log lines and config-cache warnings before parsing (`--quiet` suppresses most such log lines; the strip is retained as a defensive measure); dedup by `group:name:version`. `ParseStrategy` interface with `RegexTreeParser`.
- **Package mapping**: `Identifier(type="Maven", namespace=group, name=name, version=selected)` with `purl="pkg:maven/${group}/${name}@${version}"`, replacing the old `type="Gradle"` heuristic. `binaryArtifact`/`sourceArtifact`/`vcs` are explicitly EMPTY; description `Gradle buildscript classpath (supplementary, buildEnvironment)`. All transitives tagged under the same synthetic exact-match scope `build:gradlePlugins` (`ScopeFilterService.GRADLE_PLUGINS_SCOPE`).

### 3. Integration & Gating (NO gating — binding user decision)

- `SourcesViewService.sync` UNCONDITIONALLY calls `gradlePluginSupplementService.resolve(projectRoot, managedFiles)` — delete the `if (options.includeBuildProvenance)` guard at `SourcesViewService.kt:107`.
- **Trigger = ORT detection only**: if `Analyzer.findManagedFiles` yields ZERO Gradle-managed files for the project root (i.e., `PackageManagerFactory.ALL` minus `Unmanaged` returns no Gradle entries), short-circuit to empty with NO subprocess, NO warning, NO scope synthesized. A `*.gradle`/`*.gradle.kts` on disk that ORT does not detect does NOT trigger.
- Pass existing `managedFiles`; do NOT re-call `findManagedFiles` (single-scan invariant #29).
- Merging unchanged: `filteredPackages += supplementary` and `supplementaryIds` for `ViewDependency.isSupplementary`.
- **Observable (absent-vs-empty)**: if Gradle detected but `buildEnvironment` yields 0 coordinates (empty buildscript classpath), do NOT synthesize an empty scope — `build:gradlePlugins` is ABSENT, distinguished from present by scope presence. On parse-failure degradation, also absent + warning.
- DELETE the `DependencyRequestOptions.includeBuildProvenance` field entirely (dead gating code) and its call sites/if-branches.
- No new MCP tool argument — the sync tool is unconditionally build-aware; no `:updateToolsList` needed.

### 4. Failure / Error Surface (reconciled: best-effort, non-fatal, always-on)

- Supplementary build-dependency discovery failure (non-zero exit / timeout / no wrapper / network or daemon failure / parse failure) SHALL NOT set `isError=true` and SHALL NOT produce `INTERNAL_ERROR`. `isError=true` + `INTERNAL_ERROR` (from the main spec's `Path-Free Error Surface for sync_dependencies`) apply ONLY to fatal view-creation failures: manifest write, CAS/indexing, or Analyzer crash.
- On supplementary failure: `isError=false`, sync succeeds, view produced, manifest written, full ORT analysis preserved. Result: `build:gradlePlugins` ABSENT, a top-level sanitized `warning` present, and NO `failedDependencies:` block (that block is reserved for materialization failures per `Partial Sync Failure Reporting`, unchanged).
- **Rendering**: sanitized warning in BOTH `structuredContent.warning` (machine-readable) and human text stitched above the view output (`Warning: Gradle build dependencies unavailable (<reason>): <sanitized>`). Log-only is insufficient.
- **Sanitization**: strip absolute paths and use `projectRoot.name` for client-visible text (Invariant #24); full paths in server log only. Validate `projectRoot` not-UNC and length < 260 before `ProcessBuilder.directory()` (Invariant #17).
- **Deterministic model**: `sealed BuildEnvironmentResult { Success(packages); Failure(reason: NO_GRADLE|TIMEOUT|NETWORK|PARSE, sanitizedMessage) }` — caller always gets empty on `Failure`. Distinguish `NETWORK` vs `TIMEOUT` for observability. No retry.
- No regex fallback by default; emergency `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX=true` (default false) may re-enable the legacy regex parser (documented degraded/incorrect).

### 5. Safety / Concurrency

- One subprocess per distinct Gradle root derived from `managedFiles` (typically <=5); if >10 roots, bound concurrency via `chunked(parallelism)` + `Semaphore(parallelism)` or run sequentially (per-item bounded chunking invariant #20).
- Per-root timeout (90s default via `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS`); per-root 500-coordinate cap.
- Preserve: single `findManagedFiles` per sync; timed `waitFor` + `destroyForcibly`; `Dispatchers.IO`; no `runBlocking` in shared util; rethrow `CancellationException`; bounded caches with eviction if added later.
- Read-only invocation, no mutation of the target build.

### 6. Contracts / Files / Symbols Affected

- `GradlePluginSupplementService.kt:28`: rename `discover` → `resolve` (or keep overload); add `GradleBuildEnvironmentResolver` (suspend `resolve(projectRoot, managedFiles): List<Package>`), `BuildEnvironmentParseStrategy` (`RegexTreeParser`), `GradleExecutableResolver` (`findGradleExecutable`), `toPackageFromCoordinate`. Delete `parsePluginsBlock:107`, `parseBuildscriptClasspath:132`, `collectGradleFiles:94` (or gate behind fallback flag). Update subprocess to online args + increased timeout.
- `SourcesViewService.kt:107,127,219`: delete the `includeBuildProvenance` guard; unconditional resolve; no second `findManagedFiles`.
- `DependencyAnalyzer.kt` / `DependencyRequestOptions`: delete `includeBuildProvenance` field.
- `DependencySourcesDownloader.kt`: no code change; CAS now correct via Maven type/purl; verify `ecosystemFor("Maven") -> JVM`.
- `ViewModels.kt:32` / `ScopeFilterService.kt:30`: `build:gradlePlugins` scope contract unchanged (spec wording only).
- Env config: `SOURCES_MCP_BUILD_ENV_TIMEOUT_MS` (default 90000), `SOURCES_MCP_BUILD_ENV_OFFLINE` (default false), `SOURCES_MCP_BUILD_ENV_FALLBACK_REGEX` (default false) via constructor/env wrapper.

### 7. Ordered Phases (tasks.md skeleton)

1. **Fixtures & parser harness** — golden `buildEnvironment` outputs (Gradle 7.6/8.10/9.6.1, `->`, `(c)`/`(*)`, online `Downloading` log lines, config-cache warnings) as test resources; `BuildEnvironmentRegexParserTest`; the transitive-closure claim is marked as a research risk (golden samples to be captured pre-implementation). Depends: none.
2. **Executable resolution + subprocess safety (online)** — `GradleExecutableResolver` + `runBuildEnvironment()` via ProcessBuilder (`Dispatchers.IO`, timed `waitFor` + `destroyForcibly`, `CancellationException` rethrow, UNC/length guard, path sanitization, online args + offline env override, 90s timeout, 2 MiB/20k-line cap, per-root). Depends: 1.
3. **Parser + Package mapping** — `RegexTreeParser` + `toPackageFromCoordinate` (Maven type, Maven purl, EMPTY artifacts, dedup, per-root 500 cap). Depends: 2.
4. **Unconditional integration + flag deletion** — wire `resolve` in `SourcesViewService.sync`; delete `includeBuildProvenance` field and if-guard; short-circuit when no Gradle roots; single `findManagedFiles`; `isSupplementary` wiring. Depends: 3.
5. **Non-fatal error-surface & config** — `BuildEnvironmentResult` degrade-to-empty; `structuredContent.warning` + human-text warning; `NO_GRADLE|TIMEOUT|NETWORK|PARSE` reasons; path-free sanitization; env wiring; MODIFY the `Path-Free Error Surface` spec requirement to scope `INTERNAL_ERROR` to fatal only. Depends: 4.
6. **Test migration & fixtures** — migrate `ProjectFixture.kotlinJvm` expectation from the single-heuristic result to a transitive `buildEnvironment` fixture; update `BuildProvenanceAlwaysOnTest` scenarios; migrate `SupplementSafetyTest` to assert `isError=false` + warning + UNC/length/cancellation/bounded truncation for supplementary failure instead of `isError=true`. Depends: 5.
7. **Verification & spec-sync** — `openspec validate`, `./gradlew test integrationTest`, `compileIntegrationTestKotlin`; spec-sync reconciles the MODIFIED requirements with the untouched error-surface requirement; run on a real `gradlew` fixture cold-cache online. Depends: 6.
8. **Follow-up hardening (tracked, OUT of scope)** — bounded TTL cache if needed; scope-filter UX for hiding `build:` scopes. Depends: 7.

### 8. Verification

- **Unit**: `BuildEnvironmentRegexParserTest` on goldens (tree prefixes, `->` dedup, `(c)`/`(*)`, `Downloading` ignored, caps, empty/invalid); `GradleExecutableResolverTest` (wrapper vs PATH, `.bat`, `isFile`); `ToPackageTest` (Maven purl, no fabricated `1.0.0`, EMPTY artifacts asserted).
- **Safety**: extend `SupplementSafetyTest` — online timeout `destroyForcibly`; UNC/length rejected; `CancellationException` propagates; no absolute path in sanitized warning or `structuredContent`; bounded truncation; `Dispatchers.IO` thread-name check; assert `isError=false` on simulated `BuildEnvironmentResult.Failure`.
- **Integration (always-on)**: DELETE `BuildProvenanceIntegrationTest` gating cases (`includeBuildProvenanceFalseExcludesSupplements`, `includeBuildProvenanceTrueIncludesSupplements`). Replace with `BuildProvenanceAlwaysOnTest`: (a) default `sync()` on Gradle `plugins { id("org.jetbrains.kotlin.jvm") version "1.9.22" }` via real gradlew → `build:gradlePlugins` contains transitives (`kotlin-stdlib`) with correct `pkg:maven/...` CAS key; (b) Gradle non-plugin project (empty buildscript classpath) → `build:gradlePlugins` ABSENT, sync succeeds, no warning; (c) non-Gradle project (NPM fixture) → no subprocess, absent, succeeds; (d) mocked resolver `NETWORK`/`TIMEOUT` → `isError=false`, `structuredContent.warning` present, no `failedDependencies:` block, single `findManagedFiles` count via mocked `Analyzer`.
- **Regression**: `DownloadAndSearchIntegrationTest` passes with `Maven`-typed supplementary packages; `openspec validate`; `compileIntegrationTestKotlin`.

## Risks

- **Version-coverage risk**: the transitive-closure acceptance criterion is validated on the project's own Gradle wrapper version, not as a hard 3-version (7.6/8.10/9.6.1) guarantee. Broad version coverage remains an explicit validation risk; golden samples for 7.6/8.10/9.6.1 are to be captured pre-implementation (tracked in phase 1) and broad coverage is not guaranteed.
- **Error-surface risk**: supplementary degradation deliberately does NOT surface as `INTERNAL_ERROR`; observability depends on the `structuredContent.warning` + human-text warning contract, so the warning path must be asserted in tests (mocked-resolver integration case (d)).

## Constraints & Invariants

- **Single-Scan (#29)**: the discovery passes the existing `managedFiles` into `resolve` and never calls `findManagedFiles()` a second time within a single `sync()`.
- **Subprocess timeout (#18)**: every `ProcessBuilder.waitFor()` uses the timed variant with `destroyForcibly()` on timeout.
- **IO offload (#21)**: all subprocess calls are wrapped in `withContext(Dispatchers.IO)`.
- **No `runBlocking` (#19)**: shared utility code never uses `runBlocking`.
- **Cancellation (#25)**: `catch (e: Exception)` blocks re-throw `CancellationException`.
- **Path safety (#17)**: `projectRoot` is validated as non-UNC with length < 260 before `ProcessBuilder.directory()`; all strings parsed from subprocess output are validated before filesystem use.
- **Error sanitization (#24)**: client-visible messages use `projectRoot.name` and never contain absolute paths; full paths are server-side logs only.
- **Bounded concurrency (#14, #20)**: per-root subprocesses are bounded (`chunked(parallelism)` + `Semaphore(parallelism)` or sequential) when >10 distinct Gradle roots; per-item `async` is bounded; per-root 500-coordinate cap.
- **Read-only**: the invocation does not mutate the target build.

## Cross-Proposal Sequencing

- **Priority ordering**: this change depends on `dependency-analysis-foundations` (the unblocked change owning `DependencyRequestOptions` and the config passthrough), referenced as the prerequisite; it is decoupled from the blocked `self-contained-tool-provisioning` tool-provisioning feature.
- **Spec reconciliation**: the `dependency-analysis` spec deltas (Dependency Analysis Execution, Path-Free Error Surface, Synthetic Build Scopes, Supplementary Manifest Tagging, Partial Sync Failure Reporting) are the only spec surface touched; the flag deletion lives entirely in this capability spec (the foundations spec's `DependencyRequestOptions` field list already excludes `includeBuildProvenance`), so no `REMOVED` delta is required elsewhere. The error-surface delta explicitly re-scopes `INTERNAL_ERROR` to fatal view-creation failures so the MODIFIED requirements reconcile with the untouched fatal-error wording.

## Open Questions

None — the design is complete and self-consistent. Ambiguities that remain (e.g., the exact regex line format, `--no-configuration-cache` behavior) are implementation details that the design explicitly leaves to the implementer and are out of scope for this artifact set.
